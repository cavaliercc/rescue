# 后端接口一览

> 从 CLAUDE.md 拆出（2026-12-22）。新增 / 改接口时同步更新这张表。

Auth 一列是服务端实际的校验：除标 No 的三个，都要带本系统登录拿到的 JWT（`Authorization: Bearer …`），否则 401。
放行名单在 `SecurityConfig`，`SecurityConfigTest` 会逐个接口核对。
「见『xxx』」指同目录下的文档：「手动令牌」→ `external-api.md`；「模拟报备」「平台报备配置」→ `report.md`；
「一体化事故订单发起」「多任务预派单」→ `orders.md`；「供应商车辆管理」→ `vehicle.md`；「H5 模拟」→ `task-simulation.md`；「自然语言控制」→ `agent.md`。

| Method | Path | Auth | Description |
|--------|------|------|-------------|
| POST | `/api/auth/login` | No | Login, returns JWT. Failures are HTTP 200 with body `code`: 401 wrong credentials, 429 locked (5 failures per account + IP → 5 min, in memory, `LoginAttempts`) |
| POST | `/api/auth/password` | **JWT** | 改自己的密码（`oldPassword` / `newPassword`，至少 8 位）；旧令牌全部作废，返回新令牌；输错次数和登录一起计 |
| GET | `/api/cases` | **JWT** | List rescue cases (paginated, keyword search) |
| GET | `/api/cases/{caseId}` | **JWT** | Case detail |
| POST | `/api/cases/{caseId}/agent-assign` | **JWT** | Agent assigns the order to a rescue company (`?rescueOrgId=`) |
| POST | `/api/cases/{caseId}/dispatch` | **JWT** | Dispatch technician (→ external supplierDispatch) |
| POST | `/api/cases/{caseId}/technician/sign` | **JWT** | Technician sign (→ jisSign) |
| POST | `/api/cases/{caseId}/technician/arrive` | **JWT** | Technician arrive (→ jisArrive) |
| POST | `/api/cases/{caseId}/technician/start` | **JWT** | Technician start (→ jisStart) |
| POST | `/api/cases/{caseId}/technician/complete` | **JWT** | Technician complete (→ jisComplete) |
| POST | `/api/callback/order` | No | Inbound webhook from external SOS platform |
| GET | `/api/external/order/{caseId}` | **JWT** | Proxy query to external SOS with the cached operator token |
| POST | `/api/external/order/create` | **JWT** | Proxy create order to external SOS (`addOrderForDidi`; auto-supplies cached ESB token, `X-Esb-Token` optional) |
| GET | `/api/external/ping` | **JWT** | Connectivity check to external SOS base URL |
| POST | `/api/external/auth/login` \| `/refresh` | **JWT** | Server-side operator auto-login; returns/caches ESB token |
| POST | `/api/external/auth/app-login` | **JWT** | Technician App login (`?tech=hu\|chen`) |
| GET/POST/DELETE | `/api/external/auth/manual-token` (+ `POST /verify?role=`) | **JWT** | 手动填写的 esb-token（`role=operator\|supplier`），见「手动令牌」 |
| POST | `/api/task/start` | **JWT** | Start a GPS simulation task; returns `taskId` |
| POST | `/api/task/pause` \| `/resume` \| `/stop` | **JWT** | Control a task (`?taskId=` query param, accepts workId) |
| GET | `/api/task/status` | **JWT** | One task's state (`?taskId=`, accepts workId) |
| GET | `/api/task/status/all` | **JWT** | State of all active tasks |
| GET | `/api/task/logs` | **JWT** | Report history for a task (paginated) |
| GET | `/api/routes/list` | **JWT** | List saved routes（「历史路线」，`saved_route` 表，所有账号共用，新的在前） |
| POST | `/api/routes/save` | **JWT** | Save route |
| DELETE | `/api/routes/{routeId}` | **JWT** | Delete route |
| GET/POST/DELETE | `/api/report/config` `/categories` `/scenes` `/scenes/match` `/config/reset` `/customers` `/simulate` `/records` `/records/{id}` `/records/{id}/handle` | **JWT** | 报备场景配置、客户名录代理、模拟报备记录（见「模拟报备」） |
| GET/POST/DELETE | `/api/external/report-cfg/category/*` `/scene/tree` `/detail/*` `/dict` `/app/categories` | **JWT** | 平台报备配置代理（分类/场景/客户分支，见「平台报备配置」） |
| GET/POST | `/api/external/claim/ping` `/allot-order` | **JWT** | 一体化事故订单：转发到内网 `openApi/claim/allotOrder`（见「一体化事故订单发起」） |
| POST/GET | `/api/external/order/query` `/order/by-key` `/order/sample-image` `/rms/task-list/{caseId}` `/oms/acct/list` `/caseFile/autoUpload` `/caseFile/uploadImage` | **JWT** | 其余订单/任务/照片代理（`ExternalOrderController`，经 `ExternalCaller` 自动补坐席 token） |
| GET / PUT | `/api/multi-order/{page}` | **JWT** | 多订单发起（`page=order`）/ 多任务预派单（`predispatch`）的待发列表 + 后台进度（`?since=rev`）；存列表带 `rev`，回 `conflict=true` 表示别处改过、没存 |
| POST | `/api/multi-order/{page}/send` `/{page}/stop` `/{page}/simulate` | **JWT** | 后台发单、停止发单、批量模拟（见 orders.md「多订单发起」） |
| POST | `/api/multi-order/predispatch/accept/plan` `/accept` `/accept/stop` | **JWT** | 多任务预派单：查名单和能派的技师、后台接单、停止（见 orders.md「多任务预派单」） |
| GET | `/api/multi-order/techs` | **JWT** | 能选来跑批量模拟的技师 |
| GET | `/api/report-runs` `/{id}` `/{id}/file` | **JWT** | 报备用例批量（`?kind=cases`）/ 新增报备（`add`）最近 10 次运行；一次的内容（`?since=rev` 只回变过的来源）；上传的原表（base64） |
| POST | `/api/report-runs/cases` `/add` | **JWT** | 存一张用例表，等着开始；新增报备，立刻开始 |
| POST | `/api/report-runs/{id}/start` `/{id}/stop` `/{id}/cancel-orders` | **JWT** | 开始 / 继续（`retryFailed` 连建单失败的一起重试）、停止、在平台上取消这一次的测试单（见 report.md） |
| GET/POST | `/api/external/vehicle/**` | **JWT** | 供应商车辆管理代理（见「供应商车辆管理」） |
| POST/GET | `/api/external/h5/gen-link` `/offline-dispatch` `/send-code` `/order-info/{h5Id}` | **JWT** | H5 模拟的坐席侧准备代理（见「H5 模拟」） |
| GET | `/api/health` | No | Health check (returns `{status:UP}`; there is no `/actuator/*`) |
| POST | `/api/agent/chat` | **JWT** | 自然语言控制：一轮对话（见「自然语言控制」） |
| POST | `/api/agent/chat/stream` | **JWT** | 同上，SSE 推送进度（阶段 / 工具开始 / 工具结束），最后一条是整轮回复 |
| GET | `/api/agent/config` | **JWT** | 大模型是否已配置 + 工具清单 |
| GET | `/api/agent/notices` | **JWT** | 后台结算 / 批量模拟 / 多订单发完的提醒（`?after=` 毫秒；页面每 30 s 拉，见 agent.md「后台提醒」） |
| GET / POST | `/api/agent/actions` `/actions/{id}/confirm` `/actions/{id}/cancel` | **JWT** | 待确认操作（`Proposal`）列表、确认执行、取消 |
| POST | `/api/agent/notify/test` | **JWT** | 往群机器人发一条测试通知，没配置 / 对方拒收回原因 |
| GET / POST / DELETE | `/api/agent/conversations` `/conversations/{id}` | **JWT** | 历史对话（按登录账号）；保存带 `rev`，回 `conflict=true` 表示别处改过、没存 |
| GET / POST / DELETE | `/api/agent/templates` `/templates/{id}` | **JWT** | 常用指令（每人自己的），写操作回整份列表 |
| GET / POST | `/api/agent/batches/{id}` `/batches/{id}/stop` | **JWT** | 批量模拟进度、中止 |
