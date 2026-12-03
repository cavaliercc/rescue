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
mvn test                              # Run all tests (~76; most cover com.rescue.agent and TaskService stop/resume)
mvn test -Dtest=ExternalRetCodeTest   # Run a single test class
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
The SQL files in `backend/src/main/resources/db/` are mounted to `docker-entrypoint-initdb.d` and auto-applied (alphabetical order) only on a **fresh** Postgres volume; existing DBs must run the `ALTER ... IF NOT EXISTS` migrations (`rescue_h5.sql`, `rescue_report.sql`) by hand.

The frontend has no test runner or linter configured; `npm run build` (vue-tsc) is the only type check.

### Environment
- Backend reads `DB_USERNAME`, `DB_PASSWORD`, `JWT_SECRET`, `EXTERNAL_RESCUE_BASE_URL` from env (defaults: `postgres`/`postgres`, dev secret, `https://sos.jsecode.com`); login JWTs last `JWT_EXPIRATION_MS` (default 30 days — it was 24 h and the 自然语言控制 page kept bouncing people back to `/welcome` with a 401)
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

**Important**: `SecurityConfig` sets `.anyRequest().permitAll()` — the JWT filter runs but almost all routes are open. The filter populates `SecurityContextHolder` when a valid token is present but does not block unauthenticated requests. The one exception is `/api/agent/**` (自然语言控制), which requires a valid JWT and answers a JSON 401 otherwise. Note that `api/http.ts` does **not** attach the Bearer token by itself (the Auth Flow section below is aspirational); `api/agent.ts` adds it per request.

### Frontend Layer Structure
```
src/api/     → http.ts (axios instance) + per-feature modules (auth.ts, task.ts, routes.ts)
src/stores/  → Pinia stores (auth.ts manages token + user state)
src/router/  → Vue Router (a `beforeEach` guard gates everything behind `/welcome`; see Router note)
src/layouts/ → MainLayout.vue wraps all pages (sidebar menu drives the routes below)
src/views/   → welcome/WelcomeView.vue (cover page, the only unauthenticated route);
              dashboard/DashboardView.vue; task/MultiTaskDashboard.vue (default /task),
              task/TaskView.vue (/task-single), task/TaskH5View.vue (/task-h5 H5模拟), task/TaskLogsModal.vue;
              order/OrderView.vue (/order), MultiOrderView.vue (/order-multi),
              OrderQueryView.vue (/order-query), CustomerOrderQueryView.vue (/order-customer), SupplierAccountView.vue;
              vehicle/SupplierVehicleView.vue (/vehicle-supplier), vehicle/PlatformVehicleView.vue (/vehicle-platform);
              report/ReportView.vue (/report 报备话术), report/ReportSceneView.vue (/report-scene 报备场景配置 + 模拟记录),
              report/ReportCaseBatchView.vue (/report-batch 报备用例批量), report/ReportAddView.vue (/report-add 新增报备),
              order/MultiPreDispatchView.vue (/order-predispatch 多任务预派单),
              order/ClaimOrderView.vue (/order-claim 一体化事故订单发起)
src/components/ → MapPicker.vue (AMap picker); task/CanvasProgress.vue, task/TaskCard.vue
src/constants/ → rescue.ts (RESCUE_TYPES / RESCUE_CATEGORIES / CATEGORIES_NEED_DEST, shared by both order pages)
src/types/   → Shared TypeScript types (task.ts)
src/utils/   → amap.ts (AMap JS API loader, geocode/regeo/district/driving-route helpers),
              mock.ts (random plate/name/phone + city→plate-prefix table for batch order creation)
```

**Router note**: `router/index.ts` has a `beforeEach` guard keyed on `localStorage.token`: unauthenticated visitors are pushed to `/welcome` (the cover page, rendered outside `MainLayout`), and an authenticated visit to `/welcome` jumps to `/dashboard`. There is no `/login` route — `LoginView.vue` still exists but is unrouted, so the axios 401 redirect to `/login` falls through to the catch-all → `/` → `/welcome`.
The same file reloads the page when a lazy route chunk fails to load (`router.onError` + `vite:preloadError`, at most once per 10 s): after a frontend redeploy an already-open tab asks for old hashed chunk names, gets 404, and the navigation used to fail silently — the 自然语言控制 page cleared the expired token but never reached `/welcome`, so every later message was a 401.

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
| GET/POST/DELETE | `/api/external/auth/manual-token` (+ `POST /verify?role=`) | No | 手动填写的 esb-token（`role=operator\|supplier`），见「手动令牌」 |
| POST | `/api/task/start` | JWT | Start a GPS simulation task; returns `taskId` |
| POST | `/api/task/pause` \| `/resume` \| `/stop` | JWT | Control a task (`?taskId=` query param, accepts workId) |
| GET | `/api/task/status` | JWT | One task's state (`?taskId=`, accepts workId) |
| GET | `/api/task/status/all` | JWT | State of all active tasks |
| GET | `/api/task/logs` | JWT | Report history for a task (paginated) |
| GET | `/api/routes/list` | JWT | List saved routes (in-memory) |
| POST | `/api/routes/save` | JWT | Save route |
| DELETE | `/api/routes/{routeId}` | JWT | Delete route |
| GET/POST/DELETE | `/api/report/config` `/categories` `/scenes` `/scenes/match` `/config/reset` `/customers` `/simulate` `/platform-submit` `/records` | No | 报备场景配置、客户名录代理、模拟报备记录（见「模拟报备」） |
| GET/POST/DELETE | `/api/external/report-cfg/category/*` `/scene/tree` `/detail/*` `/dict` `/app/categories` | No | 平台报备配置代理（分类/场景/客户分支，见「平台报备配置」） |
| GET/POST | `/api/external/claim/ping` `/allot-order` | No | 一体化事故订单：转发到内网 `openApi/claim/allotOrder`（见「一体化事故订单发起」） |
| POST/GET | `/api/external/order/query` `/order/by-key` `/order/sample-image` `/rms/task-list/{caseId}` `/oms/acct/list` `/caseFile/autoUpload` `/caseFile/uploadImage` | No | 其余订单/任务/照片代理（`ExternalOrderController`，经 `ExternalCaller` 自动补坐席 token） |
| GET/POST | `/api/external/pre-dispatch/accounts` `/info/{caseId}` `/vehicles` `/arrive-options` `/submit` | No | 多任务预派单（见「多任务预派单」） |
| GET/POST | `/api/external/vehicle/**` | No | 供应商车辆管理代理（见「供应商车辆管理」） |
| POST/GET | `/api/external/h5/gen-link` `/offline-dispatch` `/send-code` `/order-info/{h5Id}` | No | H5 模拟的坐席侧准备代理（见「H5 模拟」） |
| GET | `/api/health` | No | Health check (returns `{status:UP}`; there is no `/actuator/*`) |
| POST | `/api/agent/chat` | **JWT** | 自然语言控制：一轮对话（见「自然语言控制」） |
| POST | `/api/agent/chat/stream` | **JWT** | 同上，SSE 推送进度（阶段 / 工具开始 / 工具结束），最后一条是整轮回复 |
| GET | `/api/agent/config` | **JWT** | 大模型是否已配置 + 工具清单 |

### External API Integration

`ExternalRescueApiService` calls `sos.jsecode.com` using `RestTemplate`. All calls forward the `X-Esb-Token` request header as `esb-token` to the external service. Responses use `retCode`/`retMsg` (not `code`/`msg`), and the single place that decides success is `ExternalRetCode.isSuccess`: **only `0` and `1` are success** (every observed success is `retCode=1` / `Operate Successful!`). Do not go back to "`>= 0` means success" — `retCode=10001` 「任务状态已变更，请刷新列表」 is an *error* that slipped through that rule and made `jisArrive` report success, marking the task `arrived` while the platform had moved on.

`ExternalOrderController` directly uses `RestTemplate` (not `ExternalRescueApiService`) for order query/create endpoints. Network errors (timeout, unreachable) return structured Chinese error messages suggesting `HTTP_PROXY_HOST`/`HTTP_PROXY_PORT` if the external service is unreachable.

`supplierDispatch` carries **`realRescueCategory`（实际救援项目）and the platform overwrites the case's
救援项目 with it**, so it must always be the case's own `rescueCategory` read back from the order
(`MultiOrderView.dispatchCategoryOf` falls back to the queried `detail`, `TaskView.resolveRescueCategory` uses
`orderSummary` and re-queries when the order has not been looked up yet). The batch dialog's 调度项目 select is
the deliberate override: 保持订单原项目 (`sim.dispatchCategory === ''`, the default) keeps each row's own
project, picking a category means intentionally rewriting it on the platform. Both used to send a fixed value — the batch page sent
the page-level 生成条件, `TaskView` a hard-coded `'1'` — which silently turned 搭电/换胎 cases into 拖车 on dispatch.
`agentAssign` only sends caseId + rescueOrgId and never touches the project.

**Auto image upload** lives in `CaseFileService`. The required set is **per 救援项目**: `queryCaseInfo` reads
`caseFromOrgId` **and `rescueCategory`** off `queryOrderByCaseId` (after dispatch that field already holds the
project actually dispatched, see `realRescueCategory` above) and passes the category to `getRescueSampleImage`
— measured on 2026-08-26: 拖车 `1` → 7 required (`2,202,4,101,108,102,3`), 换胎 `2` → 6 (`…,104,105,…`),
搭电 `3` → 8 (`…,501,10301,10302,502,…`). `companyId=2200` and `rescueResult=36` are still fixed in the URL.
A project whose config has no `requiredFlag=1` entry returns 「没有必传照片，无需上传」 instead of throwing.
For each required sample-image type it picks a **random** file from `external.rescue.photo-dir` (default `/app/photo`) and uploads it to `oms/caseFile/uploadImage`, sleeping 3 s between images to stay under the platform's rate limit — so one case takes ~30-40 s. That dir is a bind mount → host `./photo/` (see `docker-compose.yml`), so adding/removing images takes effect immediately without rebuild/restart. Caveat: it uses `listFiles()` with **no extension filter** — keep only real images in `photo/` (a stray `.DS_Store`/dir could be randomly selected and fail the upload). The default path only resolves inside Docker; running natively, override `external.rescue.photo-dir`.

The manual `POST /api/external/caseFile/autoUpload` (单任务模拟's 自动上传照片 button) still uses the old `caseFile/uploadImage` all-at-once path.

**救援中分步上传**（`uploadPhotos=true` + 自动技师流程，`CaseFileService.uploadStepPhotosAsync`）follows the technician App
(H5 `app-signed.vue`): each config entry has `stepIdx/totalStep` — step 2 = 到场照 (现场照/人车合影/行驶证), step 3…N =
施救/完工照 (背车上下车/门头照/确认书, 搭电照…). jisSign → step 1, jisArrive → step 2, jisStart → steps ≥3, and
`TaskService.advanceTechnicianFlow` **does not fire the next jis* until the previous photo job is done** (App: 拍完才能点开始/救援完成).
If the route ends while photos are still uploading, the task stays `running` (≤15 min) so batch waves don't release the technician early.
Upload goes to H5's `oms/caseFile/uploadImageAndDrawWatermark` with the technician App token, the current GPS point
(`gpsType=gcj02`), `getAddressByLonLat` address and `fileTime`; it **requires header `from-where: didisosJisH5`**.
Progress is exposed as `photoMessage` in task status (in memory only). Verified 2026-10-29 on 2610292700008 (拖车, 3+4 photos,
ended 36 已完成); uploading step-2 photos at 供应商已调度 did not change the case status. Note the test platform returns the
image pixel-identical — no watermark is actually drawn, so `photo/` assets keep their original watermark.

`ExternalAuthController` (`/api/external/auth/*`) is a **server-side auto-login proxy** so the frontend rarely needs to hand-enter a token:
- `POST /login` runs the external 3-step operator login (fetchVerifyCode → getPublicKey → `v2/login` with the password SM2-encrypted by `Sm2Util.encryptC1C3C2`) and caches the result per `loginName` for `token-ttl-minutes` (default 60). `POST /refresh` (or `forceRefresh=true`) forces a re-login. Verify code is fixed (`1234` in test).
- `getCachedToken()` / `getCachedToken(true)` expose the cached operator token to other beans. `ExternalOrderController` calls it for order query/create and retries once with a forced refresh if the external call rejects the token — so `X-Esb-Token` is auto-supplied when the client omits it.
- `POST /app-login?tech=hu|chen` performs the technician **App** login (single POST to `/api/auth/v2/appLogin`); its passwords in config are already SM2 ciphertext and are forwarded verbatim (no re-encryption, not cached). **Each technician must send their own `appUUID`/`deviceToken`** (`app-uuid-2`/`device-token-2` for the second one): the platform keeps one App session per device, so logging two technicians in from the same device identity silently invalidates the first one's token and every later jis* call answers `[-999] 无效的token凭证`. Adding a third technician means adding a third uuid/device-token pair too.
- All external calls retry transient failures (timeout/unreachable **and** truncated large-response extraction errors) up to `MAX_RETRIES` with linear backoff; HTTP 4xx/5xx are not retried.

**手动令牌**（自动登录用不了时）：顶栏「令牌」按钮 → `components/layout/TokenSettingsDialog.vue`，贴一个从平台网页
F12 复制的 `esb-token`。两个槽位：`operator`（坐席，`getCachedToken()` 的所有调用方）和 `supplier`
（报备账号，`getSupplierToken()`，只用于 `problemReport/record/add`）。**填了就优先用、完全不走自动登录**——
`getCachedToken(true)` 也回手动令牌（被拒的可能是前端带来的旧头令牌），`/login` `/refresh` 直接回它并带 `manual:true`；
清除才恢复自动登录。`ExternalCaller` 遇 401 且在用手动令牌时**不重试**，标 `rejectedAt` 并提示去顶栏换，
顶栏每 60 s 拉一次状态，被拒就变红。`/manual-token/verify` 拿令牌调一次 `oms/getDictItemList` 判断平台认不认。
令牌存在 `app_setting` 表（`ManualTokenService` 启动时 `CREATE TABLE IF NOT EXISTS`，老库不用手工迁移），重启不丢；
后端会清洗粘贴值（去引号 / `esb-token:` 前缀 / `Bearer `），状态接口只回首尾几位。前端保存 / 清除后会同步
`localStorage.esb_token` 并发 `esb-token-changed` 事件（`stores/externalToken.ts` 的 `onEsbTokenChanged`）：
单任务模拟 / H5 / 订单发起 / 多订单页各自缓存了一份令牌放进 `X-Esb-Token`，头令牌比后端手动令牌优先，所以它们要跟着换。
⚠️ 手动令牌只解决「登录拿不到令牌」：2026-11-20 前后这台服务器上的后端连 `sos.jsecode.com:443` 都 connect timeout，
网络不通时令牌填了也没用，`verify` 会直说「连不上平台」。2026-11-29 实测已恢复（自动登录 + 查单正常）。

Credentials and App-login device params live under `external.rescue.auth.*` / `external.rescue.app-login.*` in `application.yml` (env-overridable, e.g. `EXTERNAL_RESCUE_LOGIN_NAME`, `EXTERNAL_RESCUE_APP_PASSWORD`).

**`TaskController` note**: manually maps raw `Map<String, Object>` body → `TaskStartRequest` setters. When renaming/adding fields in `TaskStartRequest`, update `TaskController` setters too.

### TaskService (GPS Simulation)

`TaskService` runs **many concurrent tasks**, keyed by `taskId` (`TASK_<epochMillis>`) in an in-memory `ConcurrentHashMap<String, TaskContext>` and mirrored to the `rescue_task` table. Each task walks a list of route points, calling `ExternalRescueApiService.reportLocation()` once per `intervalSeconds` via a shared `ThreadPoolTaskScheduler` (`TaskSchedulerConfig`). State per task: `idle → running ↔ paused → stopped/completed`.

- **Persistence & restart**: `start`/`pause`/`resume`/`stop` and every report tick write status + `currentPointIndex` + serialized `logsJson`/`routePointsJson` to `rescue_task`. On boot, `@PostConstruct init()` reloads all rows with `status='running'` and reschedules them, so tasks survive a restart.
- **taskId vs workId**: lookups (`getStatus`, `getLogs`, pause/resume/stop) accept either the internal `taskId` or the external `workId` — active tasks are searched first, then the DB. Only one active (running/paused) task is allowed per `caseId`.
- **Auto technician flow**: when `autoTechnicianFlow=true` (requires `workId`), the task auto-fires jisSign on start, then jisArrive / jisStart / jisComplete as route progress crosses 25% / 50% / 100% (`triggerSign/Arrive/Start/Complete`, each with one retry via `tryWithRetry`). A technician can only hold **one** in-flight task on the external platform (`技师已经有执行中的任务，不能同时签收其他任务!`), so two concurrent auto-flow tasks sharing a jisId will strand all but the first at 供应商已调度 — which is why the batch page rotates technicians and caps a batch at the number of available ones.
- **Photo upload during the rescue**: `uploadPhotos=true` (column `rescue_task.upload_photos`) uploads each step's photos after jisSign/jisArrive/jisStart and gates the next jis* on them (see 救援中分步上传). Existing databases need `ALTER TABLE rescue_task ADD COLUMN IF NOT EXISTS upload_photos BOOLEAN DEFAULT FALSE;` — `db/*.sql` only runs on a fresh Postgres volume.
- **Channel (APP / H5)**: `rescue_task.channel` picks how the technician side talks to the platform. `APP` (default) is everything above — App token, `ExternalRescueApiService`. `H5` reuses the exact same scheduler / route-walking / 25-50-100% triggers / photo gating / restart recovery, but位置上报 and the four jis* steps go through `H5RescueApiService` instead (see 「H5 模拟」). `isH5(entity)` is the one switch; nothing else in the loop changes.
  `KEFU` is APP with the four jis* swapped for the customer-service 「调度介入」 (`KefuIntervene` → `POST rms/jisSign|jisArrive|jisStart|jisComplete`
  `{caseId, taskId=workId, jsStatue, dataTransMethod:0, remark}` with the **客服账号** token, -999/401 → re-login once). Those endpoints do not
  check the signer, so a technician without an App account can be walked 22→30→32→34→36 (2026-12-02, 2612022700001 / 技师王).
  The task carries no technician token: GPS goes out tokenless, photos with the operator token.
  Two platform extras (from v3.0 `intervene-modal.vue`, handled in `KefuIntervene`): **人保系订单的到达要先有现场照**——平台回
  `[-1] 没有现场照片，不允许进行到达操作` 时 `CaseFileService.uploadLiveImage` 先传一张（`oms/caseFile/uploadLiveImage`，multipart，
  `fileType=13101` + 拍照时间 / 技师 / 区域 / 救援地址坐标），等 3 s 再带 `handleTime` + `rescueRealAddress*` 重点到达。
  2026-12-03 实测：1129 车友部落（2612032700006）要，5489 飞马（008）不要，所以是「被拒才补」而不是照前端的人保系名单；
  App 通道（胡伟，5478 的 007）根本不要。**代驾单（rescueType=9）完成**带 `transferVehicleGpsKm`（模拟路线里程）——建不了代驾单，未实测。

### H5 模拟（TaskH5View `/task-h5` + TaskService 的 H5 通道）

和单任务模拟跑一样的流程，但**技师端全部走技师 H5 页面（`jisH5`）那套接口**，身份不是技师 App token，而是
**H5 链接里的 id + 任务级设备号 + 短信验证码**。为什么要单独一条路：H5 是发给「线下技师」用的，签收要短信验证码，
没有 App token。

**接口契约**（`H5RescueApiService`，2026-11 实测）：
- openApi/H5 调用（getOrderInfo / 验证码 / 设备号 / jis* / uploadJisPosition / getSampleImageAndCasePicture）
  **不带 token**，只要 `from-where: didisosJisH5` 头。
- POST body 要 `JSON → base64 → text/plain`；GET 不编码。成功响应 `retCode==1`；带 `data`（字符串）时是 base64 要解码
  （getOrderInfo / 取照片清单有 data，jis* / uploadJisPosition 的成功响应是纯 `{retCode,retMsg}` 无 data）。
- 验证码校验 / 设备号校验（`checkMobileVerifyCode` / `checkCaseIdDeviceNumber`）用**普通 JSON**（不编码）。
- genH5Link（`rms/openApi/H5/genH5Link/{rescueType}/{caseId}/{caseFromOrgId}/{caseToOrgId}`，明文 JSON）与派线下
  （`rms/offline/*`）是**坐席**接口：用运营 esb-token、普通 JSON、不带 from-where，token 失效自动强刷重试一次。

**关键：普通 dispatch 不行，必须「派线下」。** 用 `supplierDispatch`（单任务模拟那条）调度后，`getOrderInfo` 一直回
`[-1] 订单尚未调度`。H5 这条要用 `rms/offline/supplierDispatchExecutive`（首调，无 taskId）/ `orgDispatchUpdate`（改调，带 taskId），
**都带 `executeFlag:"3"`**（H5 执行方式）。派完 `getOrderInfo` 立刻可用。

**验证码只有签收这一次需要**，且响应不含码（靠真实短信，测试号 18912979138）。`checkMobileVerifyCode` 成功后设备号
与该单绑定，之后到达/开始/完成/GPS 只要 `checkCaseIdDeviceNumber`（不再要码）。所以 **H5 模拟是「签收半自动」**：
前端发码 → 人填码 → 启动；设备号由后端**任务级**生成（`h5sim-<uuid>`）并入库，之后每步都用它。

**启动**：前端（`TaskH5View`）准备阶段 查单 → agent-assign（`caseStatus<10` 才派）→ 派线下（executeFlag=3）→
genH5Link 拿 `h5Id` → 查救援任务号 `workId`（传照片用；`uploadPhotos = 开关 && !!workId`，**取不到 workId 照片开关直接关**）。
查 workId 走 `GET /api/external/rms/task-list/{caseId}`，这个代理和订单查询一样走 `ExternalCaller`——前端准备阶段不带 token，
**靠后端自动补缓存坐席 token**；曾经它是手写 try/catch、不带 token 就回「请求头缺少esb-token」，于是 workId 一直空、H5 单从不传照片。
然后发码拿 `sno`、人填 `verifyCode`，调
`POST /api/task/start`（`channel:"H5"` + `h5Id`/`jisPhone`/`verifyCode`/`sno`/`workId`/`uploadPhotos` +
`autoTechnicianFlow:true` + routePoints）。后端 `start()` 里 H5 的 `triggerSign` 在启动时
`checkVerifyCode → checkDevice → jisSign` 一次做完（验证码/sno 只在 `TaskContext` 里，不入库），之后 GPS + 25/50/100%
自动到达/开始/完成。jisComplete 要的 `rescueCategory` 从 `getOrderInfo` 的 `rescueCategoryList` 取一次后缓存。

**非拖车单（无目的地）跑路线**：搭电/换胎/送油等项目在平台上没有目的地，预览路线时就近随机一个终点——
和多订单发起同一套做法，`pickDestination` 已抽到 `utils/amap.ts` 两处共用（按「随机终点里程」默认 5 km 从救援点
反推、驾车路径校正到 ±15%）。终点只进 GPS 轨迹和 `/api/task/start` 的 `destination`，**不回传平台**（那单在平台上
依旧无目的地）；预览按钮只要有救援起点就能点，随机终点在路线信息上标「随机终点」tag。订单自带目的地（拖车）时照旧用真实终点。

**照片走 H5 自己的清单**：`uploadPhotos=true` + 有 `workId` 时，分步上传（复用 `CaseFileService.uploadStepPhotosAsync`）
对 H5 通道用 **`getSampleImageAndCasePicture/{h5Id}`**（按 h5Id 直接返回这单每步要拍什么，含 stepIdx/pictureType），
而非 App 的 `getRescueSampleImage?companyId=2200&rescueCategory=`；`caseFromOrgId` 从 `getOrderInfo` 取。上传仍走
`oms/caseFile/uploadImageAndDrawWatermark` + `from-where` 头，H5 任务没 token 就**回退坐席 token**（已验证能传）。
**空驶照（pictureType=207）正常完成流程不传**——它是技师放空/空驶结算才拍的，H5 页面处处 `!== PictureType.KongShi`
排除它，分步上传里一并排除。实测拖车单：到场 3 张（现场照2/人车合影202/行驶证4，stepIdx=2）+ 施救 4 张
（背车上101/门头108/背车下102/确认书3，stepIdx≥3），jisComplete 不强制照片。

**jisComplete 不强制照片**：那堆必拍照只是 H5 页面前端的校验，后端完成接口不卡，所以模拟即使不传照片也能走到 36 已完成。

**老库迁移**：`db/rescue_h5.sql`（ALTER 都是 IF NOT EXISTS，给 `rescue_task` 加 `channel/h5_id/device_number/jis_phone`），
文件名排在 `rescue_case.sql` 之后。`TaskController` 手工映射 `channel/h5Id/jisPhone/verifyCode/sno`（加字段两边都要改）。

**已实跑验证**（2026-11-03）：订单 2611032700003/004 经 `TaskH5View` 的完整流程走到平台 36 已完成——
H5 验证码签收、GPS 上报、到达/开始按 H5 清单自动补拍、完成；004 确认空驶照(207)被跳过（施救照 4 张而非 5 张）。
测试建的 2611032700001/002/003/004 都是 H5 联调用的测试单，现已全部 36 已完成，可忽略（平台订单不支持删除）。

### 自然语言控制（AgentChatView `/agent` + `com.rescue.agent`）

用 OpenAI 兼容协议的 chat.completions（`tools` / function calling，非流式）驱动本系统。工具是**意图级**的——
不要把一百来个原始接口逐个暴露成工具（流程规则如 `<10` 才派单、`<22` 才调度、`realRescueCategory` 必须是原项目、
技师步骤必须用该技师的 App token，只靠工具描述模型迟早会串错，而平台订单删不掉）。写操作一律**先预检、用户确认后才执行**。
「模拟报备」（本地规则引擎）不在 AI助手里做，报备只走平台真实提交。

- **配置**：`agent.llm.*` ← `.env` 的 `LLM_BASE_URL`（形如 `https://host/v1`，后端拼 `/chat/completions`）、`LLM_API_KEY`、
  `LLM_MODEL`，可选 `LLM_TIMEOUT_SECONDS`（默认 120）、`LLM_USE_PROXY`（默认 false：`HTTP_PROXY_*` 是给 SOS 平台的）、
  `AGENT_MAX_ROUNDS`（默认 8）。没配时 `/config` 回 `configured:false` + 缺哪几个，页面顶部提示。
- **请求体要缓冲**：`LlmClient` 用 `BufferingClientHttpRequestFactory` 包一层，请求带 `Content-Length`——Spring 6.1 的
  `SimpleClientHttpRequestFactory` 默认分块发送，有的兼容服务 / 网关读不了分块请求体（端到端测试时踩到过）。
- **会话无状态**：前端（`localStorage.agentChat`）每次把 user/assistant 文本历史整段带上来；后端 `AgentService.sanitize`
  只收这两种角色的纯文本（丢掉 system 等）、最多 20 条、最后一条必须是 user。工具调用的中间消息只活在这一轮里，
  执行过的工具以 `steps`（名字 / 参数 / 成败 / 结果预览 / 耗时）回给页面折叠展示。单个工具结果喂给模型前截到 8000 字符。
- **工具**（`RescueAgentTools`，直接调现有 controller / service 的 Java 方法，坐席 token 自动补齐与页面一致）：
  只读 `platform_status` `query_order`（订单详情 + 救援任务）`find_orders_by_key` `list_orders`（每行只留 14 个字段）
  `task_status` `task_logs` `list_customers` `list_platform_report_scenes` `list_report_records`；
  `batch_status` `action_history` `tech_busy` `list_duty_records` `list_abnormals`；写 `create_orders` `simulate_order` `simulate_orders` `resume_order` `dispatch_order` `cancel_task` `empty_run` `retract_order` `cancel_order` `submit_report` `task_control`（pause/resume/stop）
  `audit_order` `add_duty_record` `respond_order` `update_rescue_category` `arrive_order` `update_book_time` `add_rescue_case` `reorder_case` `update_address`（见下面「订单运营类工具」）。结果先 `compact` 去空字段。
  工具抛异常 → `{error: 原因}` 交还模型，不中断这一轮。`AgentToolRegistry` 与传输无关，以后包 MCP 只换 `openAiTools()`。
- **确认机制**（`PendingActions`）：写工具的 handler 只做预检并返回 `Proposal(title, summary, executor)`；`AgentService`
  把它登记成待确认操作（绑当前登录用户、内存、10 分钟过期），给模型的 tool 结果是 `status=awaiting_user_confirmation` + 说明，
  回复里的 `actions` 让页面渲染「确认执行 / 取消」。`POST /api/agent/actions/{id}/confirm|cancel` 取出即移除（重复点不会执行两次），
  执行失败不保留、要重来就再问一次。确认 / 取消后页面追加一条「【已执行】/【执行失败】/【已取消】…」的 assistant 消息，
  随历史回传，模型据此知道到底执行了没有。执行结果带 `taskId`（`simulate_order`）时，那条消息下挂 `components/agent/TaskProgressCard.vue`：
  每 5 s 拉 `/api/task/status`，显示进度 / 签收·到达·开始·完成 / 上报点数 / 照片进度，跑完或连续 3 次失败就停，keep-alive 切走时暂停。
  **后端重启后确认卡照样能点**：执行动作是闭包只在内存，所以 `agent_action_log` 另存工具调用的原始参数（`args` 列，启动时 `ADD COLUMN IF NOT EXISTS`）。
  内存里找不到时 `ActionLog.takeStored` 原子地把库里那条本人的 pending 标成 `executing` 取出，用同样的参数把工具**重新预检**一次，
  说明和卡上一字不差才执行；不一样（建单的随机车牌地址、随机终点路线一重抽就变，或平台状态变了）就不执行、记失败并列出差异行，让用户重新发起。
  取消不用重新预检；超过 10 分钟照样过期。
- **免确认**（页面右上角开关，`localStorage.agentAutoConfirm`，默认关）：`POST /api/agent/chat` 带 `autoConfirm:true` 时，
  写工具预检通过就在这一轮里**直接执行**——仍然 `PendingActions.register` + `confirm`（操作记录照常），`Action.state` 回 done / failed
  带 `result` / `error`，tool 结果给模型的是 `status=executed` / `failed`；页面照手动确认的样子追加「【已执行】/【执行失败】」说明和进度卡。
  一轮最多自动执行 `MAX_AUTO_ACTIONS`=3 个，多出来的照常等确认；系统提示里另加一段，让模型只在用户明确要求时才调写工具。
  预检拒绝的照样拒（技师被占、订单已结束…）。2026-11-30 用真实模型 + 假单号任务验证：开着「暂停任务」直接暂停，关着照常出确认卡。
- **`simulate_order`**（`OrderSimulation`）= 多订单发起 `simulateRow` 的服务端版（单技师）。`plan()` 只读预检：
  只收 **caseStatus ≤ 22** 的单（25 救援中 / 36 / 38 空驶 / 40 一律拒，自动流程从 jisSign 开始，>22 必然失败）、
  要有救援坐标、该单和该技师都不能已有活跃任务（`TaskService.activeTaskIds`）；**已调度的单只能用派单技师**
  （指定别人就拒）；未调度的单用指定技师，没指定挑第一位空闲的（先 hu / chen，再 1057 别的技师）。
  **技师不限 hu / chen**：`OrderSimulation.candidates()` = hu / chen + `VehicleTasks.bindings()`（1057 绑了车的技师），`tech` 可以是
  key / 姓名（唯一包含也行）/ jisId。没有 App 账号的技师（`Tech.app()==false`，key=jisId）任务走 `KEFU` 通道、由客服账号代点，确认卡会写；
  已调度给非 hu/chen 的单也照此跑。没点名技师、默认那位在平台上被别的单占着时，`RescueAgentTools.swapBusyTech` 自动换一位本地和平台都空着的
  （路线不重算，确认卡第一条 ⚠ 写明换人）。`resume_order` / `tech_busy` / `simulate_orders(techs)` 同样认这些技师；批量不点名时用 1057 所有绑了车、本系统手上没任务的技师（见下）。
  车辆默认按 `preDispatch.vehicles`（供应商账号查监控中心）找技师绑定的在线车，`AGENT_VEH_ID` 可固定。
  **平台自动派给别家的单先改派**：2026-11-30 起平台新单约 50 秒后自动派到 1030 三盟。订单还在「已派单」(10) 且 `caseToOrgId`
  不是要派的机构（默认 1057）时 `needAssign=true`，确认卡写「改派：从「三盟（1030）」改派给救援机构 1057」，执行时照样 `agentAssign`
  （对 10 的单有效，2611302700017 实测）；别家已签收（20）直接拒。查车按派给的那家。批量模拟走同一个预检，确认卡每单也会注明「先从…改派」。
  **已实跑验证**（2026-11-30，临时后端 + grok-4.7 + 真实平台）：2611302700019 被平台自动派到 1035 菜鸟救援 →「用胡伟把 019 跑完」→
  确认卡写改派 → 改派 + 调度 + 全流程，36 已完成。2611302700020（免确认开着）「调度给胡伟」直接执行 →「换成陈」先撤回胡伟再调度陈 →
  「模拟 020」直接启动，陈跑完，36 已完成。
  `run()` 重新预检后按 **随机终点（无目的地时）→ 路线规划 + 重采样 → 技师现登录 → agentAssign(<10) → supplierDispatch(<22，
  `realRescueCategory`=订单原项目) → 取 workId（调度后最多等 3×1.5 s）→ `taskService.start`** 执行；路线在动平台之前算好，
  规划失败订单不动。中途失败的报错会带上已完成的步骤。没取到 workId 就关掉自动技师流程和传照片。
  ⚠️ 技师身份按 key 缓存（acctId 稳定），预检**不重新登录**——同一设备再登录可能挤掉该技师正在跑的任务的 token；
  只在第一次（重启后）和 `run()`（技师已确认空闲）时登录。
- **`create_orders`**（`OrderCreation`）= 多订单发起 `buildRow` + `bodyOf` + `submitAll` 的服务端版。`plan()` 不碰平台：
  `AmapService.district` 按名字找地市（省级只认直辖市，说「江苏」会让用户说到地市）→ 中心 `spreadKm`（默认 10）内
  `randomPoint` 撒点 + `regeoDetail` 拿地址 / adcode（最多 4 次）→ 拖吊类（`OrderMock.CATEGORIES_NEED_DEST`，与
  `constants/rescue.ts` 一致）按 `mileageKm` ±10% 走 `pickDestination` → 随机车牌（前缀按撒点的省 / 市推）/ 车主 / 电话。
  确认卡逐行列出，**`run()` 提交的就是这几行**，不重新生成。请求体与 `bodyOf` 逐字段一致；坐席 token 用 `getCachedToken()`，
  回 token 类错误时强刷一次；回「…未开通…」就停（同批后面必然一样失败）。一次 ≤ 10 单；来源机构默认
  `agent.create.case-from-org-id` ← `AGENT_CASE_FROM_ORG_ID`（1069）；故障描述按项目给默认（`defaultDesc`）。
  随机车主 / 车牌表和救援项目字典在 `OrderMock`，是 `utils/mock.ts` / `constants/rescue.ts` 的照抄，两边改动要同步。
  「建完再模拟」靠确认后的「【已执行】…订单号」随历史回传，模型下一轮再对单号调 `simulate_order`。
- **停止点 `stopAfter`**（`simulate_order` / `simulate_orders` 参数）：`dispatched` 只派单 + 调度、不启动模拟（已调度的单拒）；
  `signed` / `arrived` / `started` 让自动技师流程走到那一步（且该步照片传完）就把任务收成 completed，后面的 jis* 不点；
  不传 / `completed` 走完全程。存在 `rescue_task.stop_after`（`TaskService.init` 启动时 `ALTER TABLE … ADD COLUMN IF NOT EXISTS`，
  老库不用手工迁移；`/api/task/start` 也收 `stopAfter`），重启恢复照样生效。⚠️ 停在中途后**技师在平台上一直挂着这单**
  （一人同时只能一个执行中任务），所以批量带中途停止点时每位技师只能分一单；之后用 `resume_order` 续跑。
- **`resume_order`**（`OrderResume` + `TaskService.latestFlow` / `continueFlow`）：停在中途（停止点或某个 jis* 失败）的单接着走。
  **不新建任务**，而是让这单最近一次的模拟任务原地复活：同一个 taskId、日志接着记、`stop_after` 换成新的（默认走到完成）、
  状态改回 running 后走 `restoreTask` 重新调度——剩下的点照常上报，步骤照常按 25/50/100% 和照片闸门触发；
  路线已用完就每一拍推一步（`reportTick` 的 idx ≥ size 分支）；还没签收的先补签收。预检：平台 36/38/40 拒、
  本系统没记录拒、还在跑 / 暂停中拒（暂停用 task_control）、H5 通道拒、没开自动技师流程拒、技师不是 hu/chen 拒、
  技师手上有别的活跃任务拒、停止点不在当前步骤之后拒。执行时技师**现登录**换新 token 再 `continueFlow`（停下期间旧 token 可能被挤掉）。
  `simulate_order` 拒 >22 的单时会提示改用续跑。
  **已实跑验证**（2026-11-30，临时后端 + grok-4.7 + 真实平台，全程经对话 + 确认接口）：建单 2611302700008（南京搭电）→
  「派给胡伟，执行到已到达」（自动匹配车 879，4.5 km / 10 点）→ 签收、到达、到场照 3/3 后在第 4 点收尾，**平台 25 救援中** →
  「接着跑完」→ 同一任务从第 5 点接着报，开始 + 施救照 5/5 + 完成，平台 36 已完成。
- **`dispatch_order`**（`OrderDispatch`）：派单 / 改派给救援公司 + 调度给技师，不跑模拟，一张确认卡。平台「人工派单」`rms/agentAssign`
  + 「供应商人工调度」`rms/supplierDispatch`，坐席令牌，`realRescueCategory` 一律订单原项目。公司可给编号或名称（`rescueCompanyList` 模糊查，
  多家就列候选）；不给时未派单的派给 1057、已派单的保持原公司。**平台建单后常自动派给别家**（2611302700016 被自动派到 1030 三盟），
  此时给了别的公司就是改派（status 10 才行，≥20 已被签收拒）。已调度（22）的单再给一位技师就是**换技师**：先撤回当前救援任务
  （`OrderClosing` 的 taskCancel，技师到达即任务状态 ≥32 后不行）、订单回到 20，再调度新技师；调度后不能改派公司。技师按那家公司监控中心里
  **在线且绑了技师的车**按姓名匹配（`PreDispatchController.vehicles`，要那家的调度账号），车一起带上——1057 除了胡伟 / 陈还有
  技师王 / 岳京礼 / 张林林；他们之后也能 `simulate_order`（没有 App 账号，客服代点，确认卡会说明）。
  接了自己系统的救援公司（如 2114 重庆同协）派单时平台要先调对方接口，对方不通时 `agentAssign` 回
  「[-1] 对接供应商系统接口派单失败…<对方地址> 404…」加一大段原始响应；`ExternalRescueApiService.explainSupplierSystem`
  把它换成一句话（对方地址 + 状态码 + 换一家派），原文只进日志。所有派单入口（AI助手 / 订单页）都走这一处。
  2026-12-03 再派 2114 已经成功（对方系统自动签收到 20），所以这条只在单测里覆盖。
- **`cancel_task` / `empty_run`**（`OrderClosing`）：不想跑完的单把技师放出来。语义照平台前端 v3.0，都用坐席令牌：
  - **取消救援任务** = `rescue-info.vue` 任务行「取消任务」**`POST rms/taskCancel {caseId, taskId}`**：任务变 40、技师撤回，
    **订单回到 20 供应商已签收**，之后能重新派技师 / 重新模拟（2611302700011 实测）。**到达后不行**：平台回
    `[已到达->已取消：错误的操作流程]`，所以救援任务状态 ≥ 32 时预检直接拒、让用 `empty_run`。
  - **技师空驶** = `intervene-modal.vue` 客服介入 **`POST rms/jisEmptyDriver`**（`caseId` + `taskId`=救援任务号 +
    `jsStatue:"jisEmptyDriver"` + `handleReason`（字符串，字典 `EMPTY_DRIVER_REASON`，默认「1 用户取消」）+ `remark` + `dataTransMethod:0`）：
    订单变 **38 空驶**、这单结束（2611302700010 / 011 在 25 救援中实测）。
  - **收回订单**（`retract_order`）= 订单详情的「收回」**`POST rms/retractToAgent {caseId, handleReason, remark}`**（原因字典
    `AGENT_ORDER_RETRACT_REASON`：1 联系不上服务商 … 99 其他，默认 99）：订单从救援公司收回、**回到 0 未派单**，当前救援任务一起变 40、
    技师马上放出来（车上查不到任务了）。2026-11-30 实测 10 已派单 / 20 别家已签收 / 22 已调度 / **25 技师已到达** 都能收
    （2611302700023 / 024，接口来自 `ai-control` 清单）——到达后想重来不用空驶。收回的单这次没有被平台再自动派走（等了几分钟仍是 0）。
    `simulate_order` 遇到**别家已签收 / 已调度**（20 / 22 且 `caseToOrgId` 不是要派的机构）的单不再拒，而是 `retractFirst`：
    确认卡写「先收回」，执行时 `OrderClosing.retractForReassign` → agentAssign → 调度（024 被 3497 签收后实测）。
  - **取消订单**（`cancel_order`）= 订单详情「取消订单」弹窗（`cancel-order-modal.vue`）的代理商分支
    **`POST rms/agentStaffCancel {caseId, handleReason, handleSubReason, remark, dataTransMethod:0, cancelType:0}`**，
    **必须用客服账号**（`kefugm@1000`，`external.rescue.cs-auth.*` ← `EXTERNAL_RESCUE_CS_LOGIN_NAME` / `EXTERNAL_RESCUE_CS_PASSWORD`，
    密码不填用坐席密码；`ExternalCaller.callAsCustomerService`）：坐席 admin@1000 只有「投诉取消」权限，没投诉的单回
    「该订单无投诉，您没有取消该订单的权限」；供应商 `rms/supplierCancel` 只能取消自己建的单；通用取消 `order/cancelOrder` 平台后端没有（404）。
    原因字典 `AGENT_CANCEL_REASON#0`（来源 1351 / 4944 用 `#1351` / `#4944`），原因 1~5 有子原因
    （`GET oms/getSubDictItemList/AGENT_CANCEL_REASON/{原因}`，6 及以后回 4098），默认「5 重复报案 / 21 误操作」。
    订单变 **40 已取消**，36 / 38 / 40 预检拒。用户说「取消订单」就出取消卡；想重来（回到未派单）用收回。
  - **批量取消**（`cancel_orders`，`OrderBatchCancel`）：清理测试单。候选三选一——`caseIds`；`source=agent`（默认）= 操作记录里
    `create_orders` 成功结果中的「订单号 xxx」，按确认日期（北京时间）过滤，不会碰到别人的单；`source=platform` = 平台订单列表按报案日期找
    （可加 `caseFromOrgId`，平台不认这个条件也会在本地再滤一遍，最多翻 300 行，已结束的直接略过）。逐单走 `OrderClosing` 的取消预检
    （4 路并发），一张卡列出要取消的 + 跳过的（已结束 / 预检失败 / **本系统模拟还在跑或暂停**——默认跳过，`includeRunning=true` 才取消）；
    原因 / 单号写错整批报错。确认后逐单 `OrderClosing.run`（执行前各自再预检），单个失败记下接着下一单；一次最多 30 单。
    工具用 setter 注入（`RescueAgentTools.setBatchCancel`）。2026-12-02 实测：建 2612022700005 / 006 →「把今天建的测试单都取消掉」→ 两单 40。
  - **救援任务状态**（`queryRescueTaskListByCaseId` 的 `list[].taskStatus`，任务号在 `taskId` 字段）：22 已调度 / 30 已签收 / 32 已到达 /
    38 空驶 / 40 已取消 / 44 已结束（旧单上看到，含义未细究）。**取当前任务要跳过 40 / 44**：撤回后再派，列表里同时有旧的已取消任务和新任务，
    拿旧的签收平台回「[10002] 任务已取消，请刷新列表」——`OrderSimulation.firstRescueTask` 已跳过，且这次调度过就一律重新取任务号。
  - 两者执行前重新预检（任务号变了就拒）、成功后停掉本系统这单还在跑的模拟任务并回查平台状态；平台拒绝就抛、不停本地任务。
- **`tech_busy`**（`TechBusy` + `VehicleTasks`）：技师在平台上被哪几单占着。**先走快路**（2026-11-30 起，接口从 `ai-control/catalog`
  的 v3 接口清单里找到）：`GET oms/queryBindVehJis/{1057}`（车 ↔ 技师，缓存 10 分钟）→ `GET oms/monitorCenter/vehTaskList/{vehId}`
  （车上当前任务，4098 = 没有），坐席令牌，热的时候工具 1.3 s。快路查不到「调度时没带车」的单；技师没绑车 / 接口失败才退回下面的扫描，
  用户说「全面扫描」时 `deep=true` 也走扫描。模拟 / 批量预检的 `blockingFor` 同样先走快路（实时数据，不用再现查确认）。
  以下是扫描路：平台没有按技师查任务的接口，只能按报案日期扫最近 N 天（默认 14）的在途单
  （caseStatus 20/22/25/30）逐单查救援任务的 `dispatchJisId`；任务状态 ≥30 且不是 38/40/44 算「执行中」（挡签收），22 只算已派未签收。
  在途单的任务查询 6 路并发，结果缓存 60 秒；`simulate_order` 预检也用它（14 天，`prefetch` 和路线规划同时跑）：技师被别的单占着就在派单前拒，
  并说是哪一单、怎么处理（撤回 / 空驶 / 换人）。`simulate_orders` 预检同样查：被占着的技师不分单（确认卡上写明），
  绑定给他的单整批拒，能用的技师全被占也整批拒；只派单（`stopAfter=dispatched`）不占技师、不查。
  缓存：直接问（`check`）用 1 分钟内的结果；模拟预检（`blockingFor` / `prefetch`）用 10 分钟内的，但缓存说「被占」时现查那一单确认还占着才拒
  （防止拿过期缓存误拒）；缓存说「空」而实际被占由「签收失败立刻停」兜底。耗时（2026-11-30 实测）：冷扫描约 11 s（近 14 天 ~110 单，
  慢在订单列表分页）；同一单预览冷缓存工具 11.6 s / 整轮 17 s，热缓存 1.6 s / 整轮 6.8 s（拖车单自带目的地；无目的地的单另加 4~8 s 路线规划）。
- **批量模拟已实跑验证**（2026-11-30，临时后端 + grok-4.7 + 真实平台）：建 2611302700013 / 014 → 「批量模拟」→ 胡伟、陈各一单并行，
  签收 / 到达 / 开始 / 完成全自动、两单 36 已完成，整批约 6.5 分钟。
- **过程中报备**：`simulate_order` 带 `reportScene`（+ `reportAt` signed/arrived/started/completed，默认 arrived，+ 录入值）时，
  预览就用 `ReportFiling.plan(params, assignTo)` 把场景和录入值定好写进确认卡（订单还没派、模拟会先派给 1057 的也放行），
  执行后 `TaskService.onStage(taskId, stage, hook)` 挂钩子：那一步 jis* 成功时（`fireReportIfDue` 里）异步提交，结果进任务状态的
  `stageNote`、进度卡显示「报备：到达后：…」。注册时那一步已过（签收在 `start()` 里同步做完）就马上跑。钩子**落库**（`task_stage_hook`，`JdbcStageHookStore` 启动时建表）：
  只存 `kind` + `payload`（报备是 `ReportStageHook` 把 `ReportFiling.Plan` 存成 JSON），处理者（`StageHookHandler`）构造时向 `TaskService.registerHookHandler` 登记；
  每一步成功时按 (taskId, stage) 原子地取走（pending → running，只跑一次），进度卡的 `stageNote` 也存在行上、任务恢复时读回。
  重启那一刻正在执行（running）的钩子启动时标结束、**不重做**（可能已提交到平台，重做就是重复报备）。
  ⚠️ **订单结束后不能报备**：已完成的单提交平台回「[-1] 订单已结束，中止报备操作！」，`ReportFiling` 预检对 36/38/40 直接拒。
  **平台上目前没有任何客户配了「补贴」类报备场景**（2026-11-30 扫 176 家客户 × 事故/故障都没有），补贴类报备走不到；
  1069 只有「转预约」下两个预约时间场景。预约时间类已实跑：到达时报「报备预约」→ 平台「已提交（预约时间），自动回复：收到，请自行转预约」。
  平台没有「按订单列出全部报备记录」的接口（`record/pageList` 只列报备甲方的，值班记录 `caseDuty/getCaseDutyInfoList` 里也没有），
  落库只能看提交回执 / 系统自动回复。
  报备在停止点之后、没开成自动技师流程时都会提示改用 `submit_report`。这是平台真实报备，和本地「模拟报备」规则引擎（`reportEnabled`）无关。
  **已实跑验证**（2026-11-30，临时后端 + grok-4.7 + 真实平台）：「陈为什么接不了单」→ `tech_busy` 查出被 2611302700009（已签收出车）占着；
  派陈跑新单 2611302700012 在预检就被拒；改「胡伟跑完、到达时报备客户等不及」→ 到达后平台回「已提交（文本说明），自动回复：收到，请调度退回订单」，
  订单 36 已完成——这也是 `submit_report` 那条提交路第一次真正落到平台。
- **报错但其实成了**（`service/StepLanded`）：2026-11-30 实测 024 的 jisArrive 报 `[10001] 任务状态已变更，请刷新列表`，
  平台上任务却已是 32 已到达（多半是第一次请求平台处理了、回包丢了，重试撞上新状态），于是开始 / 完成都没点、订单卡在 25。
  现在 App 通道的 jis* 每次报错后先按坐席令牌回查救援任务：签收 ≥30、到达 ≥32、开始 >32（都不算 38/40）、完成看订单 36，
  已生效就按成功走下去。这条回查路线上还没真遇到第二次（重跑那单四步都一次成功）。
- **签收失败立刻停**：`simulate_order` 启动后若自动流程的签收没成（典型是平台回「技师已经有执行中的任务」——技师在平台上还挂着别的单，
  本系统查不到），马上停掉任务并把平台原话报给用户，不再空跑 GPS。`TaskService` 记下每个 jis* 最近一次的失败原因（`flowError`，只在内存），
  任务状态和进度卡都会显示。
- **`simulate_orders`**（`BatchSimulation`，2~10 单）= 多订单发起「轮转 + 分波次」的服务端版，但**按技师各自排队**而不是整波等：
  每位技师一条队列、一个后台线程（等 `activeTaskIds(null, jisId)` 空 → `OrderSimulation.run` → 轮询到任务 completed/stopped → 下一单），
  各位技师并行，谁先跑完谁先接。**不点名技师**时用 `sim.candidates()` 全部（hu / chen + 1057 绑了车的技师，其他人走 KEFU 客服代点），
  本系统手上有任务的先不排（全都有任务才排他们、排队等），已调度单的派单技师一定在内；确认卡写明哪几位由客服代点。预览对每单 `check(p, false)`（不要求技师此刻空闲，会排队等），**任一单不行整批不出卡**并列出原因；
  已调度的单（`!needDispatch`）绑派单技师，其余按队列长度轮流分。确认后**立刻返回 `batchId`**，后台跑；同一时间只允许一批。
  一单（含等技师）最长 60 分钟，超时放弃接着排。`GET /api/agent/batches/{id}`（`batch_status` 同源）回每单状态 + 任务进度 / 四个节点；
  `POST /api/agent/batches/{id}/stop` 只是不再启动后面的单，在跑的照常跑完（页面「停止批量」按钮，按钮本身即确认）。
  批次**落库**（`agent_batch` 表，一批一行存整批 JSON，`BatchStore` 启动时建表），每次单子状态变化都写一次；
  后端起来后（`ApplicationReadyEvent`，任务已由 TaskService 恢复）`resumeSaved` 读回最近 20 批，没结束的接着排：已启动的单接着等它的任务，
  没启动的照常启动；重启那一刻正在派单 / 调度 / 启动（STARTING）的单在本系统找得到活跃任务就认领，找不到就记失败、**不重做**（免得重复派单）。页面 `components/agent/BatchProgressCard.vue`
  每 5 s 拉一次。随机终点的路线在启动时才规划（预览要逐单查高德太慢），所以批量的确认卡没有里程，里程写在每单的状态里。
- **`submit_report`**（`ReportFiling`）= 「新增报备」页 platform-submit 的同一条路（`ProblemReportRecordService.submitWithRecord`，
  救援公司账号提交、不写 `report_record`）。`plan()` 只读：查单 → **订单必须已派给 `agent.simulate.rescue-org-id`（1057，报备账号所属）**，
  没派 / 派给别家直接拒（平台会回「订单已改派」）→ `ProblemReportRecordService.catalog(caseFromOrgId, rescueType)`
  （新加的只读方法，复用 5 分钟树缓存，带补贴子类型名）→ 选场景：精确名（可带分类）> 唯一包含匹配 > 多个就列候选；
  名字都对不上但**录入类型**对得上（「报一条预约时间」）就列那个类型的场景 → 按第一条客户分支的 `typeInCategory` 定值：
  -1 报备描述 → remark；0 → `bookTime`（只收 `yyyy-MM-dd HH:mm[:ss]`，过去的时间拒，没给随机 1~24h 后整 / 半点）；
  >0 补贴 → 金额 / 里程 / 子类型（编号或名称），没给随机；-2 无录入。所有值写在确认卡上，`run()` 原样提交，平台回「失败…」就抛。
  2026-11-30 真实模型预览验证：客户等不及 / 架小轮（无录入）/ 报一条预约时间 → 列出转预约下两个场景 → 选定出卡；未派单的单被拒。
- **操作记录**（`ActionLog` / `JdbcActionLog`，表 `agent_action_log`，启动时 `CREATE TABLE IF NOT EXISTS`，老库不用迁移）：
  `PendingActions` 在生成待确认时记 pending，确认后记 done（结果：带 `done` 步骤的存文字，其余存 JSON）/ failed（错误），
  取消记 cancelled，过期记 expired（purge 或过期后再点时写库；查询时 pending 超过 10 分钟也按 expired 显示，截止时间在 Java 里算）。
  **只记写操作**，查询类工具不记。写库失败只打 warn，绝不影响操作本身。批量模拟只记「启动批量」这一步，每单结果看批次进度。
  `GET /api/agent/actions?tool=&status=&keyword=&mine=&page=&size=`（页面「操作记录」抽屉 `components/agent/ActionHistoryDrawer.vue`），
  模型用 `action_history` 查（keyword 填订单号就是「这单做过什么」）。
- **时区**：容器是 UTC，平台和用户是北京时间。给模型的「当前时间」、报备预约时间（含 `ProblemReportRecordService` 的随机兜底）、
  操作记录 / 批次的展示时间都走 `util/PlatformTime`（Asia/Shanghai）。以前给模型的是 UTC，北京时间 0~8 点「今天」会差一天。
- **高德**（`AmapService`）：`utils/amap.ts` 的 `planDrivingRoute` / `resampleRoute` / `pickDestination` / `regeoPoint` 的后端版，
  算法一致。key 走 `AMAP_SERVICE_KEY`（与前端 `VITE_AMAP_SERVICE_KEY` 是同一个 Web 服务 key），不走 `HTTP_PROXY_*`，
  坐标格式化用 `Locale.ROOT`。`/api/agent/config` 回 `amapConfigured`，没配页面会提示。
- **订单运营类工具**（2026-12-01 上线，语义照平台前端 v3.0；`OrderAudit` / `OrderDuty` / `OrderRespond` / `OrderOperations`）：
  - `audit_order`（`OrderAudit`，**管理员账号** `admin@1000`，`external.rescue.admin-auth.*` ← `EXTERNAL_RESCUE_ADMIN_LOGIN_NAME/PASSWORD`，
    密码不填沿用默认密码，`ExternalAuthController.getAdminToken`）：查核算（`oms/commonCost/consoleCostInfo`，没有就拒）→ 查附件，
    没有有效照片时执行阶段用 `CaseFileService.uploadRequiredPhotos` 补传 → 收入 / 支出不是待审核（0）就 `oms/recalculate/resetCostStatus` 改回 0 →
    `oms/lockCase` 核算绑定（被别人绑了先 `unlockCase`）→ `oms/agentCost/agentCommit`（multipart）提交审核。
  - `list_duty_records` / `add_duty_record`（`OrderDuty`，客服账号）：值班记录类型 `oms/caseDuty/getRemarkType`，子类型字典（remarkType 1/12/13），
    补贴类（3）自动查补贴子类型 + 区域议价限价组 `allowanceDetail`，沟通类（8）带 `roleType=0`；提交 `oms/caseDuty/addCaseDutyInfo`（multipart），
    已有记录 `oms/flow/orderFlow`（flowTypeList=[3]）。
  - `list_abnormals` / `respond_order`（`OrderRespond`，客服账号）：`cdms/customerService/queryAbnormalTaskList`；特殊通用异常
    （55/60/61/66/67/68）走 `cdms/commonAbnormal/updateCommonAbnormalInfo`，普通异常先 `cdms/customerService/addResponse` 再补写一条值班记录。
  - `OrderOperations`：`update_rescue_category`（订单 0/10/20 走 `order/updateRescueCategory`，已调度且任务 22 走 `rms/updateRescueCategory`，
    未绑定案件时自动绑定重试）；`arrive_order`（调度端 `rms/jis/dispatcherArrive` 或客服 `rms/jisArrive`；人保系订单照平台前端先用**同一个账号**
    `CaseFileService.uploadLiveImage` 传现场照（拍照时间 = 到达时间），等 3 s 再到达，客服介入时另带 `handleTime` + `rescueRealAddress*`；
    不在人保系名单里但平台回「没有现场照片」的也补传重试一次。2026-12-03 实测 2612032700013（1129）：客服介入到达 30→32；
    这单 `allowDispatcherArrive=0`，调度端那条路线没实跑）；`update_book_time`（`order/updateBookRescueTime`，
    限故障单且 `isSupportChangeBookRescue=1`）；`add_rescue_case`（`rms/additionRescueProcess`，要 `showAddRescueButton=1`）；
    `update_address`（中文地址经高德解析坐标 / 区县编码）；`reorder_case`（按原单复制重新下单，`OrderCreation` 新增
    `bookRescueTime` / `additionalOrderFlag` 补单标识 / `sourceCaseId`）。
  - 所有工具的 caseId 都能直接填外部单号 / 报案号（如 HGDD2612010001），后端反查出唯一的平台单号再做。
- **流式进度**：`POST /api/agent/chat/stream`（`SseEmitter`，240 s）推 `status`（阶段）/ `tool_start` / `tool_done`，最后 `reply`（出错 `error`）；页面边等边显示
  「正在理解指令… / ● 查询订单… / ✓ 查询订单 820ms」。nginx 对这个 location 关了缓冲（`proxy_buffering off`），`/api/` 读超时也放到 240 s；
  `SecurityConfig` 放行 ASYNC / ERROR 分发（SSE 结束时 Tomcat 会再分发一次，STATELESS 下没有认证会 403）。
- **multipart 中文**：`RestTemplateConfig` 把 `FormHttpMessageConverter` 的字符集改成 UTF-8（默认 ISO-8859-1，值班记录 / 审核提交的中文会乱码）。
- **加工具**：在 `RescueAgentTools.all()` 里加一个 `AgentTool`；会动平台的设 `write=true` 并返回 `Proposal`，
  同时更新 `AgentService.SYSTEM_PROMPT` 的规则段。
- **已实跑验证**（2026-11-29，临时 Postgres + 假的兼容服务 + 真实 SOS 平台）：未登录 401、其它路由仍开放；
  `task_status` / `platform_status` / `query_order`（2611032700003 → 36）/ `list_orders` / `list_customers` 都返回真实数据。
  `simulate_order` 预检（未确认）：36 / 25 被拒；2611262700011（未派单搭电无目的地）→ 派单 1057 + 调度胡伟 + 自动匹配车 879 + 随机终点；
  2611242700006（已调度胡伟）→ 不再调度，指定 chen 被拒。`task_control` 确认链路（假单号任务，间隔 120 s，0 次上报）：
  确认后 paused、重复确认被拒、未登录确认 401。高德：5 km 目标 → 实际 4.96 km、107 点按 500 m 重采样成 11 点。
  **完整模拟已实跑**（2026-11-30，线上页面确认，订单 2611302700004 搭电，平台自动派到 1057 → 状态 10 起跑）：
  调度胡伟 + 自动匹配车 879 → jisSign / jisArrive / jisStart / jisComplete 全部一次成功，到场照 3/3、施救照 5/5，
  平台 36 已完成。⚠️ 随机终点只跑出 3 个上报点（目标 5 km，实际约 1 km——起点在钟山风景区，几个方向都规划不出像样的路，
  `pickDestination` 退而取最接近的那个），四步在 1.5 分钟内走完；平台照收，但轨迹不像真实救援。
  已修：`pickDestination` 一个方向缩放到头仍不在 ±15% 内就换方向，最多 `DEST_ROUNDS`=3 个方向（后端 `AmapService` 与前端 `utils/amap.ts` 同一算法，前端版同一起点实测 5 次 5.1~5.6 km）；
  同一起点重测 5 次全部 4.6~5.7 km / 10~12 个点，预览耗时 4~8 s。另外**路线挪到了预检**：确认卡写真实里程 / 上报点数 / 预计分钟，
  里程不到目标一半或少于 6 个点时加 ⚠；`run(params, plan.route())` 原样用确认卡那条（随机终点不重抽，所见即所得）。
  `create_orders`（2026-11-30，grok-4.7 + 真实高德 + 真实平台）：南京 2 单搭电 / 苏州 1 单拖车 10 km（实际 9.7 km）/
  杭州 20 单（模型拆成两批 10 单）预览正确；确认建了 **2611302700004**（南京搭电，1069），平台上未派单、地址坐标与预览一致，
  重复确认被拒；接着说「把它跑一遍模拟」能拿到单号出模拟确认卡（未确认，已取消）。
  真实大模型（2026-11-29，本机 `cli-proxy-api` :8317 + `grok-4.7`，每轮 2~8 s）：查连通 / 查单 / 按日期筛未派单都选对工具；
  模拟已完成单被预检拒并如实转述；「改成陈来跑，间隔 20 秒」能沿用上一轮的单号重新出确认卡；「建 3 单」直说不支持；
  停全部任务前先查 `task_status`。容器里访问宿主机服务用 `host.docker.internal`（compose 已加 `extra_hosts: host-gateway`）。

### RescueCase Status Codes

`caseStatus` values from the external platform. **Verified** against live data on 2026-08-25 —
36 orders pulled through `POST /api/external/order/query` plus one case walked to completion:

| caseStatus | caseStatusName |
|---|---|
| `0` | 未派单 |
| `10` | 已派单，等待救援 |
| `20` | 供应商已签收（2026-10-09 实测，`supplierDispatch` 在此状态下可调用） |
| `22` | 供应商已调度（2026-10-09 实测，`supplierDispatch` 成功后） |
| `25` | 救援中（2026-11-29 在订单列表里看到；2026-11-30 实测技师签收 + 到达后就是 25） |
| `36` | 已完成 |
| `38` | 空驶（2026-11-29 在订单列表里看到） |
| `40` | 已取消 |

**Unverified**: the supplier/technician intermediate steps (供应商签收 / 已调度技师 / 技师签收 / 到达 / 开始)
have their own codes, but none could be observed — no order sat in one of those states at the time, and the
`rescue_case` table is empty because the inbound callback is unused. An earlier version of this table listed
`20/30/40/50/60/70` for them; that guess is known wrong for at least `40` (已取消, not 技师已签收) and `70`
(完成 is `36`), so treat the remaining numbers as unknown and read the real value off an in-flight order
rather than trusting a remembered one.

What the code actually branches on: `TaskView.vue` and `MultiOrderView.vue` treat `< 10` as "needs
agent-assign" and `< 22` as "needs dispatch" (it used to be `<= 10`, which skipped dispatch for a case
sitting at 20 供应商已签收 — every jis* then failed with `[供应商已签收->…：错误的操作流程]`); nothing else keys off a specific numeric status, and every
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
   route is rotated away; a bearing that stays far off after 4 tries is abandoned for another one, up to 3 bearings).
   The displayed 里程 is the **driving** distance, not straight-line.
3. **车主信息** — `随机车主信息` on (default) gives each row its own random plate/name/phone; the plate prefix comes
   from `utils/mock.ts`'s city table (苏A/浙B/…, fallback 省简称+A) and stays editable. Off = fixed form values.

Preview-then-submit: rows land in a table (per-row 重新生成 / 删除), then 提交 sends them sequentially with
`发单间隔` between calls; each row shows 成功/失败 + caseId, failed rows can be re-submitted. Generation and
submission both honour the 停止 button. Conditions (not the city, which depends on lazy-loaded district data)
persist to `localStorage.multiOrderCond`.

**Simulating an order this page did not create**: the 待发列表 header has an order-number box — paste one or
several caseIds (comma/space separated) and each is pulled through `GET /api/external/order/{caseId}` and added
as an 已有订单 row carrying the platform's own 车牌/车主/救援地址/目的地. Such rows never take part in 发单
(`sendable()` only picks pending/failed ones); an order with no destination is still selectable (the simulation
randomises a terminus for it, see below) and says so in the 发单 column, while one with no rescue coordinates
cannot be simulated at all. Ids that fail to resolve stay in the box so they can be retried.

Import also reads back **who the case is already dispatched to** (`dispatchJisId` from
`queryRescueTaskListByCaseId`) and shows it on the row. That technician is then binding: the wave planner hands
such a row exactly that technician instead of the round-robin pick, and a batch that includes a row whose
technician has no token is refused up front (`X 已派给 胡伟，请把「令牌来源」切到这位技师`) rather than failing
later at jisSign with 技师编号不符. Rows already past 已派单 also skip agent-assign/dispatch entirely.

**Batch simulation**: successfully created rows (they need a caseId and rescue coordinates — `canSimulate`) can
be ticked in the table and run through the same flow `TaskView.vue` does one-at-a-time — 模拟选中 N 单 opens a params dialog
(令牌来源 / 救援机构ID / 调度项目 / 技师ID / 技师姓名 / 车辆ID / 公司名 / 预计到达 / 速度 / 上报间隔 / 启动间隔 / 随机终点里程 / 自动技师流程),
then per row sequentially: `ensureDestination` → `queryOrder` → `agent-assign` if `caseStatus < 10` → `dispatch` if `caseStatus < 22`
→ `queryTaskListByCaseId` for the workId → `planDrivingRoute` + `resampleRoute` at `speed/3.6 × interval`
→ `POST /api/task/start` (carrying `uploadPhotos` from the 救援中上传照片 switch, on by default). The photos
themselves are **not** uploaded by the page: the backend uploads them step by step after 到达/开始 (see 救援中分步上传).
The row shows a 过程中传照片 marker plus the task's `photoMessage`. `autoTechnicianFlow` is only sent when a workId was found (the backend requires it).
The 模拟 column shows 准备中/模拟中/启动失败 + taskId, and once a batch has started, the page polls
`/api/task/status/all` every 5 s (stopping as soon as nothing is running) to light up 签收/到达/开始/完成 per
row alongside the task state and progress. That matters because the technician steps fire asynchronously in the
backend and a failure only reaches the log — a row sitting at 已跑完 100% with four dark nodes is the tell. Dialog defaults are
seeded from `localStorage.task_form_config` (written by 单任务模拟) and saved to `localStorage.multiOrderSim`.

**Orders with no destination**: 救援项目 outside `CATEGORIES_NEED_DEST` (搭电, 换胎, 送油 …) auto-switch the
目的地 toggle off, so the created order genuinely has no `expdest*` — and GPS simulation needs a route.
`ensureDestination` therefore invents one at simulation time: it reuses `pickDestination` to pick a point
随机终点里程 (default 5 km) away from the rescue point, driving-route-corrected like any generated destination.
It runs **before** agent-assign/dispatch so a failure to find one leaves the case untouched rather than stranded
at 已调度, the terminus is only ever sent to `/api/task/start` (never back to the platform, where the case stays
destination-less), and the row marks it with a 随机终点 tag so the 里程 column is not mistaken for a real one.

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

### 一体化事故订单发起（ClaimOrderView `/order-claim`）

理赔侧的事故单直接下到订单服务：`POST {CLAIM_BASE_URL}/api/order/openApi/claim/allotOrder`，
后端 `ClaimOrderController`（`/api/external/claim/allot-order`）原样转发 JSON，不带 token。

- **接口只在内网**（默认 `http://10.9.131.107:9096`，要先 `route add 10.9.0.0 mask 255.255.0.0 192.168.9.200`），
  公网 `sos.jsecode.com` 上同路径是 404。地址走 `external.claim.base-url` ← `CLAIM_BASE_URL`，
  后端必须跑在连得到 10.9 网段的机器上；页面打开时调 `/ping` 做 TCP 探测，连不上会提示。
- 返回格式还没实测，所以后端只要网络通就 `ok` 返回 `{httpStatus, ok, message, caseId, response}`，
  `ok` 按 `retCode`（`ExternalRetCode`）/ `success` / `code` 推断，原始响应原样给页面看；拿到 `caseId` 会带入单任务模拟。
- 报文字段与样例一致：大多是字符串，`rescueType` 是数字；坐标叫 `rescueAddrLon/Lat`（不是 `rescueLon/Lat`）；
  `rescueCategoryExt` = `[{name,type}]`，页面上主项目自动排第一；`fileList` 照样例传 `[{}]`。
  `caseFromFlag=22` / `caseType=H` / `insuranceCode=02110000` 是样例默认值，含义未确认。
- 「一键随机」按所选城市随机救援地址（10 km 内 + 逆地理）、拖车类再随机 5~20 km 目的地，报案号/保单号/VIN/车主/查勘员都随机；
  「导入报文」可以直接粘一份 JSON 带入表单。历史存 `localStorage.claimOrderHistory`。

### 多任务预派单（MultiPreDispatchView `/order-predispatch`）

就是多订单发起页（`MultiOrderView` 以 `mode="predispatch"` 复用，套一层包装组件是因为 `MainLayout` 的 `<keep-alive>`
按组件缓存，同一组件挂两个路由会共用实例）：建单 / 导入订单号照旧，表格最后一列换成「预派单」，
「模拟选中」换成「预派单选中」→ `components/order/PreDispatchDialog.vue`。

平台建单后**自动把订单预派给若干家救援公司**（实测 1069 南京单一次预派 9 家，各有 10 分钟接单窗口），
名单从 `rms/searchRescuePreAssignInfo` 查；各家调度在截止前**接单**：`rms/modifyRescuePreAssignInfo`
（`caseId` / `jisId` / `vehId` / `maybeArriveMinutes`），可派的技师 + 车取 `oms/monitorCenter/supplier`
里 `vehStatus=1` 且绑了技师的车（与平台接单页一致），预计到达时长是字典 `MAYBE_ARRIVE_TIMELEN`（15/30/45/60，70=超过60分钟）。
后端 `PreDispatchController`（`/api/external/pre-dispatch/accounts|info/{caseId}|vehicles|arrive-options|submit`）。

- **接单只认被预派公司自己的调度账号**（入参里没有公司，公司由 token 决定）：坐席回「您无权操作此订单」；
  每家只能接一次，再报回「已有调度员接单，不可重复接单」（2026-10-22 实测）。截止时间过了平台仍收。
- 调度账号 = `supplier-auth` 那个报备账号 + `EXTERNAL_RESCUE_SUPPLIER_ACCOUNTS`（`.env`，`账号:密码;账号:密码`），
  **不用写机构编号**：登录返回的 `user.acctOrg.id` 就是所属公司。没账号的公司在对话框里只能看（默认隐藏）。
- 提交成功后再查一次名单，确认这家的 `jisId` 真的写上了才算成功。

### 模拟报备（ReportSceneView `/report-scene` + 批量任务模拟的「模拟报备」段）

按《报备.xlsx》做的供应商报备规则引擎，**跑在本系统自己的表上**：匹配、系统回复、报备客户、客服介入都是这里模拟
出来的，只有开了 **同步到平台** 才会真的往平台提交一条**问题报备记录**
（`oms/problemReport/record/add`，见下面「同步到平台」）。

⚠️ 老的值班记录接口 `oms/caseDuty/addCaseDutyInfoBySupply` **已经用不了**——2026-09-21 起它回
`[-1] recordId不可空`，平台侧的供应商报备改走 `problemReport/record/add` 了。`report_scene.platform_remark_type`
（原来的 `remarkType`）随之作废，字段还在库里但没人读，页面上那个「平台记录类型」输入框已删。

⚠️ 这里以前写着「平台上并没有『报备类型/场景』这套配置」——**那是错的**：平台有整套配置和真实报备记录接口
（见下节「平台报备配置」）。本地这套仍然独立存在，模拟报备只认本地的 `report_category`/`report_scene`，
改平台配置不会影响模拟结果，反之亦然。

- **表**：`report_category`（两级，`parent_id` 空 = 一级）、`report_scene`（挂二级下）、`report_record`（模拟结果），
  另给 `rescue_task` 加了 `report_*` / `rescue_type` / `rescue_category_name` 列——都在
  `backend/src/main/resources/db/rescue_report.sql`，老库手工执行一次（ALTER 都是 IF NOT EXISTS）。
  文件名必须排在 `rescue_case.sql` 之后（initdb 按字母序跑，ALTER 依赖 `rescue_task` 已建）。
- **默认数据**：`ReportSceneService.SEED` 是 xlsx 的整理版，库里一条分类都没有时开机自动灌入，
  页面「恢复默认」= 清空重灌。xlsx「机构控制」一列（人保/非人保…）没法直接变成客户 ID，
  灌入时都按「全部来源」并把说明放进场景 `note`，需要时在页面上用平台客户名录（`/api/oms/company/list/vip`，
  经 `GET /api/report/customers` 代理）细化成 适用客户 / 排除客户。「客服相关操作」写着向甲方报备的 = 报备客户。
- **场景字段**：`sourceMode` all/include/exclude + `sourceOrgIdsJson`（caseFromOrgId 数组）；
  `serviceTypesJson`（rescueType 数组，空 = 全部；0 事故 1 故障 2 代为驾驶——2 是需求单列的，平台建单只有 0/1）；
  `inputType` none/customer/book_time/subsidy/crane_quote/trap_bargain；`systemReply`；`notifyCustomer` + `customerTemplate`
  （token：`{workId} {caseId} {vehNo} {category} {remark} {scene} {scenePath} {bookTime} {amount} {jisName} {now}`）；`csIntervene`。
- **客户分支**：本地一行 `report_scene` = 平台「场景 + 一条客户分支」，**同一分类下同名的行就是同一场景的各条分支**
  （如「架小轮」= 适用客户 4 家平安〔报备客户=是〕+ 全部客户〔否〕）。报备客户 / 客服介入 / 系统回复都挂在分支上，
  所以 `simulate` 即使指定了 `sceneId`，也会经 `ReportSceneService.resolveBranch` 按订单 `caseFromOrgId` / `rescueType`
  重挑分支（适用客户 > 排除客户 > 全部客户，同级按 sortNo，与平台下发顺序一致），实际走的分支写进
  `report_record.branch_name`；没有一条适用时记「本地无适用分支」并沿用指定那行。曾经直接用指定那行，
  1069 的单报「架小轮」会套上适用客户（平安）的「报备客户=是」。「手动模拟报备」弹窗提交前先查单补来源 / 服务类型。
- **匹配**：`ReportSceneService.match(categoryId, orgId, rescueType, random)`——categoryId 可以是一级（展开到其下二级）或空；
  多个适用按 `sort_no` 取第一个，`random=true` 随机。**在任务启动时就定下场景**（`TaskService.resolveReportScene`），
  没命中不算启动失败，只把原因写进 `report_message`，状态里 `reportEnabled=false` + 该说明，行上显示「未报备」。
- **触发**：`reportTrigger` start/signed/arrived/started/completed，对应 `TaskService.fireReportIfDue` 在启动和四个 jis* 成功后各查一次；
  没开自动技师流程就没有后四个阶段，后端会把触发点改回 start。提交走 `ReportSimulationService`
  自己的 2 线程执行器（同步平台是网络调用），`report_done` 先置 true 占位避免重复触发，完成后回填 `report_record_id`。
- **模拟内容**：录入值按类型随机（预约时间 = 现在 +1~24h 整/半点；补贴 50~300；吊车 800~3000；困境议价 200~800），
  `remark` = 「<录入类型>：<值>；说明：<文字>」，客服介入时 `cs_abnormal` = 「客服沟通异常｜场景路径｜订单｜车牌｜供应商报备」
  且记录状态 `cs_pending`，在「模拟记录」页可点「客服处理」变 `cs_handled`。
- **同步到平台**（`ProblemReportRecordService`）：入参按
  《新增问题报备-各录入类型入参变更记录-20260927》（`~/.openclaw/workspace/rescue/web-refactoring/issues/`）的 v3——
  公共字段 `caseId` + `categoryId`/`secondCategoryId`/`thirdCategoryId` + `problemType` + `detailId`，再按录入类型补
  （2026-11-04 平台改成两级后：`categoryId`=分类，**`secondCategoryId` 填场景编号**，不带报 `second_category_id` 不能为空；
  ⚠️ 2026-11-09 平台删了 `third_category_id` 列，**再传 `thirdCategoryId` 会回 `[-1] 系统异常 BadSqlGrammarException`
  （INSERT 列数与值个数不一致）**，所以不再传）：
  `-1` 文本说明 → `remark`（≤200 字）；`0` → `bookTime`（`yyyy-MM-dd HH:mm:ss`）；
  `>0` 补贴类 → `subType` + `problemCost`(>0) + `mile`(>0) + `remark`，四个都必填。
  - 分类 / 场景编号和 `detailId` **是平台的编号，不是本地的**，从
    `problem/detail/listCategoryByCompanyIdForApp?companyId=<订单 caseFromOrgId>&rescueType=` 那棵树上取
    （按客户 + 服务类型算好的，现在是 分类 → 场景 → detailList 两级），所以**本地场景要先「导入到平台」**，
    按场景名匹配，本地一级 = 平台分类名也对得上的优先，只有场景名对得上时退而求其次；同名场景先取有客户分支的。
    本地二级不参与匹配（平台没有这层）。树按 `companyId:rescueType` 缓存 5 分钟；
    `subType` 取同一响应里的 `AllowanceSubType`。
    ⚠️ 名字要**逐级传**，别去拆 `scenePath` 字符串——场景名自己就带斜杠（「修改项目/增加项目（需报备机构）」
    「拒单/要求改派」），按 `/` 拆会把名字劈开，然后一路报「平台上没有这个场景」。
  - **`problemType` 以平台分支的 `typeInCategory` 为准**，不是本地的 `inputType`——平台字典只有 -1/0/1，
    本地的吊车报价/困境议价在平台上就是文本说明。本地模拟出来的预约时间/金额照样喂给它，类型对不上就现生成一个。
  - **提交身份：救援公司（供应商）后台账号**。2026-10-14 平台加了校验：`record/add` 只认**订单当前所属救援公司**的账号，
    坐席（运营代理商 admin@1000）提交一律回 `[-1] 订单已改派,无法问题报备`（文案误导，订单并没改派）；
    订单还没派给任何救援公司时，哪个账号都回这句。技师 App 账号回「新增报备记录成功」但**不落库**，不能用。
    所以 `ProblemReportRecordService.postAsSupplier` 用 `ExternalAuthController.getSupplierToken()`
    （配置 `external.rescue.supplier-auth.*` ← `.env` 的 `EXTERNAL_RESCUE_SUPPLIER_LOGIN_NAME/PASSWORD`，经 docker-compose 注入，
    **账号不进仓库**；当前是 1057 的「陈新」账号），401 时重登一次；没配就退回坐席 token（平台会拒）。
    查平台树、提交前后查 `record/pageList` 仍用坐席 token（两个账号看到的记录一致）。
    **订单必须派给这个账号所属的救援公司**（各页面默认 1057），派给别家照样报「订单已改派」。
    ⚠️ 2026-10-14 实测：换成供应商账号后**文本说明**正常落库，但**预约时间 / 补贴**在几张新单上都回成功却不落库
    （包括 10-12 用坐席账号能落库的场景，如 1069「客户同意（非人保）」「订单重复」），平台侧原因未明。
    失败只写进 `report_record.platform_result`，不影响本地模拟。
  - **已实跑验证**（2026-09-28，订单 2609242700008 等）：三种入参形态都回 `新增报备记录成功`，
    `problemReport/record/pageList` 能查到落库的记录，平台还把报备客户模板渲染进了 `sendMsg`；
    走 `/api/task/start`（自动匹配场景 + 触发点 start）也能一路提交成功；名字带斜杠的场景同样命中。
  - 平台自己还有业务规则会拒，例如同一单重复报补贴会回
    `[-1] 该订单已有同类型补贴罚款记录在等待审批!`——这类失败原样写进 `platform_result`，换一单就能过。
  - ⚠️ **`retCode=1` 不等于真的建了**：同一单已有待审批补贴时（哪怕是别的账号提的），补贴类的 `record/add`
    照样回「新增报备记录成功」，但记录**不会**出现在 `problemReport/record/pageList` 里，换 `subType` 也一样；
    2026-10-10 按《报备来源用例.xlsx》批量跑时发现**文本说明 / 预约时间也会这样**：固定某些场景（如「拍照问题报备」下几个、
    134 的「因特殊原因拍不了某种照片」）在新单上回成功却不落库，同一单换别的场景照常落库，原因在平台侧；
    「报备线下 / 线下要求介入完成」则直接回 `[-1] 系统异常：NullPointerException`。所以提交前后各查一次 `record/pageList` 比对 `recordId`，没多出来就写
    「平台回成功但没查到新记录…」，别把假成功报成成功（校验本身失败时跳过，不影响正常提交）。
    ⚠️ **上面这套「前后比对」已经废掉**：`record/pageList` 其实是平台「报备甲方消息」页的接口，**只列需要报备客户的
    分支生成的记录**（2026-11-09 实测：订单 2611092700002 报 14 条，平台上 14 条都在，列表只有报备甲方的那 3 条）。
    所以不报备甲方的场景永远「查不到新记录」，以前那些「回成功但不落库」的结论多半是这个误判。现在列表只用来补一句
    「报备甲方记录已生成」，查不到照样算已提交；分页参数按平台前端用 `startRow`/`maxSize`。
    新多出来的那条就是这次的**反馈客户记录**：`submitWithRecord` 把它带回来，模拟报备写进
    `report_record.customer_record_id / customer_send_status / customer_send_msg`（`sendStatusDesc` / `sendMsg`，
    老库执行 `rescue_report.sql` 末尾三条 ALTER）。「模拟记录」页的「报备客户」列把**本地规则**（`notifyCustomer`）和**平台实际**（有没有这条记录）并排显示，平台提交成功而两边不一致时标「不一致」；`GET /api/report/records?customer=yes|no` 按任一边触发过滤。`/api/report/platform-submit`
    （新增报备页）仍不写 `report_record`，在那里跑的报备不会出现在模拟记录里。
  - 任务状态里多了 `reportPlatformResult`（来自 `report_record.platform_result`），批量页行上据此显示
    平台已提交 / 平台失败 + 原因 / 仅本地模拟——**「同步到平台」开关默认关**，只开模拟报备的话平台上什么都不会有。
- **报备类型 / 场景的候选来自平台**：批量对话框里那两个下拉不再列本地全部配置，而是拉
  `problem/detail/listCategoryByCompanyIdForApp?companyId=<页面的来源机构ID>&rescueType=<页面的救援类型>`
  ——平台按客户 + 服务类型算好哪些配置对这批单生效（实测客户 1069 给 46 个场景，134 只给 2 个，1016/500 各 1 个），
  再**按名字映射回本地场景**（平台分类 ↔ 本地一级，「报备类型」下拉只剩一层），下拉里提交给后端的仍是本地编号。平台上有、本地没有同名的只列出来**置灰**
  （本地那条才是模拟报备真正跑的规则）；标签上带平台的 `typeInCategoryDesc`。
  来源机构ID 没填就拉不了，下面会提示；换客户 / 服务类型后可以点「刷新」重拉。
- **录入项跟着选中场景的平台录入类型走**（`reportInputKind`，取该场景第一条分支的 `typeInCategory`），与平台「问题报备」弹窗一致：
  文本说明 → 报备内容；预约时间 → 预约时间（`reportInputValue`）；补贴类 → 预估里程（`reportMile`）/ 补贴子类型（`reportSubType`，
  候选取同一响应的 `AllowanceSubType`）/ 补贴金额（`reportInputValue`）/ 描述。都可留空，留空就随机。
  自动匹配（不指定场景）时每单场景不同，只给一个说明文字框。`reportSubType`/`reportMile` 落在 `rescue_task.report_sub_type/report_mile`，
  老库要执行 `rescue_report.sql` 里对应的两条 ALTER。
- **前端**：批量对话框把 `reportEnabled/reportSceneId|reportCategoryId/reportRandom/reportTrigger/reportRemark/reportSyncPlatform`
  连同订单的 `rescueType`/`rescueCategoryName` 一起塞进 `POST /api/task/start`（`TaskController` 手工映射，加字段两边都要改）；
  `/api/task/status/all` 多了 `reportEnabled/reportMessage/reportDone/reportReply/reportCustomerNotified/reportCsIntervene`，
  行上据此显示 待报备/已报备/未报备 + 回复 + 已报备客户/客服介入。`ReportSceneView` 的「手动模拟报备」走 `POST /api/report/simulate`，
  不依赖任务，方便单独试某个场景。

### 报备用例批量（ReportCaseBatchView `/report-batch`）

上传《报备来源用例.xlsx》这种表，按「按来源汇总」**一个来源建一单** → `agent-assign` 派给救援机构（默认 1057）→
按「按来源明细」该来源的每条 一级/二级/场景 调 `POST /api/report/simulate`（`syncPlatform` 默认开）。全程在浏览器里跑，
没有后端改动；解析 / 回写用 **exceljs**（保留原表其它工作表和格式），逻辑都在 `utils/reportCaseRunner.ts`。

- 列**按表头名**找；回写列「订单号 / 建单派单结果」（汇总）、「订单号 / 本地报备 / 平台提交结果」（明细）存在就复用，
  **已有订单号的来源不再重跑**——下载的结果表可以再上传接着跑。结果只在页面内存里，关页前要点「下载结果」。
- **建单兜底**（`createOrderWithFallback`）：平台按来源配了开通城市和救援项目，同一个南京地址有约 1/3 的来源建不了单。
  所以逐个「城市 × 项目」试：「此城市尚未开通救援」换城市（来源名里带的城市/省份优先），「未开通的救援项目」把该项目从候选里去掉
  （故障搭电 → 故障换胎 → 故障拖车 → 事故拖车），其它错误（免费次数上限、缺起保日期、没有救援权益）直接记原因跳过。
  2026-10-10 用 133 个来源实跑：80 个能建单，剩下 53 个 36 城 × 4 项目全不通，属平台配置。
- 模拟报备按名字找**本地**场景（`/api/report/config`），带上建单实际用的 `rescueType`，平台那边由后端再按名字匹配。
- 批量请求都带 axios 的 `silent: true`（`api/http.ts` 新增的选项），失败只逐行记原因、不弹 ElMessage。

### 新增报备（ReportAddView `/report-add`）

输入一个订单来源（客户名录下拉，也可手输编号）→ 复用 `createOrderWithFallback` 建一单 → `agent-assign` 派给救援机构（默认 1057）
→ 从平台 `listCategoryByCompanyIdForApp?companyId=<来源>&rescueType=<订单实际服务类型>` 的场景里凑满 N 条——每轮洗牌依次取，场景不够就轮流重复（大多数来源平台只给 1~2 个场景，以前按「不重复」取，条数填多少都只报 1 条）；
**手选了场景时每个选中的场景至少报一次**，条数 = max(N, 选中数)（曾经只取 N 条，1069 全选 40 个、N=2 只报了 2 条），
逐条调 **`POST /api/report/platform-submit`** 直接提交到平台。这个接口不经本地场景、不写 `report_record`，
把一级/二级/场景名原样交给 `ProblemReportRecordService.submit`，所以本地没有同名场景也能报；返回值就是平台结果说明。
场景预览按故障（1）拉，建成事故单时按 0 重拉。结果只在页面内存里（每次运行一张卡片）。

### 平台报备配置（ReportSceneView `/report-scene` 的「平台配置」页）

平台**自己就有**一整套报备配置，2026-11-04 起是 **分类 → 场景 → 客户分支（明细）** 两级
（原来是 大类 → 二级分类 → 场景，平台去掉了一级，老数据的二级分类直接成了场景，供应商提交树也一样）。
分类和场景是同一种节点（`categoryLevel` 0/1，靠 `parentCategoryId` 串），
规则字段（适用客户 / 适用类型 / 录入类型 / 系统回复 / 报备客户 / 客服介入）**全部挂在客户分支上**——
本地 `report_scene` 的一条 ≈ 平台的「场景 + 一条客户分支」；**本地一级 → 平台分类，本地场景 → 平台场景，本地二级在平台上没有对应层**
（导入 / 一键生成时只用来分组，同一一级下重名的场景只建一个）。

后端 `ProblemReportCfgController`（`/api/external/report-cfg/**`）原样转发，写法同 `VehicleManageController`
（缓存坐席 token、401 刷新重试一次、`retCode=4098` 当空结果放行）：

| 前端 | 外部平台 | 说明 |
|---|---|---|
| `GET /category/tree` | `problem/category/getFirstLevelList` | 分类平铺列表，**场景不在里面** |
| `GET /scene/tree?categoryId=` | `problem/detail/listSceneTreeByCategoryId` | 某分类下的场景 + 各场景 `customerBranchList` |
| `POST /category/add` | `problem/category/add` | 不传 `parentCategoryId` 建分类，传分类编号建场景 |
| `POST /category/update` | `PUT problem/category/update` | 改名 |
| `DELETE /category/{id}` | `problem/category/delete/{id}` | |
| `POST /detail/save` | `problem/detail/addOrUpdateList` | **数组**；带 `detailId` 更新、不带新增 |
| `POST /detail/{id}/enable\|disable` | `PATCH problem/detail/enable\|disable/{id}` | 客户分支启停 |
| `DELETE /detail/{id}` | `problem/detail/delete/{id}` | |
| `POST /dict` | `getDictItemList` | 录入类型字典 `PROBLEM_REPORT_INPUT_TYPE` |
| `GET /app/categories?companyId=&rescueType=` | `problem/detail/listCategoryByCompanyIdForApp` | 供应商报备提交页看到的树（分类 → 场景 → detailList），用来核对配置对某客户/服务类型是否生效 |

**语义以平台自己的前端为准**（`~/.openclaw/workspace/rescue/web-refactoring/v3.0` 的
`src/api/oms/problemReport.ts` + `src/views/system/problemReportCfgManage/`）。要点：

- **PATCH 走单独的 RestTemplate**：主 `restTemplate` 用 JDK 的 `HttpURLConnection`，它不认 PATCH
  （`Invalid HTTP method: PATCH`），所以 `RestTemplateConfig` 多了一个 `patchRestTemplate`（`JdkClientHttpRequestFactory`，
  超时/代理一致），主 bean 标了 `@Primary`；项目里没有 `lombok.config`，`@RequiredArgsConstructor` 不会把
  `@Qualifier` 抄到构造参数上，所以那个 controller 手写构造器。
- **新增分类不回传新编号**，场景/分类编号只能从树上重拉，所以每次写完都重新拉树。
- 客户分支按「场景 + `branchName`」建节点，**同场景内重名会互相覆盖**，页面提交前挡了重名。
- 回读时 `applyCompanyIdList` 是**字符串数组**（`["1069"]`），提交要数字；适用类型只有 `0` 事故 / `1` 故障
  （没有代为驾驶），不勾 = 提交 `[0,1]`。
- 录入类型是字典，实测只有 `-1` 文本说明 / `0` 预约时间 / `1` 补贴（v3.0 注释里还提过 `2` 吊车报价 / `4` 困境议价，
  平台随时会加），所以前端不写死，从 `/dict` 取。
- 报备客户模板的占位符是**平台后台**替换的（`{workId} {SDAAServerNo} {vehNo} {category} {remark} {destAddress} {bookTime}`），
  与本地模拟报备的那套 token 不是一回事。
- 真实报备记录接口是 `POST oms/problemReport/record/add`（还有
  `problemReport/record/failTemplateMsg/{caseId}` 与 `PATCH problemReport/record/handSendMsg/{recordId}`），
  其中 `record/add` 已由 `ProblemReportRecordService` 接入（见「模拟报备 → 同步到平台」），后两个仍未接。

**已实跑验证**（2026-09-21，经后端代理走完 建大类→建二级→建场景→建分支→停用/启用→更新→改名→删分支→删场景→删二级→删大类
并清理干净）：更新带 `detailId` 是原地改（分支数不变），停用后 `recStatus=0`，三级删除都生效；
另跑了一次「两个场景 + 一次 `detail/save` 提交两条分支」，确认跨场景批量保存各归各位。

**一键生成**（`components/report/ReportGenDialog.vue` + `PlatformCfgPanel.onGenerate`）：选「生成到」哪一层
（分类 / 场景 / 客户分支）+ 数量，**缺的上级自动补建**——选中分类就直接在它下面生成，没选中先建一个分类；
生成客户分支时分类下没有场景也先补一个（弹窗里的「生成位置」把这几步先摆出来）。
平台新增不回传编号，所以每补一层都要重拉一次按名字把编号捞回来（`addCategoryAndFind`）。
- **名称来源** 两种：`local`（默认）从本地《报备.xlsx》配置里挑**还没推上平台**的名字，连带把该场景的
  适用客户 / 服务类型 / 录入类型 / 系统回复 / 报备客户模板 / 客服介入 照搬成客户分支——等于「把本地配置推上平台」；
  `mock` 则是 `前缀+层级+序号`。本地 → 平台的字段映射只在 **`utils/reportMapper.ts`** 一处
  （一键生成与下面的「导入到平台」共用）：本地的 **exclude（排除客户）平台没有对应语义**，按全部客户建并把原文写进
  `branchRemark`；本地 `inputType` 按 `none/customer→-1, book_time→0, subsidy→1, crane_quote→2, trap_bargain→4`
  映射，映射结果不在平台字典里就回落 -1。
- 同一层重名会被平台当成同一个节点，所以名字都过 `uniquify()`（重了挂 `-2`/`-3`）。
- 生成场景时「配客户分支」默认开——**场景下没有分支，规则不生效**（字段全在分支上）。
  N 个场景的分支**一次 `detail/save` 提交**（每项自带 `categoryId`），实测能各自落到自己的场景下。

**导入到平台**（「本地场景（模拟用）」tab 的 `导入到平台` → `components/report/LocalImportDialog.vue`）：
勾选本地场景（树仍按本地一级 / 二级 / 场景展示，父子联动），一级建成平台分类、场景直接挂在分类下，按名字补齐。
和一键生成的区别是**按本地已有配置精确推送**，不生成新名字。

- **同名一律复用**：`ensureCategory` 先按名字在平台树里找，找不到才建。这一步不能省——
  实测平台**不做重名校验**，同一个 `categoryName` 连调两次 add 会真的出现两个节点（编号不同）。
- 场景建完要重拉一次 `scene/tree` 才拿得到编号（add 不回传），一个二级下的客户分支**一次 `detail/save` 提交**。
- 客户分支名取本地适用方式（全部客户 / 适用客户 / 排除客户）；平台已有分支时按开关决定
  **覆盖规则**（带 `detailId` 更新，默认）还是跳过；「客户分支」开关关掉就只建场景骨架。
  找已有分支时先认同名，**再认 `IMPORT_BRANCH_NAMES` 里的任一个**——适用方式一变（随机规则会把全部客户改成
  适用客户），按名字找就会在同一场景下再建一条；带 `detailId` 保存时平台会**原地改名**（实测 detailId 不变、
  分支数不变）。手工建的其它名字的分支不碰。
- 每一项的结果（新建 / 已存在 / 已覆盖 / 跳过 / 失败 + 原因）落在弹窗下方的表格里，单项失败不打断整批。
- **已实跑验证**（2026-09-21，「派单类 / 反馈所需时效较长」下 3 个场景连跑两次后清理）：
  第二次全部「已存在」+ 分支「覆盖」，分类与二级编号不变，没有建出重复节点，系统回复等规则照搬正确。

**随机规则**（「本地场景（模拟用）」tab 的 `随机规则` → `components/report/LocalRandomizeDialog.vue`，
规划逻辑是纯函数 `utils/reportRandom.ts` 的 `planRandomRules`）：给本地场景批量随机规则，先预览分布、可「重新随机」，
确认后逐个 `POST /api/report/scenes`。范围 = 全部场景或左侧当前类型；字段可选 适用客户 / 录入类型 / 是否报备客户 / 客服介入
（默认前三个）。

- **适用客户**：适用方式改为 include，每个场景从系统客户名录（`/api/report/customers`，133 家）抽 `4~5` 家，
  按「一副牌」发（抽完一轮再洗），全部场景一起随机时名录里每家都会被用到。
- **必含客户**：每个场景都带上、计入 4~5 家的总数。默认取多订单页上次用的来源机构（`localStorage.multiOrderCond.caseFromOrgId`）。
  这不是装饰——**模拟报备按订单 `caseFromOrgId` 匹配场景**，下单用的机构（平时是 1069）不在列表里的场景，批量模拟时就匹配不上、
  行上显示「未报备」；从 133 家里随机抽 4~5 家，碰巧抽中 1069 的概率只有约 3%。
- **录入类型**、**报备客户 是/否**、客服介入都用 `covering()`：每个取值至少出现一次（场景数够的话），其余随机再整体打乱。
  录入类型为 `customer`（报备客户）的场景**强制报备客户=是**，「是 / 否」的覆盖放在其余场景上保证。
- 报备客户=是且模板为空时，后端 `saveScene` 会填 `DEFAULT_CUSTOMER_TEMPLATE`（`{workId}{vehNo}{category}{remark}`），
  这几个占位符平台也认，导入到平台后照样能用。
- 已验证：用真实的 46 个场景 + 133 家客户把 `planRandomRules` 各跑 500 轮（全部场景 / 带必含 1069 / 只有 3 个场景）——
  6 种录入类型、报备客户 是/否 每轮都覆盖，每场景 4~5 家不重复，必含客户每轮都在，全部场景时每轮用满 133 家。

前端：`api/reportCfg.ts`（接口 + 平台字段类型 + 模板片段）、`utils/reportMapper.ts`（本地场景 ↔ 平台客户分支的唯一映射处）、
`components/report/PlatformCfgPanel.vue`（左分类树 / 右场景+客户分支表 + 增删改弹窗 + 一键生成）、
`components/report/ReportGenDialog.vue`（一键生成）、`components/report/LocalImportDialog.vue`（导入到平台）、
`components/report/LocalRandomizeDialog.vue` + `utils/reportRandom.ts`（随机规则）。
「平台配置」是 `ReportSceneView` 的第一个 tab（默认页），本地那套挪到「本地场景（模拟用）」tab，
页头的 刷新 / 随机规则 / 导入到平台 / 恢复默认 只在本地 tab 显示。客户名录复用 `GET /api/report/customers`，
本地数据来自 `GET /api/report/config`。

### 供应商车辆管理（SupplierVehicleView `/vehicle-supplier` + PlatformVehicleView `/vehicle-platform`）

按《供应商车辆管理0821.docx》做的两个页面，**数据来自 SOS 平台**（`/api/oms/vehicle/manage/*`），
经后端 `VehicleManageController`（`/api/external/vehicle/**`）代理——前端不能直连（跨域 + 坐席 token 缓存在后端），
转发逻辑与 `ExternalOrderController` 一致：缓存 token、401 刷新重试一次。

**路径前缀是 `/api/oms/`**，不是 `/api/`（接口清单里写成 `/api//vehicle/...` 的那个位置实际是 `oms`，照写会 404）。

| 前端 | 外部平台 | 说明 |
|---|---|---|
| `POST /list` `/list-by-manage` | `vehicle/manage/list` `listByManage` | 供应商视图 / 平台视图 |
| `GET /detail/{vehId}` | `vehicle/manage/detail/{vehId}` | 详情才有 `policyList` + `fileInfos` |
| `POST /add` `/modify` | 同名（**multipart**，发 JSON 会 404） | 见下方「写接口」 |
| `POST /approve` | `vehicle/manage/approve` | `approveStatus` 3=通过 1=不通过（必带 `rejectReason`） |
| `GET /delete|disable|enable/{vehId}` | 同名 | |
| `POST /expire/count` `/expire/annual-inspect` `/expire/insurance` | `expireReminder/*` | count 认 `companyId`（全平台 7421 → 某供应商 5） |
| `GET /wait-approve-count` | `vehicle/manage/waitApproveCount` | |
| `POST /company-list` `/dict` | `company/rescueCompanyList` `getDictItemList` | |

**语义以平台自己的前端为准**（`~/.openclaw/workspace/rescue/web-refactoring/v3.0` 的 `src/views/order/vehManage/`
与 `src/api/oms/vehManage.ts`，那是这套接口的真实客户端）：
- `approveStatus`：**0=未更新 1=待审批 2=被退回 3=审批通过**（v3.0 `CommonModule.getStatusParams`），
  审批动作 **2=不通过 3=通过**。
  ⚠️ 线上数据看着像反的：`approveStatus=1` 的 vehId 14783 带着 `rejectReason`「不通过的理由」和 `approveTime`，
  而 `approveStatus=2` 的 vehId 4485 两者皆空。按 v3.0 走能自洽（退回动作写 2、被退回列表查 2），
  14783 更像是「退回后重新提交、退回原因没清」的旧数据。**若平台页面显示与本系统的子页对不上，先怀疑这里。**
- `expireType`：`1`=年检 `2`=保险 **`3`=全部**（平台原生支持全部过期，不需要自己合并两次查询）；
  列表出参另有 `expireTypeDesc`。**过期是平台算好的**，前端不再本地推导日期（原来的 `expiryOf` 已删）。
- `policyType`：1=交强险 2=商业险 3=货物险；`fileInfos.fileType`：1=车辆照片 2=行驶证正本 3=行驶证副本。
- `retCode=4098` 是**「未查询到满足条件的数据」= 空结果不是错误**，`VehicleManageController` 把它按成功放行并置 `empty=true`，
  否则五个子页只要没数据就弹红色报错。
- 列表筛选全部走服务端：`vehNo`（模糊）、`companyId`、`rescueCategory`、`approveStatus`、`expireType`。
- **字典为准**：车型走 `RESCUE_VEH_TYPE`（只有 6 种：小型救援车/平板拖车/中型救援车/重大型救援车辆/电动车/代步车，
  与文档的 8 类车型对不上，以平台为准），服务项目走 `RESCUE_CATEGORY`（49 项）；车牌颜色平台是自由文本。
- **身份**：配置里的坐席是运营代理商（江苏亿科达迪迪），不带 `companyId` 时列表返回全平台 7432 辆，
  所以供应商页顶部有「当前供应商」选择器（存 `localStorage.vehicle_company_id`），平台页则按省市区 + 供应商筛选。

**写接口**：`add`/`modify` 只接受 multipart（发 JSON 会 404）。前端仍发 JSON，由 `VehicleManageController.multipart()`
转成表单——`fields` 平铺为表单项、`photos` 交给 `VehiclePhotoService` 生成占位 PNG（`BufferedImage`，不依赖静态资源）。
拼法照抄 v3.0 `VehicleFormModal.vue` 的 submit（`utils/vehicleMapper.ts` 的 `toWritePayload` 是唯一改动点）：

- 基础字段平铺：`vehNo` `vehVinNo` `vehType` `vehPlateColor` `vehOwnerType` `ownerName` `companyId`
  `vehTon` `annualInspectExpireDate` `hasSpecialQualification` `rescueCategory`（逗号串）
- **车辆编号就是 `vehId`**，新增时由平台生成、不提交；编辑才带
- 保单走 **`policyListJson`**（`JSON.stringify([{policyType,policyNo,insuranceBeginDate,insuranceExpireDate}])`），
  不是 `policyList[i].xxx` 索引形式
- 证照 part 名固定：`vehFile`(车辆照片) `mainFile`(行驶证正本) `copyFile`(行驶证副本)
  `jqFile`/`syFile`/`hwFile`(交强险/商业险/货物险保单，仅投保时传)
- **代理商视图要附带 `provinceCode`/`cityCode`/`countyCode`**（取自 `rescueCompanyList`）——本系统的坐席就是代理商
- 平台**没有单独的「提交审批」接口**，`add`/`modify` 本身即提交，前端不发 `approveStatus`

**已实跑验证**（2026-08-31，一键造数往 companyId=1057 造了 8 辆，vehId 14792/14793/14807-14812）：
读回 vehId 14807 的详情确认三处拼法都对——3 条保单全部落库（保单号仍是造数生成的
`J2027…/P2026…/H2025…`）说明 `policyListJson` 正确，保单与证照的 `policyUrl`/`fileUrl` 都有值说明
`jqFile`/`syFile`/`hwFile`、`vehFile`/`mainFile`/`copyFile` 六个 part 名正确。
**新增后车辆落在 `approveStatus=0`（未更新）**，不是直接进待审批。

新增/编辑弹窗按平台表单编排成四段——**车辆基本信息 / 保单信息 / 年检信息 / 其他**，右侧六个附件槽位；
保单切「无」时，该险种的字段与对应的保单附件槽位一起隐藏（与 v3.0 同步）。
未上传的槽位显示「提交时生成」，因为证照是后端生成的占位图，不做真实选文件。
表单最上面是「供应商信息」段，里面是可手工录入的 **`companyId`**（默认带入页面上选中的供应商，
按 id 回显名称核对；提交时的 `provinceCode/cityCode/countyCode` 也按它反查），所以能把车建到别的供应商名下。
新增时「车辆基本信息」标题栏有 **一键生成数据**（`makeDraft` 填满整张表单，车牌前缀跟随当前供应商所在地市），
生成后每个字段仍可手改再提交——与批量的「一键造数」不同，它只填表不提交；编辑已有车辆时不显示该按钮。

**一键造数**按「车辆信息新增」表单的字段生成后逐条 `POST /add`：车型/服务项目取平台字典，
年检与保单日期按临期/过期比例分布，六张证照由后端生成占位图。
**目标供应商在弹窗里手工录入 `companyId`**（可点「用当前供应商」带入页面上选中的那个，并按 id 回显名称核对），
所以能把数据造到与当前浏览视图不同的供应商名下。

前端文件：`api/vehicle.ts`（接口 + 平台字段类型）、`utils/vehicleMapper.ts`（平台字段 ↔ 页面模型的唯一映射处）、
`stores/vehicle.ts`（字典 / 供应商名录 / 提醒计数；车辆列表服务端分页，不进 store）、
`components/vehicle/VehicleTable.vue`（两侧共用，服务端分页）。注意 `console.css` 把 `--el-table-tr-bg-color`
设成了透明，固定列会透出下层文字，组件里用 `--vt-cell-bg` 补了不透明底色。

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
