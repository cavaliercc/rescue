# 订单类页面：多订单发起 / 一体化事故订单 / 多任务预派单

> 从 CLAUDE.md 拆出（2026-12-03），内容原样保留；CLAUDE.md 里只留要点和索引。

## 多订单发起 (MultiOrderView, `/order-multi`)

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
   **事故单**（救援类型 = 事故，`rescueType=0`）：平台必填事故案件号，否则回「事故必填事故案件号，accidentNo」——
   `bodyOf` 给每单随机一个 `accidentNo`（`utils/mock.ts randomAccidentNo`：`C0211` + 4 位 + 年份 + 6 位，与一体化事故订单页的报案号同格式；
   AI助手建单走 `OrderMock.randomAccidentNo`，同一算法）。2026-12-03 起，之前事故单在这页和 AI助手里都建不出来。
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

## 一体化事故订单发起（ClaimOrderView `/order-claim`）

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

## 多任务预派单（MultiPreDispatchView `/order-predispatch`）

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
