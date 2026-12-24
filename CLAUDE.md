# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project Overview

Full-stack rescue case management application. Operators receive dispatch orders from the external SOS platform (`sos.jsecode.com`), manage the rescue lifecycle (sign → dispatch technician → technician sign/arrive/start/complete), and run simulated GPS location reporting along a route.

- **Backend**: Spring Boot 4.2 + MyBatis-Plus + PostgreSQL + JWT auth (`backend/`)
- **Frontend**: Vue 3 + TypeScript + Vite + Element Plus + Pinia + Tailwind (`frontend/`)

## Commands

### Backend
```bash
cd backend
mvn spring-boot:run             # Start dev server on :8080 (no ./mvnw wrapper in this repo)
mvn test                              # Run all tests (~520; most cover com.rescue.agent and TaskService; AgentEvalTest is skipped unless AGENT_EVAL=1)
mvn test -Dtest=ExternalRetCodeTest   # Run a single test class
mvn package -DskipTests         # Build JAR
```
The deployment host has no `mvn` / `java`; run the same goals through Docker there:
```bash
cd backend
docker run --rm -v "$PWD":/w -v /root/.m2:/root/.m2 -w /w maven:3.9-eclipse-temurin-17 mvn -B test   # add -Dtest=ClassName for one class
```

### Frontend
```bash
cd frontend
npm run dev      # Start Vite dev server on :5173
npm test         # Vitest, all tests (~300, no network, no backend; about 1.5 min)
npx vitest run src/utils/amap.test.ts   # Run a single test file
npm run build    # Type-check (tests included) + build to dist/
npm run preview  # Preview production build
```

### Full stack (Docker)
```bash
docker compose up -d --build            # Postgres + backend :8080 + frontend :5173 (nginx; container port 80)
docker compose up -d --build backend    # Redeploy one service (backend | frontend)
```
Compose publishes 5173 and 8080 on loopback only (`127.0.0.1` and `::1`), so nothing bypasses the tunnel; outside access goes through a
Cloudflare tunnel (`cloudflared` on the host → `localhost:5173`). The compose frontend and `npm run dev` both use host port 5173. Compose does not publish Postgres to the host, so a backend run
outside Docker needs its own Postgres on `localhost:5432`.
The SQL files in `backend/src/main/resources/db/` are mounted to `docker-entrypoint-initdb.d` and auto-applied (alphabetical order) only on a **fresh** Postgres volume; existing DBs must run the `ALTER ... IF NOT EXISTS` migrations (`rescue_h5.sql`, `rescue_report.sql`) by hand.

The frontend has no linter; `npm run build` (vue-tsc) is the type check. Tests sit next to the code as `*.test.ts`. `src/test/setup.ts`
replaces `ElMessage` / `ElMessageBox` with recording fakes and makes un-stubbed `fetch` calls fail; a test that needs the real components
calls `vi.unmock('element-plus')`.
Whole-page tests mount the real page through `src/test/page.ts`: `backend.on('GET /api/x/:id', reply)` fakes the backend at the axios level, `click` / `type` / `choose` / `answer`
work by the text on screen, and a request nobody stubbed or any console warning fails the test. `layouts/appPages.test.ts` opens every route with the backend down
and checks that menu, routes and icons match, so a new page is covered as soon as it is in the router. `src/test/backendSync.test.ts` reads the backend sources and fails
when a table that exists on both sides (statuses, rescue categories, plate prefixes, AMap parameters, notice titles) was changed on one side only.

**CI**: `.github/workflows/ci.yml` runs on every PR and on pushes to `main` — backend `mvn -B test` (JDK 17, unit tests only,
no database) and frontend `npm ci && npm test && npm run build` (Node 22). Pushing changes under `.github/workflows/` needs a GitHub
token with the `workflow` scope (`gh auth refresh -h github.com -s workflow`).

**Merging**: merge a PR only after both checks (`Backend tests`, `Frontend build`) pass on its latest commit — wait with
`gh pr checks <PR#> --watch`. If one fails or has not run, fix it first; do not merge. GitHub does not enforce this: branch
protection on a private repo needs GitHub Pro. Changes to `main` go through a PR, not a direct push.

### Environment
- Backend reads `DB_USERNAME`, `DB_PASSWORD`, `JWT_SECRET`, `EXTERNAL_RESCUE_BASE_URL` from env (defaults: `postgres`/`postgres`, a random key per start, `https://sos.jsecode.com`); login JWTs last `JWT_EXPIRATION_MS` (default 30 days — it was 24 h and the 自然语言控制 page kept bouncing people back to `/welcome` with a 401)
- Optional HTTP proxy for external calls: `HTTP_PROXY_HOST` / `HTTP_PROXY_PORT` (configured in `RestTemplateConfig`; connect timeout 10 s, read timeout 30 s)
- Frontend reads `VITE_API_BASE_URL` from `frontend/.env`; it is left **empty** on purpose, so `/api` stays same-origin (nginx reverse proxy in Docker, Vite `server.proxy` → `localhost:8080` in dev). `VITE_AMAP_KEY` / `VITE_AMAP_SECURITY_CODE` (JS API) and `VITE_AMAP_SERVICE_KEY` (REST, a different key type) live there too
- AI助手 needs `LLM_BASE_URL` / `LLM_API_KEY` / `LLM_MODEL` (plus `AGENT_*` defaults) — passed through `docker-compose.yml` from the repo-root `.env`
- Group-chat notifications (optional): `NOTIFY_WEBHOOK_URL` / `NOTIFY_WEBHOOK_SECRET` — Feishu / DingTalk / WeCom bot; the URL is a credential, never log it
- Platform accounts (`EXTERNAL_RESCUE_LOGIN_NAME` / `_PASSWORD` for the operator, plus `_SUPPLIER_*`, `_CS_*` 客服, `_ADMIN_*`, `_COST_ACCOUNTS`, `_APP_*` = the two App technicians 胡伟 / 陈123456, `_APP_TECHS` = other rescue companies' App technicians), `XPENG_USERID` / `_SEQNO` / `_FLOWINTIME` / `_TOKEN` (小鹏报案接口 head, see agent.md「小鹏多项目拆单」), `CLAIM_BASE_URL` (intranet claim API) and `AMAP_SERVICE_KEY` (backend route planning, same key as `VITE_AMAP_SERVICE_KEY`) are also env-driven — the full list is the `backend.environment` block of `docker-compose.yml` / `application.yml`
- In Docker only variables listed in that `backend.environment` block reach the app. `JWT_EXPIRATION_MS`, `HTTP_PROXY_*`, `EXTERNAL_RESCUE_APP_VERSION`
  (and the other App client details), `AGENT_MAX_ROUNDS` and a few others exist only in `application.yml`: setting them in `.env` does nothing
  until they are added to compose. `JWT_SECRET` has no compose default and must be set in `.env`
- Uploaded / auto-generated photos live in `./photo` (mounted to `/app/photo` in Docker)
- PostgreSQL database: `rescue` on port 5432; `db/users.sql` seeds user `admin`; its seed password is not documented, so a fresh install sets one with the command in README「部署」

## Architecture

### Backend Layer Structure
```
entity/      → MyBatis-Plus entities (RescueCase, RescueTask, User, Report{Category,Scene,Record}) with @TableName/@TableId (Lombok @Data)
mapper/      → BaseMapper extensions; no XML needed for basic CRUD
service/     → Business logic; TaskService runs many concurrent tasks, persisted to the rescue_task table
              (its parts: TechnicianFlow = the four steps + photo gate, AutoDuty = vehicle position + clock in/out, StageHooks)
dto/         → Request/response DTOs; ApiResponse<T> wraps all responses
              (code=200 success; fail() sets a non-200 code with msg)
config/      → SecurityConfig, CorsConfig, MyBatisPlusConfig, RestTemplateConfig, TaskSchedulerConfig
security/    → JwtUtil (JJWT, create/validate) + JwtAuthFilter (OncePerRequestFilter)
util/        → Sm2Util (SM2 C1C3C2 encryption for external auto-login password)
controller/  → REST endpoints (see API Routes); ExternalCaller auto-fills the cached operator token for SOS proxies
agent/       → AI助手: AgentService (LLM loop + SYSTEM_PROMPT), RescueAgentTools.all() (tool registry: joins the
              *Tools families, which only describe the tools and read their arguments), the logic in Order*/Batch*/Report*/Vehicle*/Xpeng*, PendingActions (Proposal → confirm),
              TechBusy (technician occupancy), JdbcActionLog (操作记录), BatchSimulation (batch queue, also used by the 多订单发起 page)
multiorder/  → 多订单发起 / 多任务预派单: order list kept on the server, orders sent and pre-dispatches accepted (`PreAcceptService`) in background threads (survive restarts);
              OrderSubmitter = the one safe way to create a platform order (no answer → look it up by plate, never re-send blindly)
reportrun/   → 报备用例批量 / 新增报备: create + dispatch + report in the background, results kept in report_run, cancel test orders
```

**Important**: every route needs the login JWT (`Authorization: Bearer …`) except the ones listed in `SecurityConfig`: `POST /api/auth/login`, `GET /api/health`, `POST /api/callback/order`. Everything else answers a JSON 401, or 503 when the token is fine but the user lookup fails (database down), so an outage does not log people out. `SecurityConfigTest` requests every `@RestController` route without a token; a new open route must be added in both places. The JWT is separate from the SOS platform token (`X-Esb-Token`). On the frontend `api/http.ts` attaches it, so call the backend through `http` only; `fetch` (agent chat stream), `<img src>` and `window.open` do not carry it.

### Frontend Layer Structure
```
src/api/        → http.ts (axios instance) + one module per feature
src/router/     → index.ts is the page list: every path, its Chinese title and view file
src/layouts/    → MainLayout.vue wraps all pages except /welcome; its sidebar menu is maintained separately from the router
src/views/      → one folder per area (agent, task, order, vehicle, report, dashboard, welcome)
src/icons.ts    → global icon registry: an icon used as a tag or by string name must be listed here, or it renders blank
src/composables/ → page logic without UI: useMultiOrderList (server-synced list), useReportRuns (server-side report runs), useOrderGenerator, useReportOptions;
              the single-task page is split into useTaskForm / useTaskTokens / useTaskRoute / useSavedRoutes / useTaskOrder / useTaskRun
src/constants/  → rescue.ts (RESCUE_TYPES / RESCUE_CATEGORIES / CATEGORIES_NEED_DEST, shared by both order pages; ORDER_STATUSES)
src/utils/      → amap.ts (AMap loader, geocode/regeo/district/driving-route), mock.ts (random plate/name/phone for batch orders)
```

**Router note**: `router/index.ts` has a `beforeEach` guard keyed on `localStorage.token`: unauthenticated visitors are pushed to `/welcome?redirect=<original path>` (the cover page, rendered outside `MainLayout`) and sent back there after login; an authenticated visit to `/welcome` jumps to the `redirect` target or `/dashboard`. `utils/loginRedirect.ts` accepts in-site paths only. To show the cover while logged in, `MainLayout` renders `WelcomeView` (`viewing`) as an overlay instead of routing to `/welcome`: leaving `MainLayout` drops its `keep-alive` pages (tabs, half-filled forms, batches running in the page). There is no `/login` route — any unknown path falls through to the catch-all → `/` → `/welcome`.
The same file reloads the page when a lazy route chunk fails to load (`router.onError` + `vite:preloadError`, at most once per 10 s): after a frontend redeploy an already-open tab asks for old hashed chunk names, gets 404, and the navigation used to fail silently — the 自然语言控制 page cleared the expired token but never reached `/welcome`, so every later message was a 401.

**添加到手机桌面**: `public/manifest.webmanifest` + `public/icons/` make the site installable; `utils/install.ts` catches the browser's install event (registered in `main.ts` before mount) and picks the manual steps per browser for `InstallDialog`.
Opened from the home screen there is no browser reload button, so the sidebar shows 「刷新页面」 instead. There is deliberately no service worker: nothing works offline here anyway, and a cached old page after a redeploy is worse. `nginx.conf` supplies the `.webmanifest` content type.

`http.ts` rejects when `code !== 200` and shows an `ElMessage` (suppress with the per-request `silent: true` option, used by batch pages that log errors per row). It resolves to the whole `ApiResponse` (callers read `.data`). A request interceptor adds the login JWT; an HTTP 401 goes to `utils/session.ts` `sessionExpired()`. Only our own login check answers HTTP 401 — platform 401s come back as other errors — so keep it that way.

### API Routes

Full route table: `docs/dev/api-routes.md` (update it when adding a route). What the paths don't tell you:
- Everything needs the login JWT except login, health and the platform callback.
- `/api/external/**` proxies the SOS platform; most calls go through `ExternalCaller`, which supplies the cached operator token (or the 客服 / admin account's) and handles a 401.
- `/api/task/*` control and status calls take `?taskId=`, which also accepts a workId.
- Health check is `/api/health`; there is no `/actuator/*`.

### Repo root clutter
- `design-system/rescue-console/MASTER.md` holds the UI design rules for the console pages; the colour tokens in use are in `frontend/src/assets/console.css`.
  No text on screen is smaller than 12px. Text colours come from `--rc-text*` / `--rc-primary` / `--rc-success`… (Tailwind: `text-rc-1/2/3`), which reach 4.5:1
  in both themes; put white text only on the `--rc-*-fill` colours. Long forms: `rc-form-dense` (two fields per row on phones, `rc-wide` = full row) and
  `rc-form-ops` (submit buttons stick to the bottom edge)
- Most other root files (xlsx, png, `h5/`, `ai-control/`, `Downloads/`) are the user's untracked material — leave them alone and `git add` by path only.

### 详细文档（`docs/dev/`）

下面各功能的接口契约、平台语义、实测记录都在 `docs/dev/` 里，**改哪块之前先读对应那份**：

| 文件 | 内容 |
|---|---|
| `docs/dev/api-routes.md` | 后端接口一览（方法、路径、是否要 JWT、用途） |
| `docs/dev/external-api.md` | SOS 平台对接：`ExternalRetCode`、`realRescueCategory`、自动传照片 / 救援中分步上传、自动登录 / App 登录、手动令牌、坐标系与车辆位置上报 / 自动上班、**订单状态码表**、双令牌 |
| `docs/dev/task-simulation.md` | `TaskService`（GPS 模拟、持久化与重启恢复、自动技师流程、APP / H5 / KEFU 通道）+ H5 模拟 |
| `docs/dev/agent.md` | AI助手（自然语言控制）：配置、确认 / 免确认、全部工具（模拟 / 批量 / 续跑 / 派单 / 撤回 / 空驶 / 收回 / 取消 / 报备 / 审核 / 核算链 / 值班 / 异常 / 订单运营 / 客户催单 / 客户评价 / 小鹏多项目拆单）、技师占用、流式进度、实测记录 |
| `docs/dev/agent-smoke-test.md` | AI助手真实平台冒烟测试：发版后照着走的步骤（4 张测试单覆盖批量派单、多条报备、跑完核对、H5、续跑、批量取消） |
| `docs/dev/orders.md` | 多订单发起（批量建单 + 批量模拟 + 轮转技师）、一体化事故订单、多任务预派单 |
| `docs/dev/report.md` | 模拟报备规则引擎、同步到平台（`problemReport/record/add`）、报备用例批量、新增报备、平台报备配置 |
| `docs/dev/operations.md` | 运维：数据库备份与恢复、日志、改登录密码 |
| `docs/dev/vehicle.md` | 供应商车辆管理（`/api/oms/vehicle/manage/*` 代理、multipart 写接口） |

### 必须记住的规则（细节见上面的文件）

- **平台成功判定**只有 `retCode` 为 `0` / `1`（`ExternalRetCode.isSuccess`）；`10001` 等都是错误。`4098` = 空结果。
- **订单状态**：0 未派单 / 10 已派单 / 20 供应商已签收 / 22 已调度 / 25 救援中 / 35 救援失败 / 36 已完成 / 38 空驶 / 40 已取消。
  代码只按 `< 10` 要派单、`< 22` 要调度分支；显示一律用平台的 `caseStatusName`。平台订单删不掉，测试单用完要取消。
- **两种身份别混**：派单 / 调度用坐席 token；技师签收 / 到达 / 开始 / 完成必须用**该技师自己的 App token**（否则「技师编号不符」）。
  没 App 账号的技师走 KEFU 通道（客服账号「调度介入」）。一个技师同一时间只能有一个执行中任务；每个 App 技师要有自己的 `appUUID` / `deviceToken`。
- **`supplierDispatch` 的 `realRescueCategory` 会覆盖订单救援项目**，必须传订单原项目。
- **改字段两边都要改**：`TaskStartRequest` ↔ `TaskController` 手工映射（报备字段走 `readReport`，`SimOptions` 共用）；`OrderMock` ↔ `utils/mock.ts` / `constants/rescue.ts`；
  `OrderList.STATUSES` ↔ `constants/rescue.ts` 的 `ORDER_STATUSES`；`AmapService` ↔ `utils/amap.ts`（同一算法）。
- **AI助手写工具**一律先预检、返回 `Proposal`，用户确认后才执行；新增工具加在对应的族（`ToolFamily` 子类，如 `OrderEditTools`）里，并更新 `AgentService.SYSTEM_PROMPT`。
  改系统提示词或加 / 改工具前后跑一遍 AI助手回归评测 `AgentEvalTest`（真实大模型、工具全 mock，见 `docs/dev/agent.md`「回归评测」）。
- **老库迁移**：`db/*.sql` 只在全新 Postgres 卷上执行；新表 / 新列优先在启动时 `CREATE TABLE / ADD COLUMN IF NOT EXISTS`。
- **坐标系**：路线、页面、本地日志都是 GCJ-02；App 通道上报（逐点轨迹、车辆位置、技师各步骤、照片）发 WGS-84，在发送处用 `CoordUtil.gcj02ToWgs84` 转一次。
  漏转或重复转都会偏几百米。H5 通道的步骤位置仍发 GCJ-02（`gpsType=gcj02`），客服介入原样传订单坐标。
- **自动上班**（`TASK_AUTO_ON_DUTY`，默认开）：App 通道自动流程会替没上班的技师上班、结束后恢复；上班期间平台可能派真实订单给他。
  报车辆位置的接口会连带改技师上班状态，调用前先查 `VehicleDuty`。
- **平台没给结果的建单不能直接重发**（`createOrder` 回 504）：先按车牌 / 手机查有没有建成，见 orders.md「后台发单」。
- **高德调用**都走 `AmapService.get` / `utils/amap.ts restGet`（排队 + 超限重试），不要直接 `fetch`。
- **JSON 用 Jackson 3**（`tools.jackson.*`，注解仍是 `com.fasterxml.jackson.annotation.*`）。类路径上还有 `jjwt` 带的 Jackson 2，别导错包。
  `spring.jackson.use-jackson2-defaults` 要开着（库里有旧版写的 JSON）；自己建 mapper 用 `JsonMapper.builderWithJackson2Defaults()`。
  没有无参构造的类要从 JSON 读回来，必须写 `@JsonCreator` + `@JsonProperty`（如 `TaskService.RoutePoint`），否则重启后读不出任务路线。
- **时间**一律北京时间（`util/PlatformTime`），容器是 UTC。

### Auth Flow
1. `POST /api/auth/login` (from the `/welcome` cover page) → returns JWT. 5 failures per account + IP lock that pair for 5 min (`security/LoginAttempts`, in memory). The client IP comes from `X-Forwarded-For` via `server.tomcat.remoteip`, because nginx sits in front of the backend
   `POST /api/auth/password` changes the password and sets `users.token_valid_after`, which voids every token issued earlier; it returns a fresh one
2. Token stored in `localStorage.token` and the Pinia `authStore`; the router guard only checks that it exists
3. `api/http.ts` sends it with every request; the agent chat stream uses `fetch` and adds it itself
4. A 401 → `sessionExpired()` logs out once and goes to `/welcome?expired=1&redirect=…`, which shows 「登录已过期」. It ignores 401s of requests sent with an older token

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
| 深度研究、竞品分析、行业调研 | `deep-research` |
