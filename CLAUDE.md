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
mvn test                        # Run all tests
mvn test -Dtest=UserServiceTest # Run single test class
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
entity/      → MyBatis-Plus entities with @TableName/@TableId (Lombok @Data)
mapper/      → BaseMapper extensions; no XML needed for basic CRUD
service/     → Business logic; TaskService is stateful (in-memory, single task slot)
dto/         → Request/response DTOs; ApiResponse<T> wraps all responses
              (code=200 success; fail() sets a non-200 code with msg)
config/      → SecurityConfig, CorsConfig, MyBatisPlusConfig, RestTemplateConfig
security/    → JwtUtil (JJWT, create/validate) + JwtAuthFilter (OncePerRequestFilter)
controller/  → REST endpoints (see API Routes below)
```

**Important**: `SecurityConfig` sets `.anyRequest().permitAll()` — the JWT filter runs but all routes are currently open. The filter populates `SecurityContextHolder` when a valid token is present but does not block unauthenticated requests.

### Frontend Layer Structure
```
src/api/     → http.ts (axios instance) + per-feature modules (auth.ts, task.ts, routes.ts)
src/stores/  → Pinia stores (auth.ts manages token + user state)
src/router/  → Vue Router (no per-route guard; auth is enforced by 401→redirect in axios interceptor)
src/layouts/ → MainLayout.vue wraps all authenticated pages
src/views/   → auth/LoginView.vue, dashboard/DashboardView.vue, task/TaskView.vue, order/OrderView.vue
src/components/ → MapPicker.vue (AMap address picker)
src/types/   → Shared TypeScript types (task.ts)
src/utils/   → amap.ts (AMap JS API loader)
```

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
| POST | `/api/external/order/create` | No | Proxy create order to external SOS (`addOrderForDidi`; passes `X-Esb-Token` → `esb-token`) |
| GET | `/api/external/ping` | No | Connectivity check to external SOS base URL |
| POST | `/api/task/start` | JWT | Start GPS location simulation task |
| POST | `/api/task/pause` \| `/resume` \| `/stop` | JWT | Control simulation |
| GET | `/api/task/status` | JWT | Current task state |
| GET | `/api/task/logs` | JWT | Report history (paginated) |
| GET | `/api/routes/list` | JWT | List saved routes (in-memory) |
| POST | `/api/routes/save` | JWT | Save route |
| DELETE | `/api/routes/{routeId}` | JWT | Delete route |
| GET | `/actuator/health` | No | Health check |

### External API Integration

`ExternalRescueApiService` calls `sos.jsecode.com` using `RestTemplate`. All calls forward the `X-Esb-Token` request header as `esb-token` to the external service. Responses use `retCode`/`retMsg` (not `code`/`msg`) — `retCode < 0` = error; `retCode >= 0` (including `retCode=1`) = success.

`ExternalOrderController` directly uses `RestTemplate` (not `ExternalRescueApiService`) for order query/create endpoints. Network errors (timeout, unreachable) return structured Chinese error messages suggesting `HTTP_PROXY_HOST`/`HTTP_PROXY_PORT` if the external service is unreachable.

**`TaskController` note**: manually maps raw `Map<String, Object>` body → `TaskStartRequest` setters. When renaming/adding fields in `TaskStartRequest`, update `TaskController` setters too.

### TaskService (GPS Simulation)

`TaskService` is a singleton Spring bean that manages **one task at a time** using an in-memory `ScheduledExecutorService`. It walks through a list of route points, calling `ExternalRescueApiService.reportLocation()` at each configured interval. State: `idle → running ↔ paused → stopped/completed`. All state is lost on restart.

### RescueCase Status Codes

`caseStatus` values from the external platform:
- `10` = 已派单 (dispatched, awaiting rescue)
- `20` = 已签收 (signed by supplier)
- `30` = 已调度技师 (technician dispatched)
- `40` = 技师已签收 (technician signed)
- `50` = 技师已到达 (technician arrived)
- `60` = 技师已开始 (technician started work)
- `70` = 已完成 (completed)

### Auth Flow
1. `POST /api/auth/login` → returns JWT token
2. Token stored in `localStorage` and Pinia `authStore`
3. All subsequent requests attach token via axios request interceptor
4. 401 response → `authStore.logout()` + redirect to `/login`

### Two-Token Pattern (Frontend)

`TaskView.vue` manages two separate tokens stored in `localStorage`:
- **SOS Token** (`X-Sos-Token`): used for querying order details from the external platform
- **ESB Token** (`X-Esb-Token`): used for technician lifecycle actions (sign/arrive/start/complete) AND GPS location uploads (passed as `esbToken` in task start params, stored in `TaskService`, forwarded to `uploadAppCurPosition`)

These are passed as custom headers and forwarded by the backend to the external SOS API.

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
