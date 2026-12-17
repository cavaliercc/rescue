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
mvn test                              # Run all tests (~240; most cover com.rescue.agent and TaskService; AgentEvalTest is skipped unless AGENT_EVAL=1)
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

**CI**: `.github/workflows/ci.yml` runs on every PR and on pushes to `main` — backend `mvn -B test` (JDK 17, unit tests only,
no database) and frontend `npm ci && npm run build` (Node 22). Pushing changes under `.github/workflows/` needs a GitHub
token with the `workflow` scope (`gh auth refresh -h github.com -s workflow`).

**Merging**: merge a PR only after both checks (`Backend tests`, `Frontend build`) pass on its latest commit — wait with
`gh pr checks <PR#> --watch`. If one fails or has not run, fix it first; do not merge. GitHub does not enforce this: branch
protection on a private repo needs GitHub Pro. Changes to `main` go through a PR, not a direct push.

### Environment
- Backend reads `DB_USERNAME`, `DB_PASSWORD`, `JWT_SECRET`, `EXTERNAL_RESCUE_BASE_URL` from env (defaults: `postgres`/`postgres`, dev secret, `https://sos.jsecode.com`); login JWTs last `JWT_EXPIRATION_MS` (default 30 days — it was 24 h and the 自然语言控制 page kept bouncing people back to `/welcome` with a 401)
- Optional HTTP proxy for external calls: `HTTP_PROXY_HOST` / `HTTP_PROXY_PORT` (configured in `RestTemplateConfig`; connect timeout 10 s, read timeout 30 s)
- Frontend reads `VITE_API_BASE_URL` from `frontend/.env`; it is left **empty** on purpose, so `/api` stays same-origin (nginx reverse proxy in Docker, Vite `server.proxy` → `localhost:8080` in dev). `VITE_AMAP_KEY` / `VITE_AMAP_SECURITY_CODE` (JS API) and `VITE_AMAP_SERVICE_KEY` (REST, a different key type) live there too
- AI助手 needs `LLM_BASE_URL` / `LLM_API_KEY` / `LLM_MODEL` (plus `AGENT_*` defaults) — passed through `docker-compose.yml` from the repo-root `.env`
- Platform accounts (`EXTERNAL_RESCUE_LOGIN_NAME` / `_PASSWORD` for the operator, plus `_SUPPLIER_*`, `_CS_*` 客服, `_ADMIN_*`, `_COST_ACCOUNTS`, `_APP_TECHS` = other rescue companies' App technicians), `XPENG_USERID` / `_SEQNO` / `_FLOWINTIME` / `_TOKEN` (小鹏报案接口 head, see agent.md「小鹏多项目拆单」), `CLAIM_BASE_URL` (intranet claim API) and `AMAP_SERVICE_KEY` (backend route planning, same key as `VITE_AMAP_SERVICE_KEY`) are also env-driven — the full list is the `backend.environment` block of `docker-compose.yml` / `application.yml`
- Uploaded / auto-generated photos live in `./photo` (mounted to `/app/photo` in Docker)
- PostgreSQL database: `rescue` on port 5432; `db/users.sql` seeds user `admin` (README's `admin123` / table DDL are from the original template and are otherwise out of date)

## Architecture

### Backend Layer Structure
```
entity/      → MyBatis-Plus entities (RescueCase, RescueTask, User, Report{Category,Scene,Record}) with @TableName/@TableId (Lombok @Data)
mapper/      → BaseMapper extensions; no XML needed for basic CRUD
service/     → Business logic; TaskService runs many concurrent tasks, persisted to the rescue_task table
dto/         → Request/response DTOs; ApiResponse<T> wraps all responses
              (code=200 success; fail() sets a non-200 code with msg)
config/      → SecurityConfig, CorsConfig, MyBatisPlusConfig, RestTemplateConfig, TaskSchedulerConfig
security/    → JwtUtil (JJWT, create/validate) + JwtAuthFilter (OncePerRequestFilter)
util/        → Sm2Util (SM2 C1C3C2 encryption for external auto-login password)
controller/  → REST endpoints (see API Routes below); ExternalCaller auto-fills the cached operator token for SOS proxies
agent/       → AI助手: AgentService (LLM loop + SYSTEM_PROMPT), RescueAgentTools.all() (tool registry),
              one class per tool family (Order*/Batch*/Report*/Vehicle*/Xpeng*), PendingActions (Proposal → confirm),
              TechBusy (technician occupancy), JdbcActionLog (操作记录)
```

**Important**: `SecurityConfig` sets `.anyRequest().permitAll()` — the JWT filter runs but almost all routes are open. The filter populates `SecurityContextHolder` when a valid token is present but does not block unauthenticated requests. The one exception is `/api/agent/**` (自然语言控制), which requires a valid JWT and answers a JSON 401 otherwise. `api/http.ts` does **not** attach the Bearer token; `api/agent.ts` adds it per request.

### Frontend Layer Structure
```
src/api/     → http.ts (axios instance) + per-feature modules (auth.ts, task.ts, routes.ts)
src/stores/  → Pinia stores (auth.ts manages token + user state)
src/router/  → Vue Router (a `beforeEach` guard gates everything behind `/welcome`; see Router note)
src/layouts/ → MainLayout.vue wraps all pages (sidebar menu drives the routes below)
src/views/   → welcome/WelcomeView.vue (cover page, the only unauthenticated route);
              agent/AgentChatView.vue (/agent AI助手, 自然语言控制);
              dashboard/DashboardView.vue; task/MultiTaskDashboard.vue (default /task),
              task/TaskView.vue (/task-single), task/TaskH5View.vue (/task-h5 H5模拟), task/TaskLogsModal.vue;
              order/OrderView.vue (/order), MultiOrderView.vue (/order-multi),
              OrderQueryView.vue (/order-query), CustomerOrderQueryView.vue (/order-customer), SupplierAccountView.vue (/supplier-account);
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

`http.ts` has only a response interceptor: it rejects when `code !== 200` and shows an `ElMessage` (suppress with the per-request `silent: true` option, used by batch pages that log errors per row). It resolves to the whole `ApiResponse` (callers read `.data`), adds no token, and does no 401 redirect.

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
| GET | `/api/agent/notices` | **JWT** | 后台结算 / 批量模拟跑完的提醒（`?after=` 毫秒；页面每 30 s 拉，见 agent.md「后台提醒」） |
| GET / POST | `/api/agent/actions` `/actions/{id}/confirm` `/actions/{id}/cancel` | **JWT** | 待确认操作（`Proposal`）列表、确认执行、取消 |
| GET / POST | `/api/agent/batches/{id}` `/batches/{id}/stop` | **JWT** | 批量模拟进度、中止 |

### Repo root clutter
- `fix_*.js` / `patch_*.js` at the root are old one-off string-replace patch scripts (some hard-code `/root/.openclaw/workspace-coding/...`); they are already applied — never run them.
- `design-system/rescue-console/MASTER.md` holds the UI design tokens / rules for the console pages.
- Most other root files (xlsx, png, `h5/`, `ai-control/`, `Downloads/`) are the user's untracked material — leave them alone and `git add` by path only.

### 详细文档（`docs/dev/`）

下面各功能的接口契约、平台语义、实测记录都在 `docs/dev/` 里，**改哪块之前先读对应那份**（本文件和 API 表里「见『xxx』」的引用都指向这些文件）：

| 文件 | 内容 |
|---|---|
| `docs/dev/external-api.md` | SOS 平台对接：`ExternalRetCode`、`realRescueCategory`、自动传照片 / 救援中分步上传、自动登录 / App 登录、手动令牌、**订单状态码表**、双令牌 |
| `docs/dev/task-simulation.md` | `TaskService`（GPS 模拟、持久化与重启恢复、自动技师流程、APP / H5 / KEFU 通道）+ H5 模拟 |
| `docs/dev/agent.md` | AI助手（自然语言控制）：配置、确认 / 免确认、全部工具（模拟 / 批量 / 续跑 / 派单 / 撤回 / 空驶 / 收回 / 取消 / 报备 / 审核 / 核算链 / 值班 / 异常 / 订单运营 / 客户催单 / 客户评价 / 小鹏多项目拆单）、技师占用、流式进度、实测记录 |
| `docs/dev/agent-smoke-test.md` | AI助手真实平台冒烟测试：发版后照着走的步骤（4 张测试单覆盖批量派单、多条报备、跑完核对、H5、续跑、批量取消） |
| `docs/dev/orders.md` | 多订单发起（批量建单 + 批量模拟 + 轮转技师）、一体化事故订单、多任务预派单 |
| `docs/dev/report.md` | 模拟报备规则引擎、同步到平台（`problemReport/record/add`）、报备用例批量、新增报备、平台报备配置 |
| `docs/dev/vehicle.md` | 供应商车辆管理（`/api/oms/vehicle/manage/*` 代理、multipart 写接口） |

### 必须记住的规则（细节见上面的文件）

- **平台成功判定**只有 `retCode` 为 `0` / `1`（`ExternalRetCode.isSuccess`）；`10001` 等都是错误。`4098` = 空结果。
- **订单状态**：0 未派单 / 10 已派单 / 20 供应商已签收 / 22 已调度 / 25 救援中 / 36 已完成 / 38 空驶 / 40 已取消。
  代码只按 `< 10` 要派单、`< 22` 要调度分支；显示一律用平台的 `caseStatusName`。平台订单删不掉，测试单用完要取消。
- **两种身份别混**：派单 / 调度用坐席 token；技师签收 / 到达 / 开始 / 完成必须用**该技师自己的 App token**（否则「技师编号不符」）。
  没 App 账号的技师走 KEFU 通道（客服账号「调度介入」）。一个技师同一时间只能有一个执行中任务；每个 App 技师要有自己的 `appUUID` / `deviceToken`。
- **`supplierDispatch` 的 `realRescueCategory` 会覆盖订单救援项目**，必须传订单原项目。
- **改字段两边都要改**：`TaskStartRequest` ↔ `TaskController` 手工映射；`OrderMock` ↔ `utils/mock.ts` / `constants/rescue.ts`；
  `AmapService` ↔ `utils/amap.ts`（同一算法）。
- **AI助手写工具**一律先预检、返回 `Proposal`，用户确认后才执行；新增工具在 `RescueAgentTools.all()` 里加，并更新 `AgentService.SYSTEM_PROMPT`。
  改系统提示词或加 / 改工具前后跑一遍 AI助手回归评测 `AgentEvalTest`（真实大模型、工具全 mock，见 `docs/dev/agent.md`「回归评测」）。
- **老库迁移**：`db/*.sql` 只在全新 Postgres 卷上执行；新表 / 新列优先在启动时 `CREATE TABLE / ADD COLUMN IF NOT EXISTS`。
- **时间**一律北京时间（`util/PlatformTime`），容器是 UTC。

### Auth Flow
1. `POST /api/auth/login` (from the `/welcome` cover page) → returns JWT
2. Token stored in `localStorage.token` and the Pinia `authStore`; the router guard only checks that it exists
3. Only `api/agent.ts` sends it (`Authorization: Bearer …`); every other API module calls open routes without it
4. A 401 from `/api/agent/**` throws `AgentAuthError` → `AgentChatView` runs `auth.logout()` + `router.push('/welcome')`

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
