# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project Overview

Full-stack rescue case management application. Operators receive dispatch orders from the external SOS platform (`sos.jsecode.com`), manage the rescue lifecycle (sign → dispatch technician → technician sign/arrive/start/complete), and run simulated GPS location reporting along a route.

- **Backend**: Spring Boot 3.2 + MyBatis-Plus + PostgreSQL + JWT auth (`backend/`)
- **Frontend**: Vue 3 + TypeScript + Vite + Element Plus + Pinia + Tailwind (`frontend/`)

## Commands

### Backend
```bash
cd backend
mvn spring-boot:run             # Start dev server on :8080 (no ./mvnw wrapper in this repo)
mvn test                        # Run all tests (note: no test sources exist yet under src/test)
mvn test -Dtest=UserServiceTest # Run a single test class once tests are added
mvn package -DskipTests         # Build JAR
```

### Frontend
```bash
cd frontend
npm run dev      # Start Vite dev server on :5173
npm run build    # Type-check + build to dist/
npm run preview  # Preview production build
```

### Full stack (Docker)
```bash
docker compose up --build       # Postgres + backend :8080 + frontend :80
```
The `db/` SQL files are auto-applied by Postgres on first run via `docker-entrypoint-initdb.d`.

### Environment
- Backend reads `DB_USERNAME`, `DB_PASSWORD`, `JWT_SECRET`, `EXTERNAL_RESCUE_BASE_URL` from env (defaults: `postgres`/`postgres`, dev secret, `https://sos.jsecode.com`)
- Optional HTTP proxy for external calls: `HTTP_PROXY_HOST` / `HTTP_PROXY_PORT` (configured in `RestTemplateConfig`; connect timeout 10 s, read timeout 30 s)
- Frontend reads `VITE_API_BASE_URL` from `frontend/.env` (defaults to `http://localhost:8080`)
- PostgreSQL database: `rescue` on port 5432

## Architecture

### Backend Layer Structure
```
entity/      → MyBatis-Plus entities (RescueCase, RescueTask, User) with @TableName/@TableId (Lombok @Data)
mapper/      → BaseMapper extensions; no XML needed for basic CRUD
service/     → Business logic; TaskService runs many concurrent tasks, persisted to the rescue_task table
dto/         → Request/response DTOs; ApiResponse<T> wraps all responses
              (code=200 success; fail() sets a non-200 code with msg)
config/      → SecurityConfig, CorsConfig, MyBatisPlusConfig, RestTemplateConfig, TaskSchedulerConfig
security/    → JwtUtil (JJWT, create/validate) + JwtAuthFilter (OncePerRequestFilter)
util/        → Sm2Util (SM2 C1C3C2 encryption for external auto-login password)
controller/  → REST endpoints (see API Routes below)
```

**Important**: `SecurityConfig` sets `.anyRequest().permitAll()` — the JWT filter runs but all routes are currently open. The filter populates `SecurityContextHolder` when a valid token is present but does not block unauthenticated requests.

### Frontend Layer Structure
```
src/api/     → http.ts (axios instance) + per-feature modules (auth.ts, task.ts, routes.ts)
src/stores/  → Pinia stores (auth.ts manages token + user state)
src/router/  → Vue Router (a `beforeEach` guard gates everything behind `/welcome`; see Router note)
src/layouts/ → MainLayout.vue wraps all pages (sidebar menu drives the routes below)
src/views/   → welcome/WelcomeView.vue (cover page, the only unauthenticated route);
              dashboard/DashboardView.vue; task/MultiTaskDashboard.vue (default /task),
              task/TaskView.vue (/task-single), task/TaskLogsModal.vue;
              order/OrderView.vue (/order), MultiOrderView.vue (/order-multi),
              OrderQueryView.vue, SupplierAccountView.vue
src/components/ → MapPicker.vue (AMap picker); task/CanvasProgress.vue, task/TaskCard.vue
src/constants/ → rescue.ts (RESCUE_TYPES / RESCUE_CATEGORIES / CATEGORIES_NEED_DEST, shared by both order pages)
src/types/   → Shared TypeScript types (task.ts)
src/utils/   → amap.ts (AMap JS API loader, geocode/regeo/district/driving-route helpers),
              mock.ts (random plate/name/phone + city→plate-prefix table for batch order creation)
```

**Router note**: `router/index.ts` has a `beforeEach` guard keyed on `localStorage.token`: unauthenticated visitors are pushed to `/welcome` (the cover page, rendered outside `MainLayout`), and an authenticated visit to `/welcome` jumps to `/dashboard`. There is no `/login` route — `LoginView.vue` still exists but is unrouted, so the axios 401 redirect to `/login` falls through to the catch-all → `/` → `/welcome`.

The axios interceptor in `http.ts` attaches `Bearer` token from `localStorage`, unwraps `ApiResponse.data`, shows Element Plus error messages on failure, and redirects to `/login` on 401.

### API Routes

| Method | Path | Auth | Description |
|--------|------|------|-------------|
| POST | `/api/auth/login` | No | Login, returns JWT |
| GET | `/api/cases` | JWT | List rescue cases (paginated, keyword search) |
| GET | `/api/cases/{caseId}` | JWT | Case detail |
| POST | `/api/cases/{caseId}/dispatch` | JWT | Dispatch technician (→ external supplierDispatch) |
| POST | `/api/cases/{caseId}/technician/sign` | JWT | Technician sign (→ jisSign) |
| POST | `/api/cases/{caseId}/technician/arrive` | JWT | Technician arrive (→ jisArrive) |
| POST | `/api/cases/{caseId}/technician/start` | JWT | Technician start (→ jisStart) |
| POST | `/api/cases/{caseId}/technician/complete` | JWT | Technician complete (→ jisComplete) |
| POST | `/api/callback/order` | No | Inbound webhook from external SOS platform |
| GET | `/api/external/order/{caseId}` | No | Proxy query to external SOS (passes `X-Sos-Token` → `esb-token` header) |
| POST | `/api/external/order/create` | No | Proxy create order to external SOS (`addOrderForDidi`; auto-supplies cached ESB token, `X-Esb-Token` optional) |
| GET | `/api/external/ping` | No | Connectivity check to external SOS base URL |
| POST | `/api/external/auth/login` \| `/refresh` | No | Server-side operator auto-login; returns/caches ESB token |
| POST | `/api/external/auth/app-login` | No | Technician App login (`?tech=hu\|chen`) |
| POST | `/api/task/start` | JWT | Start a GPS simulation task; returns `taskId` |
| POST | `/api/task/pause` \| `/resume` \| `/stop` | JWT | Control a task (`?taskId=` query param, accepts workId) |
| GET | `/api/task/status` | JWT | One task's state (`?taskId=`, accepts workId) |
| GET | `/api/task/status/all` | JWT | State of all active tasks |
| GET | `/api/task/logs` | JWT | Report history for a task (paginated) |
| GET | `/api/routes/list` | JWT | List saved routes (in-memory) |
| POST | `/api/routes/save` | JWT | Save route |
| DELETE | `/api/routes/{routeId}` | JWT | Delete route |
| GET | `/api/health` | No | Health check (returns `{status:UP}`; there is no `/actuator/*`) |

### External API Integration

`ExternalRescueApiService` calls `sos.jsecode.com` using `RestTemplate`. All calls forward the `X-Esb-Token` request header as `esb-token` to the external service. Responses use `retCode`/`retMsg` (not `code`/`msg`), and the single place that decides success is `ExternalRetCode.isSuccess`: **only `0` and `1` are success** (every observed success is `retCode=1` / `Operate Successful!`). Do not go back to "`>= 0` means success" — `retCode=10001` 「任务状态已变更，请刷新列表」 is an *error* that slipped through that rule and made `jisArrive` report success, marking the task `arrived` while the platform had moved on.

`ExternalOrderController` directly uses `RestTemplate` (not `ExternalRescueApiService`) for order query/create endpoints. Network errors (timeout, unreachable) return structured Chinese error messages suggesting `HTTP_PROXY_HOST`/`HTTP_PROXY_PORT` if the external service is unreachable.

**Auto image upload** lives in `CaseFileService`. For each required sample-image type (`requiredFlag=1` from `getRescueSampleImage`, currently 7 for `rescueCategory=1`/`rescueResult=36`) it picks a **random** file from `external.rescue.photo-dir` (default `/app/photo`) and uploads it to `oms/caseFile/uploadImage`, sleeping 3 s between images to stay under the platform's rate limit — so one case takes ~30-40 s. That dir is a bind mount → host `./photo/` (see `docker-compose.yml`), so adding/removing images takes effect immediately without rebuild/restart. Caveat: it uses `listFiles()` with **no extension filter** — keep only real images in `photo/` (a stray `.DS_Store`/dir could be randomly selected and fail the upload). The default path only resolves inside Docker; running natively, override `external.rescue.photo-dir`.

Two callers: `POST /api/external/caseFile/autoUpload` (manual, from 单任务模拟) and `TaskService.triggerComplete` when the task was started with `uploadPhotos=true` — the latter runs on `CaseFileService`'s own 2-thread executor so a 30 s upload never blocks the report scheduler. **Timing matters**: uploading the completion photo set while the case is only 技师已签收 has been observed to make the platform treat the case as complete and skip 到达/开始, so photos must go up *after* jisComplete, never during the run.

`ExternalAuthController` (`/api/external/auth/*`) is a **server-side auto-login proxy** so the frontend rarely needs to hand-enter a token:
- `POST /login` runs the external 3-step operator login (fetchVerifyCode → getPublicKey → `v2/login` with the password SM2-encrypted by `Sm2Util.encryptC1C3C2`) and caches the result per `loginName` for `token-ttl-minutes` (default 60). `POST /refresh` (or `forceRefresh=true`) forces a re-login. Verify code is fixed (`1234` in test).
- `getCachedToken()` / `getCachedToken(true)` expose the cached operator token to other beans. `ExternalOrderController` calls it for order query/create and retries once with a forced refresh if the external call rejects the token — so `X-Esb-Token` is auto-supplied when the client omits it.
- `POST /app-login?tech=hu|chen` performs the technician **App** login (single POST to `/api/auth/v2/appLogin`); its passwords in config are already SM2 ciphertext and are forwarded verbatim (no re-encryption, not cached). **Each technician must send their own `appUUID`/`deviceToken`** (`app-uuid-2`/`device-token-2` for the second one): the platform keeps one App session per device, so logging two technicians in from the same device identity silently invalidates the first one's token and every later jis* call answers `[-999] 无效的token凭证`. Adding a third technician means adding a third uuid/device-token pair too.
- All external calls retry transient failures (timeout/unreachable **and** truncated large-response extraction errors) up to `MAX_RETRIES` with linear backoff; HTTP 4xx/5xx are not retried.

Credentials and App-login device params live under `external.rescue.auth.*` / `external.rescue.app-login.*` in `application.yml` (env-overridable, e.g. `EXTERNAL_RESCUE_LOGIN_NAME`, `EXTERNAL_RESCUE_APP_PASSWORD`).

**`TaskController` note**: manually maps raw `Map<String, Object>` body → `TaskStartRequest` setters. When renaming/adding fields in `TaskStartRequest`, update `TaskController` setters too.

### TaskService (GPS Simulation)

`TaskService` runs **many concurrent tasks**, keyed by `taskId` (`TASK_<epochMillis>`) in an in-memory `ConcurrentHashMap<String, TaskContext>` and mirrored to the `rescue_task` table. Each task walks a list of route points, calling `ExternalRescueApiService.reportLocation()` once per `intervalSeconds` via a shared `ThreadPoolTaskScheduler` (`TaskSchedulerConfig`). State per task: `idle → running ↔ paused → stopped/completed`.

- **Persistence & restart**: `start`/`pause`/`resume`/`stop` and every report tick write status + `currentPointIndex` + serialized `logsJson`/`routePointsJson` to `rescue_task`. On boot, `@PostConstruct init()` reloads all rows with `status='running'` and reschedules them, so tasks survive a restart.
- **taskId vs workId**: lookups (`getStatus`, `getLogs`, pause/resume/stop) accept either the internal `taskId` or the external `workId` — active tasks are searched first, then the DB. Only one active (running/paused) task is allowed per `caseId`.
- **Auto technician flow**: when `autoTechnicianFlow=true` (requires `workId`), the task auto-fires jisSign on start, then jisArrive / jisStart / jisComplete as route progress crosses 25% / 50% / 100% (`triggerSign/Arrive/Start/Complete`, each with one retry via `tryWithRetry`). A technician can only hold **one** in-flight task on the external platform (`技师已经有执行中的任务，不能同时签收其他任务!`), so two concurrent auto-flow tasks sharing a jisId will strand all but the first at 供应商已调度 — which is why the batch page rotates technicians and caps a batch at the number of available ones.
- **Photo upload after completion**: `uploadPhotos=true` (column `rescue_task.upload_photos`) makes `triggerComplete` hand the case to `CaseFileService` once jisComplete succeeds. Existing databases need `ALTER TABLE rescue_task ADD COLUMN IF NOT EXISTS upload_photos BOOLEAN DEFAULT FALSE;` — `db/*.sql` only runs on a fresh Postgres volume.

### RescueCase Status Codes

`caseStatus` values from the external platform. **Verified** against live data on 2026-08-25 —
36 orders pulled through `POST /api/external/order/query` plus one case walked to completion:

| caseStatus | caseStatusName |
|---|---|
| `0` | 未派单 |
| `10` | 已派单，等待救援 |
| `36` | 已完成 |
| `40` | 已取消 |

**Unverified**: the supplier/technician intermediate steps (供应商签收 / 已调度技师 / 技师签收 / 到达 / 开始)
have their own codes, but none could be observed — no order sat in one of those states at the time, and the
`rescue_case` table is empty because the inbound callback is unused. An earlier version of this table listed
`20/30/40/50/60/70` for them; that guess is known wrong for at least `40` (已取消, not 技师已签收) and `70`
(完成 is `36`), so treat the remaining numbers as unknown and read the real value off an in-flight order
rather than trusting a remembered one.

What the code actually branches on: `TaskView.vue` and `MultiOrderView.vue` treat `< 10` as "needs
agent-assign" and `<= 10` as "needs dispatch"; nothing else keys off a specific numeric status, and every
status *shown* to the user comes from `caseStatusName`, not from a local lookup table.

### Auth Flow
1. `POST /api/auth/login` → returns JWT token
2. Token stored in `localStorage` and Pinia `authStore`
3. All subsequent requests attach token via axios request interceptor
4. 401 response → `authStore.logout()` + redirect to `/login`

### 多订单发起 (MultiOrderView, `/order-multi`)

Batch version of 订单发起: pick a 地市 + 条数 + 里程 and it generates that many orders with
auto-filled rescue addresses and destinations, then submits them one by one. All generation runs
in the browser against the AMap **web service** key (`VITE_AMAP_SERVICE_KEY`) — no backend change;
submission reuses `POST /api/external/order/create` per row.

Per row:
1. **救援地址** — random point inside `撒点半径` (default 10 km) of the selected city's center, then
   `regeo` → real formatted address + `adcode`, which becomes `rescueCountyCode`. Retries up to 4 points.
2. **目的地** — target km = `里程` × (1 ± `里程浮动`). Starts from a straight-line offset of
   `target / 1.3` on a random bearing, then calls driving-route planning and rescales until the actual
   driving distance is within ±15% of target (max 4 tries, keeps the closest; a bearing with no drivable
   route is rotated away). The displayed 里程 is the **driving** distance, not straight-line.
3. **车主信息** — `随机车主信息` on (default) gives each row its own random plate/name/phone; the plate prefix comes
   from `utils/mock.ts`'s city table (苏A/浙B/…, fallback 省简称+A) and stays editable. Off = fixed form values.

Preview-then-submit: rows land in a table (per-row 重新生成 / 删除), then 提交 sends them sequentially with
`发单间隔` between calls; each row shows 成功/失败 + caseId, failed rows can be re-submitted. Generation and
submission both honour the 停止 button. Conditions (not the city, which depends on lazy-loaded district data)
persist to `localStorage.multiOrderCond`.

**Simulating an order this page did not create**: the 待发列表 header has an order-number box — paste one or
several caseIds (comma/space separated) and each is pulled through `GET /api/external/order/{caseId}` and added
as an 已有订单 row carrying the platform's own 车牌/车主/救援地址/目的地. Such rows never take part in 发单
(`sendable()` only picks pending/failed ones); an order with no destination is added but not selectable, with the
reason spelled out in the 发单 column. Ids that fail to resolve stay in the box so they can be retried.

Import also reads back **who the case is already dispatched to** (`dispatchJisId` from
`queryRescueTaskListByCaseId`) and shows it on the row. That technician is then binding: the wave planner hands
such a row exactly that technician instead of the round-robin pick, and a batch that includes a row whose
technician has no token is refused up front (`X 已派给 胡伟，请把「令牌来源」切到这位技师`) rather than failing
later at jisSign with 技师编号不符. Rows already past 已派单 also skip agent-assign/dispatch entirely.

**Batch simulation**: successfully created rows (they need a caseId *and* a destination) can be ticked in the
table and run through the same flow `TaskView.vue` does one-at-a-time — 模拟选中 N 单 opens a params dialog
(令牌来源 / 救援机构ID / 技师ID / 技师姓名 / 车辆ID / 公司名 / 预计到达 / 速度 / 上报间隔 / 启动间隔 / 自动技师流程),
then per row sequentially: `queryOrder` → `agent-assign` if `caseStatus < 10` → `dispatch` if `caseStatus <= 10`
→ `queryTaskListByCaseId` for the workId → `planDrivingRoute` + `resampleRoute` at `speed/3.6 × interval`
→ `POST /api/task/start` (carrying `uploadPhotos` from the 完成后上传照片 switch, on by default). The photos
themselves are **not** uploaded by the page: the backend does it after jisComplete, so the batch keeps its pace
and the case is never completed early by an out-of-order upload. The row just shows a 完成后传照片 marker; the
upload's outcome shows up in the backend log (`[photo] …`). `autoTechnicianFlow` is only sent when a workId was found (the backend requires it).
The 模拟 column shows 准备中/模拟中/启动失败 + taskId, and once a batch has started, the page polls
`/api/task/status/all` every 5 s (stopping as soon as nothing is running) to light up 签收/到达/开始/完成 per
row alongside the task state and progress. That matters because the technician steps fire asynchronously in the
backend and a failure only reaches the log — a row sitting at 已跑完 100% with four dark nodes is the tell. Dialog defaults are
seeded from `localStorage.task_form_config` (written by 单任务模拟) and saved to `localStorage.multiOrderSim`.

**Two identities, do not mix them up**: 派单/调度 are operator actions and go out with the 坐席 token from
`/api/external/auth/login`, but 技师签收/到达/开始/完成 must go out with that technician's **App** token
(`/api/external/auth/app-login?tech=hu|chen`) — the external platform checks the signer against the dispatched
jisId and answers `登录的技师编号与派发的技师编号不符，不能签收！` otherwise, which strands the case at
caseStatus=30 while GPS reporting happily continues. So 令牌来源 picks the token stored on the task (used by the
auto technician flow and by `uploadAppCurPosition`), selecting a technician overwrites 技师ID/姓名 from the
app-login response (`acctId`/`realName`) and locks those fields, and 自动技师流程 + 坐席 is refused up front.

**轮转（多技师）** is the fourth 令牌来源 option and the one to use for a real batch: it app-logs-in every
technician in `TECH_OPTIONS` (hu, chen) and hands row *i* technician *i % n* — that technician's jisId goes into
the dispatch **and** their App token onto the task, so signer and dispatchee always match. Because of the
one-task-per-technician rule a batch is split into **waves** of `activeTechs.length` rows: a wave is started,
then the page waits (polling, with the queue hint under the progress bar) until none of its tasks is still
running before releasing the next one — one technician and five orders simply means five waves, run back to
back. 停止 breaks out of the wait, and a wave that never finishes is abandoned after an hour. Adding a third
technician means adding credentials under `external.rescue.app-login.*` (**with their own uuid/device-token**),
a `tech` value in `ExternalAuthController`, and an entry in `TECH_OPTIONS`.

### 供应商车辆管理（SupplierVehicleView `/vehicle-supplier` + PlatformVehicleView `/vehicle-platform`）

按《供应商车辆管理0821.docx》复刻的**纯前端**模块：不调后端、不碰 SOS 平台，数据全部存
`localStorage.vehicle_records`（`{ seq, vehicles }`），两侧页面读写同一份，所以「供应商提交 → 平台待审批 →
通过/退回」在浏览器里能真实跑通。首次进入自动播种约 33 辆（`stores/vehicle.ts` 的 `seed()`），保证每个子页都有数据。

- **数据模型** `types/vehicle.ts`：`approvalStatus` 只有 `not_updated | pending | rejected | approved` 四个存储值，
  **「已过期」是算出来的**（`utils/vehicle.ts` 的 `expiryOf`：年检或任一已投保险种到期），所以过期车辆自动从
  「未更新/审批通过」移入「已过期」子页，不需要人工改状态；审批中/被退回的车辆留在原子页（流程未走完）。
  临期阈值 `EXPIRING_DAYS = 30`（文档的「1 个月」）。
- **枚举** `constants/vehicle.ts`：车型分类（路修车/平板拖车/全落地板拖车/吊车/随车吊/叉车/地库专用拖车/其他改装特种车辆）
  自带 `tonnage: none|select|input` 规则与默认服务项目——平板拖车吨位是 3/5/8/10 下拉且区分黄蓝牌，路修车/叉车等不填吨位；
  三种保单（交强险/商业险/货物险）各自可选「无」；`SUPPLIERS` 是静态供应商名录（平台侧省市区级联的数据源，不走高德）；
  `CURRENT_SUPPLIER = SUPPLIERS[0]` 是供应商侧的演示身份，`CURRENT_MANAGER` 是平台侧审批人署名。
- **一键造数** `utils/vehicleMock.ts` + `VehicleGenDialog.vue`：条数 / 供应商 / 审批状态 / 临期比例 / 过期比例，
  车牌前缀跟随供应商所在地市，吨位与服务项目按车型规则匹配，**附件是内联 SVG 占位图**（`placeholderImage`，
  不做真实文件上传，也没有图像识别）；「未更新」车辆故意只给零星附件，对应文档的「请补充证照及相关附件」。
  造数条件存 `localStorage.vehicle_gen_opts`。
- **供应商侧**：三张临期提醒卡 + 五个子页（未更新/审批中/被退回/审批通过/已过期），查询条件车牌号码 + 服务项目
  （已过期页多一个过期类型）。提交审批前会用 `missingForSubmit` 校验，缺件时提示并直接打开编辑弹窗。
  新增/编辑弹窗有两个提交口：**保存（不提交）**留在「未更新」，**提交审批**进「审批中」；审批通过的车辆基本信息锁定
  （`lockBasic`），只能改保单/年检/附件，改完重新进待审批。
  工作台提醒进来的 `?soon=inspection|policy` 是**跨子页**的临期筛选（横幅 + 返回子页视图），`?tab=` 直接切子页。
- **平台侧**：五个子页（待审批/被退回/审批通过/未更新/已过期），查询多「供应商（省市区级联 + 名称）」，
  审批弹窗按文档还原（左基础信息 + 保单表格 + 审批备注，右附件预览），**不通过必须填退回原因**；
  审批通过/未更新/已过期页可禁用（`disabled`，状态列显示「已停用」）与删除。
- **仪表盘**：`DashboardView` 增加四张提醒卡（年检临期 / 保单临期 / 未更新 → 供应商侧，待审批 → 平台侧），
  计数来自 `useVehicleStore().reminders`。
- **表格** `components/vehicle/VehicleTable.vue` 两侧共用（`show-supplier` 控制供应商列，操作列走插槽）。
  注意 `console.css` 把 `--el-table-tr-bg-color` 设成了透明，固定列会透出下层文字，组件里用 `--vt-cell-bg` 补了不透明底色。

### Two-Token Pattern (Frontend)

`TaskView.vue` manages two separate tokens stored in `localStorage`:
- **SOS Token** (`X-Sos-Token`): used for querying order details from the external platform
- **ESB Token** (`X-Esb-Token`): used for technician lifecycle actions (sign/arrive/start/complete) AND GPS location uploads (passed as `esbToken` in task start params, stored in `TaskService`, forwarded to `uploadAppCurPosition`)

These are passed as custom headers and forwarded by the backend to the external SOS API. Note that order query/create no longer strictly require the client's ESB token — `ExternalOrderController` falls back to `ExternalAuthController.getCachedToken()` (see External API Integration) when the header is absent or rejected.

**GPS upload notes**:
- First point uploads after first `intervalSeconds` delay (not immediately on task start)
- `uploadAppCurPosition` succeeds without esb-token (`retCode=1`)

## Skill & Workflow Reference

### 开发工作流（Vue + Spring Boot）
| 场景 | 优先使用的 Skill |
|------|----------------|
| Vue 3 组件、Pinia、路由开发 | `frontend-patterns` |
| Spring Boot API、MyBatis-Plus、JWT | `springboot-patterns` |
| 测试驱动开发（写测试先行） | `tdd-workflow` |
| 提交、PR、分支管理 | `git-workflow` |

### 调研 & 搜索
| 场景 | 优先使用的 Skill |
|------|----------------|
| 快速搜索技术方案、库文档 | `tavily-search` |
| 深度研究、竞品分析、行业调研 | `deep-research` |

### 飞书（Lark）集成
| 场景 | 优先使用的 Skill |
|------|----------------|
| 发送消息、机器人通知 | `lark-im` |
| 文档创建与编辑 | `lark-doc` |
| 日历事件管理 | `lark-calendar` |
| 其他飞书能力（审批、任务、表格等） | `lark-approval` / `lark-task` / `lark-sheets` |

### 合规 & 安全
| 场景 | 优先使用的 Skill |
|------|----------------|
| 医疗数据隐私（PHI/HIPAA） | `hipaa-compliance` |
| DeFi / 链上金融安全 | `defi-amm-security` |
