# 后端接口一览

> 从 CLAUDE.md 拆出（2026-12-22）。新增 / 改接口时同步更新这张表。

Auth 一列是服务端实际的校验：只有 `/api/agent/**` 需要 JWT，其余都是开放的。
「见『xxx』」指同目录下的文档：「手动令牌」→ `external-api.md`；「模拟报备」「平台报备配置」→ `report.md`；
「一体化事故订单发起」「多任务预派单」→ `orders.md`；「供应商车辆管理」→ `vehicle.md`；「H5 模拟」→ `task-simulation.md`；「自然语言控制」→ `agent.md`。

| Method | Path | Auth | Description |
|--------|------|------|-------------|
| POST | `/api/auth/login` | No | Login, returns JWT. Failures are HTTP 200 with body `code`: 401 wrong credentials, 429 locked (5 failures per account + IP → 5 min, in memory, `LoginAttempts`) |
| GET | `/api/cases` | No | List rescue cases (paginated, keyword search) |
| GET | `/api/cases/{caseId}` | No | Case detail |
| POST | `/api/cases/{caseId}/agent-assign` | No | Agent assigns the order to a rescue company (`?rescueOrgId=`) |
| POST | `/api/cases/{caseId}/dispatch` | No | Dispatch technician (→ external supplierDispatch) |
| POST | `/api/cases/{caseId}/technician/sign` | No | Technician sign (→ jisSign) |
| POST | `/api/cases/{caseId}/technician/arrive` | No | Technician arrive (→ jisArrive) |
| POST | `/api/cases/{caseId}/technician/start` | No | Technician start (→ jisStart) |
| POST | `/api/cases/{caseId}/technician/complete` | No | Technician complete (→ jisComplete) |
| POST | `/api/callback/order` | No | Inbound webhook from external SOS platform |
| GET | `/api/external/order/{caseId}` | No | Proxy query to external SOS (passes `X-Sos-Token` → `esb-token` header) |
| POST | `/api/external/order/create` | No | Proxy create order to external SOS (`addOrderForDidi`; auto-supplies cached ESB token, `X-Esb-Token` optional) |
| GET | `/api/external/ping` | No | Connectivity check to external SOS base URL |
| POST | `/api/external/auth/login` \| `/refresh` | No | Server-side operator auto-login; returns/caches ESB token |
| POST | `/api/external/auth/app-login` | No | Technician App login (`?tech=hu\|chen`) |
| GET/POST/DELETE | `/api/external/auth/manual-token` (+ `POST /verify?role=`) | No | 手动填写的 esb-token（`role=operator\|supplier`），见「手动令牌」 |
| POST | `/api/task/start` | No | Start a GPS simulation task; returns `taskId` |
| POST | `/api/task/pause` \| `/resume` \| `/stop` | No | Control a task (`?taskId=` query param, accepts workId) |
| GET | `/api/task/status` | No | One task's state (`?taskId=`, accepts workId) |
| GET | `/api/task/status/all` | No | State of all active tasks |
| GET | `/api/task/logs` | No | Report history for a task (paginated) |
| GET | `/api/routes/list` | No | List saved routes (in-memory) |
| POST | `/api/routes/save` | No | Save route |
| DELETE | `/api/routes/{routeId}` | No | Delete route |
| GET/POST/DELETE | `/api/report/config` `/categories` `/scenes` `/scenes/match` `/config/reset` `/customers` `/simulate` `/platform-submit` `/records` `/records/{id}` `/records/{id}/handle` | No | 报备场景配置、客户名录代理、模拟报备记录（见「模拟报备」） |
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
| POST | `/api/agent/notify/test` | **JWT** | 往群机器人发一条测试通知，没配置 / 对方拒收回原因 |
| GET / POST / DELETE | `/api/agent/conversations` `/conversations/{id}` | **JWT** | 历史对话（按登录账号）；保存带 `rev`，回 `conflict=true` 表示别处改过、没存 |
| GET / POST / DELETE | `/api/agent/templates` `/templates/{id}` | **JWT** | 常用指令（每人自己的），写操作回整份列表 |
| GET / POST | `/api/agent/batches/{id}` `/batches/{id}/stop` | **JWT** | 批量模拟进度、中止 |
