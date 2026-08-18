# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project Overview

Full-stack rescue case management console. Operators create/query dispatch orders on the external SOS platform (`sos.jsecode.com`), drive the rescue lifecycle (assign to rescue org → dispatch technician → technician sign/arrive/start/complete), and run simulated GPS location reporting along a planned AMap driving route.

- **Backend**: Spring Boot 3.2 + MyBatis-Plus + PostgreSQL + JWT auth (`backend/`)
- **Frontend**: Vue 3 + TypeScript + Vite + Element Plus + Pinia + Tailwind (`frontend/`)
- **Design tokens**: `design-system/rescue-console/MASTER.md` + `frontend/src/assets/console.css`

> Repo hygiene note: the repo root also holds leftover one-off patch scripts (`fix_*.js`, `patch_*.js`), unrelated `.md`/`.txt` research documents, and a `photo/` image pool. Only `backend/`, `frontend/`, `db` SQL under `backend/src/main/resources/db`, `docker-compose.yml`, and `design-system/` are live project assets.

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
npm run build    # vue-tsc type-check + build to dist/
npm run preview  # Preview production build
```
There is no lint/test script — `npm run build` (which runs `vue-tsc`) is the only automated frontend check.

### Full stack (Docker)
```bash
docker compose up --build       # Postgres :5432 + backend :8080 + frontend :5173 (nginx :80 in-container)
```
`backend/src/main/resources/db/*.sql` is mounted into `docker-entrypoint-initdb.d` and auto-applied by Postgres on first run (creates `rescue_case`, `rescue_task`, `users` + seeds the `admin` user).

### Environment
- Backend env: `DB_USERNAME`, `DB_PASSWORD`, `JWT_SECRET`, `EXTERNAL_RESCUE_BASE_URL` (defaults `postgres`/`postgres`, dev secret, `https://sos.jsecode.com`)
- Optional outbound proxy for external calls: `HTTP_PROXY_HOST` / `HTTP_PROXY_PORT` (wired in `RestTemplateConfig`; connect timeout 10 s, read timeout 30 s)
- Frontend env (`frontend/.env`, see `.env.example`): `VITE_API_BASE_URL`, plus **three distinct AMap keys** — `VITE_AMAP_KEY` (Web/JS API, used by `MapPicker.vue`), `VITE_AMAP_SECURITY_CODE` (JS API 2.0 security code), `VITE_AMAP_SERVICE_KEY` (Web service/REST key for geocoding + driving-route planning). The JS key and REST key are different key *types* and cannot be swapped.
- PostgreSQL database: `rescue` on port 5432

## Architecture

### Backend Layer Structure
```
entity/      → MyBatis-Plus entities (RescueCase, RescueTask, User) with @TableName/@TableId (Lombok @Data)
mapper/      → BaseMapper extensions; no XML needed for basic CRUD
service/     → Business logic; TaskService runs many concurrent GPS tasks, persisted to rescue_task
dto/         → Request/response DTOs; ApiResponse<T> wraps every response
               (code=200 success; fail() sets a non-200 code with msg)
config/      → SecurityConfig, CorsConfig, MyBatisPlusConfig, RestTemplateConfig, TaskSchedulerConfig
security/    → JwtUtil (JJWT create/validate) + JwtAuthFilter (OncePerRequestFilter)
util/        → Sm2Util (SM2 C1C3C2 encryption for the external auto-login password)
controller/  → REST endpoints (see API Routes below)
```

**Important**: `SecurityConfig` sets `.anyRequest().permitAll()` — the JWT filter runs and populates `SecurityContextHolder` when a valid token is present, but no route is actually blocked. The "JWT" column below reflects what the frontend sends, not enforcement.

### Frontend Layer Structure
```
src/api/        → http.ts (axios instance) + per-feature modules (auth.ts, task.ts, routes.ts)
src/stores/     → Pinia: auth.ts (token + username), theme.ts (dark mode), handoff.ts (cross-page data)
src/router/     → Vue Router with a global login guard (see Router below)
src/layouts/    → MainLayout.vue — sidebar + topbar + closable tab bar + <keep-alive> router-view
src/views/      → welcome/WelcomeView.vue (cover + login gate)
                  dashboard/DashboardView.vue
                  task/MultiTaskDashboard.vue (/task), task/TaskView.vue (/task-single),
                  task/TaskLogsModal.vue
                  order/OrderView.vue (/order), OrderQueryView.vue, SupplierAccountView.vue
                  auth/LoginView.vue (legacy, unrouted)
src/components/ → MapPicker.vue (AMap map + animated vehicle marker)
                  task/CanvasProgress.vue (canvas progress bar), task/TaskCard.vue
src/types/      → Shared TypeScript types (task.ts)
src/utils/      → amap.ts (JS API loader, geocode, driving-route planning, route resampling)
src/assets/     → main.css (Tailwind + base), console.css (design tokens + Element Plus theme bridge)
```

**Router**: `router/index.ts` has a global `beforeEach` guard driven by `localStorage.token` — unauthenticated users are forced to `/welcome`, authenticated users hitting `/welcome` are sent to `/dashboard`. `/` redirects to `/welcome`; unknown paths redirect to `/`. All real pages are children of `MainLayout` and carry `meta.title`, which feeds both the topbar breadcrumb and the tab labels. `views/auth/LoginView.vue` is legacy and unrouted — login lives in `WelcomeView.vue`.

**Tabs & keep-alive**: `MainLayout.vue` pushes each visited route path into a local `tabs` array, renders them as closable `el-tabs` (the `/dashboard` tab is not closable), and wraps `router-view` in `<keep-alive>` — page component state survives tab switches. Tab state is in-memory only and resets on reload.

**Theme**: dark is the default. `main.ts` adds `dark` to `<html>` before mount unless `localStorage.theme === 'light'` (prevents a white flash); `stores/theme.ts` toggles the class and persists the choice. Styling is token-driven via `--rc-*` variables in `console.css`, which also remaps Element Plus `--el-*` variables — prefer these tokens over hardcoded colors.

The axios interceptor in `http.ts` unwraps the `ApiResponse` envelope, rejects and shows an Element Plus error toast when `code !== 200`, and shows a network-error toast otherwise. Note: it does **not** attach the JWT and has no 401 redirect — auth gating is the router guard's job. Default timeout is 10 s (`taskApi.autoUpload` overrides it to 60 s).

### API Routes

| Method | Path | Description |
|--------|------|-------------|
| POST | `/api/auth/login` | Local login (BCrypt against `users`), returns JWT |
| GET | `/api/cases` | List rescue cases (paginated, keyword search) |
| GET | `/api/cases/{caseId}` | Case detail |
| POST | `/api/cases/{caseId}/agent-assign` | Assign case to a rescue org (→ `rms/agentAssign`), `?rescueOrgId=` |
| POST | `/api/cases/{caseId}/dispatch` | Dispatch technician (→ `rms/supplierDispatch`) |
| POST | `/api/cases/{caseId}/technician/sign` | Technician sign (→ `jisSign`, handleMethod 30) |
| POST | `/api/cases/{caseId}/technician/arrive` | Technician arrive (→ `jisArrive`, 32) |
| POST | `/api/cases/{caseId}/technician/start` | Technician start (→ `jisStart`, 34) |
| POST | `/api/cases/{caseId}/technician/complete` | Technician complete (→ `jisComplete`, 36) |
| POST | `/api/callback/order` | Inbound webhook from the external SOS platform |
| GET | `/api/external/order/{caseId}` | Order detail (`queryOrderByCaseId`), auto-supplies cached ESB token |
| POST | `/api/external/order/create` | Create order (`addOrderForDidi`); `X-Esb-Token` optional |
| POST | `/api/external/order/query` | Order list (`queryOrderManage`), server-side token |
| GET | `/api/external/order/sample-image` | Required photo config (`getRescueSampleImage`) |
| POST | `/api/external/oms/acct/list` | Supplier account query (`oms/acct/list`), server-side token |
| GET | `/api/external/rms/task-list/{caseId}` | Technician task list for a case (`queryRescueTaskListByCaseId`) |
| POST | `/api/external/caseFile/uploadImage` | Multipart passthrough upload of one image |
| POST | `/api/external/caseFile/autoUpload` | Auto-upload one random photo per required type (see below) |
| GET | `/api/external/ping` | Connectivity check to the external SOS base URL |
| POST | `/api/external/auth/login` \| `/refresh` | Server-side operator auto-login; returns/caches ESB token |
| POST | `/api/external/auth/app-login` | Technician App login (`?tech=hu\|chen`) |
| POST | `/api/task/start` | Start a GPS simulation task; returns `taskId` |
| POST | `/api/task/pause` \| `/resume` \| `/stop` | Control a task (`?taskId=`, also accepts workId) |
| GET | `/api/task/status` | One task's state (`?taskId=`, also accepts workId) |
| GET | `/api/task/status/all` | Active tasks created within the last 7 days |
| GET | `/api/task/logs` | Report history for a task (paginated) |
| GET | `/api/routes/list` \| POST `/save` \| DELETE `/{routeId}` | Saved routes (**in-memory only**, lost on restart) |
| GET | `/api/health` | Health check (returns `{status:UP}`; there is no `/actuator/*`) |

### External API Integration

`ExternalRescueApiService` calls `sos.jsecode.com` via `RestTemplate`. It sends `esb-token` from the explicit argument, falling back to the current request's `X-Esb-Token` header. Responses use `retCode`/`retMsg` (not `code`/`msg`) — `retCode < 0` = error; `retCode >= 0` (including `retCode=1`) = success. `isRetCodeSuccess()` in `ExternalOrderController` encodes the same rule.

`ExternalOrderController` uses `RestTemplate` directly (not `ExternalRescueApiService`) for all order/account/photo endpoints. Network errors (timeout, unreachable) are turned into structured Chinese messages suggesting `HTTP_PROXY_HOST`/`HTTP_PROXY_PORT`. Most endpoints call `ExternalAuthController.getCachedToken()` themselves and retry once with a forced refresh on HTTP 401.

**Auto image upload** (`POST /api/external/caseFile/autoUpload`): resolves the external `workId` from `TaskService.getActiveWorkIdByCaseId(caseId)` (falling back to a `taskId` in the body), fetches `caseFromOrgId` via `queryOrderByCaseId`, reads the required photo types (`requiredFlag=1`) from `getRescueSampleImage`, and for each type picks a **random** file from the hardcoded container dir **`/app/photo`** and posts it to `oms/caseFile/uploadImage`, sleeping 3 s between uploads to avoid rate limiting. That dir is a bind mount → host `./photo/` (see `docker-compose.yml`), so adding/removing images takes effect without a rebuild. Caveats: it uses `listFiles()` with **no extension filter** — keep only real images in `photo/` (a stray `.DS_Store` or subdirectory could be picked and fail); and `/app/photo` only resolves inside Docker, so a native backend run needs the path adjusted or a symlink. `MultiTaskDashboard.vue` calls this automatically once a task's technician flow reaches completed, de-duplicated by an in-memory `Set`.

`ExternalAuthController` (`/api/external/auth/*`) is a **server-side auto-login proxy** so the frontend rarely needs a hand-entered token:
- `POST /login` runs the external 3-step operator login (fetchVerifyCode → getPublicKey → `v2/login` with the password SM2-encrypted by `Sm2Util.encryptC1C3C2`) and caches the result per `loginName` for `token-ttl-minutes` (default 60). `POST /refresh` (or `forceRefresh=true`) forces a re-login. The verify code is fixed (`1234` in config).
- `getCachedToken()` / `getCachedToken(true)` expose the cached operator token to other beans (`ExternalOrderController`, `RescueCaseController`), which is why `X-Esb-Token` is optional on nearly every endpoint.
- `POST /app-login?tech=hu|chen` performs the technician **App** login (single POST to `/api/auth/v2/appLogin`); those passwords are already SM2 ciphertext in config and are forwarded verbatim (no re-encryption, not cached).
- External calls retry transient failures (timeout/unreachable **and** truncated large-response extraction errors) up to `MAX_RETRIES` (2) with linear 500 ms backoff; HTTP 4xx/5xx are not retried.

Credentials and App-login device params live under `external.rescue.auth.*` / `external.rescue.app-login.*` in `application.yml`, all env-overridable (e.g. `EXTERNAL_RESCUE_LOGIN_NAME`, `EXTERNAL_RESCUE_APP_PASSWORD`).

**`TaskController` note**: it manually maps a raw `Map<String, Object>` body → `TaskStartRequest` setters instead of using `@RequestBody TaskStartRequest`. When renaming or adding fields on `TaskStartRequest`, update the setters in `TaskController.start()` too, or the field silently stays null. (`origin`/`destination` on the DTO are currently unmapped — only `routePoints` is used.)

### TaskService (GPS Simulation)

`TaskService` runs **many concurrent tasks**, keyed by `taskId` (`TASK_<epochMillis>`) in an in-memory `ConcurrentHashMap<String, TaskContext>` and mirrored to the `rescue_task` table. Each task walks its route point list, calling `ExternalRescueApiService.reportLocation()` (→ `rms/addRescueProcessAppPosPoints`) once per `intervalSeconds` on a shared `ThreadPoolTaskScheduler` (`TaskSchedulerConfig`). State per task: `idle → running ↔ paused → stopped/completed`.

- **Scheduling**: each tick self-schedules the next one, so the first point uploads *after* the first `intervalSeconds` delay, not immediately on start.
- **Persistence & restart**: `start`/`pause`/`resume`/`stop` and every report tick write status + `currentPointIndex` + serialized `logsJson`/`routePointsJson` to `rescue_task`. On boot, `@PostConstruct init()` reloads every row with `status='running'` and reschedules it, so tasks survive a restart. `@PreDestroy` cancels the scheduled futures.
- **taskId vs workId**: `getStatus`, `getLogs`, `pause`/`resume`/`stop` all accept either the internal `taskId` or the external `workId` — active in-memory tasks are searched first, then the DB. Only one active (running/paused) task is allowed per `caseId`.
- **Dashboard retention**: `getAllStatus()` returns only in-memory tasks created within `DASHBOARD_RETENTION_DAYS` (7), so the monitoring board doesn't grow without bound.
- **Auto technician flow**: when `autoTechnicianFlow=true` (requires `workId`), the task fires jisSign on start, then jisArrive / jisStart / jisComplete as route progress crosses 25% / 50% / 100% (`triggerSign/Arrive/Start/Complete`, each retried twice via `tryWithRetry`). Progress flags (`signed/arrived/started/completed`) are persisted and surfaced in `TaskStatus`.

### RescueCase Status Codes

`caseStatus` values from the external platform:
- `<10` = 未派单 (not yet assigned to a rescue org)
- `10` = 已派单 (dispatched, awaiting rescue)
- `20` = 已签收 (signed by supplier)
- `30` = 已调度技师 (technician dispatched)
- `40` = 技师已签收 (technician signed)
- `50` = 技师已到达 (technician arrived)
- `60` = 技师已开始 (technician started work)
- `70` = 已完成 (completed)

### Auth Flow (local console login)
1. `WelcomeView.vue` posts to `POST /api/auth/login` → JWT + username
2. Stored in `localStorage` (`token`, `username`) via the Pinia `auth` store
3. The router guard reads `localStorage.token` on every navigation
4. Logout clears the store + storage and returns to `/welcome`

Seed credentials come from `backend/src/main/resources/db/users.sql` (`admin`, BCrypt hash, idempotent upsert on re-init).

### Token Model (external platform)

Three external tokens are cached in `localStorage` by `TaskView.vue`, and `tokenSource` (`auto` | `hu` | `chen`) selects which one the lifecycle actions use:

| Key | Source | Used for |
|-----|--------|----------|
| `esb_token` | `/api/external/auth/login` (operator) | default (`auto`) for order + lifecycle calls |
| `tech_token` | `/api/external/auth/app-login?tech=hu` | acting as technician 胡伟 |
| `chen_token` | `/api/external/auth/app-login?tech=chen` | acting as technician 陈123456 |

The selected token is sent as `X-Esb-Token` on case/technician calls and passed as `esbToken` in the task start payload, where `TaskService` stores it and forwards it on every GPS report. Because the backend falls back to `ExternalAuthController.getCachedToken()`, omitting the header still works for most endpoints.

### One-click order flow (TaskView)

`queryOrder()` in `TaskView.vue` is the main operator workflow and chains several calls:
1. Query order detail → fill origin/destination/company fields from the response
2. Auto-preview the driving route when both coordinates are present and the task is idle
3. Branch on `caseStatus`: `<10` → `agentAssign` then `dispatch`; `=10` → `dispatch`; `≥20` → no auto action
4. After a successful dispatch, `autoFetchTaskId()` queries `rms/task-list/{caseId}` and fills the `workId` field

`OrderView.vue` pushes a newly created `caseId` into the `handoff` store so `/task-single` can pick it up.

### Map & route planning

`utils/amap.ts` loads the AMap JS API once (cached promise), geocodes addresses and plans driving routes through `restapi.amap.com` (REST key), and `resampleRoute()` re-samples the raw polyline into evenly spaced points — the sample step, together with `intervalSeconds`, sets the simulated speed.

`MapPicker.vue` draws origin/destination markers, the route polyline, and an animated vehicle marker. The marker uses an **up-pointing SVG arrow** so `rotate(bearing)` maps directly to true heading; on degenerate segments (duplicate points, route end, pauses) it keeps the previous angle rather than snapping to north. Don't reintroduce an emoji glyph here — it reintroduces the rotation-offset hack.

## Conventions

- All backend responses are wrapped in `ApiResponse<T>`; user-facing failure messages are Chinese and surfaced verbatim by the axios interceptor.
- Comments in both stacks are Chinese where they explain business rules; match the surrounding style.
- New frontend styling should use `--rc-*` tokens from `console.css` (and the design system in `design-system/rescue-console/MASTER.md`) rather than literal colors, so light/dark both work.
- New pages: add the route with a `meta.title` under the `MainLayout` children, add the sidebar `el-menu-item`, and the tab bar picks it up automatically.
- There are no automated tests in the repo yet (`backend/src/test` is absent); verify backend changes by running the app and frontend changes with `npm run build`.

## Skill & Workflow Reference

These map task types to user-level skills (they are not checked into this repo — skip any that isn't available in the session).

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
