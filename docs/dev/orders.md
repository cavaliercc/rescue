# 订单类页面：多订单发起 / 一体化事故订单 / 多任务预派单

> CLAUDE.md 里只留要点和索引。

## 多订单发起 (MultiOrderView, `/order-multi`)

按 地市 + 条数 + 里程 一次造一批订单 → 提交到平台 → 批量模拟。2026-12-23 起**列表存在服务器上，提交和模拟都在后台跑**：
刷新、关页面、换设备、后端重启都不影响（之前全在浏览器里跑，刷新就断、列表也没了）。只有「生成」还在浏览器里做（要连着调高德），边生成边存。

| 在哪 | 做什么 |
|---|---|
| `views/order/MultiOrderView.vue` | 页面：条件、列表（桌面表格 / 手机卡片）、按钮、进度条 |
| `composables/useOrderGenerator.ts` | 条件表单 + 造一行（`buildRow`）+ 建单请求体（`bodyOf`） |
| `composables/useMultiOrderList.ts` | 列表和服务器同步：攒 0.8 s 存一次、按版本防覆盖、后台有活时轮询 |
| `components/order/BatchSimDialog.vue` + `composables/useReportOptions.ts` | 批量模拟弹窗（技师 / 路线 / 报备） |
| 后端 `com.rescue.multiorder` | `MultiOrderController`（`/api/multi-order`）→ `MultiOrderService`（发单）→ `MultiOrderStore`（表 `multi_order_list`，启动时建） |
| 后端 `BatchSimulation.startFromPage` | 批量模拟，和 AI助手 `simulate_orders` 同一套引擎 |

### 生成（浏览器）

1. **救援地址**：选定地市中心 `撒点半径`（默认 10 km）内随机一点 → 逆地理拿真实地址和 `adcode`（= `rescueCountyCode`），最多换 4 个点。
2. **目的地**：目标里程 = `里程` × (1 ± `里程浮动`)，`utils/amap.ts pickDestination` 按驾车路线校正到 ±15%；显示的是驾车里程。
   路线算出来是 0 km 的点不要（起终点贴到同一个路口，模拟必然「路线太短」）。救援项目不在 `CATEGORIES_NEED_DEST`（搭电、换胎、送油…）时目的地开关自动关，
   这种单平台上就没有目的地，模拟时后端随机一个终点（只用来生成轨迹，不回传平台）。
3. **车主**：默认每单随机车牌 / 姓名 / 手机（`utils/mock.ts`），关掉就用填的。**事故单**（`rescueType=0`）平台必填 `accidentNo`，`bodyOf` 给每单随机一个，
   与 AI助手的 `OrderMock.randomAccidentNo` 同一格式。

- 高德按账号限并发：前后端调高德都**排队发（间隔 200 ms），撞上 `…QPS_HAS_EXCEEDED_THE_LIMIT` 等一下再试**（`utils/amap.ts restGet`、`AmapService.get`，同一个 key）。
  之前几位技师同时开跑会一起规划路线，撞上限的那单直接失败。连续 3 单没生成出来就停。
- 条件跟着行走（`row.cond`）：改了条件，没提交的行跟着改（项目、来源、备注…），地址和目的地要「重新生成」才变。条件存 `localStorage.multiOrderCond`
  （地市连名字和中心点一起存；`caseFromOrgId` 模拟报备配置页的「随机规则」弹窗也在读）。

### 待发列表（服务器）

`GET /api/multi-order/{page}?since=rev`（`page` = `order` / `predispatch`，每个登录用户各一份）→ `{rev, rows?, job?, sim, simBatch?, otherBatch?}`；行没变就不带 `rows`。

- 行上后端只认 `key / status / caseId / message` 和自己写的 `sentAt`（提交时间），其余字段原样存取。`status`：`pending` 待提交、`sending` 提交中、`ok` 已建成、`fail` 失败。最多 500 行。
- `PUT /{page}` `{rev, rows}`：版本对不上回 `conflict:true` + 最新内容、不写；页面换成最新的并提示「在别的页面改过」。后台发单时不能改列表。
- **添加已有订单**：填订单号，`order/query` 查到的加成 `imported` 行（不参与提交）；没查到的留在输入框里。

### 后台发单（`MultiOrderService`）

`POST /{page}/send` `{rev, rows, bodies{key→建单请求体}, intervalMs}`，一单一单发：

- **先把行记成 `sending` 落库，再调平台**。平台没给结果（`createOrder` 回 `NO_ANSWER` = 504：读超时、5xx、空响应）或后端在这时重启，就**按来源 + 车牌（再比手机、地址）去
  `queryOrderManage` 找**（3 / 8 / 15 s 各找一次，排除已知单号）：找到就认回单号，没找到才标「可以重新提交」；车牌手机对得上、
  地址不一样（平台可能改写）的让人核对，不替人下结论。平台订单删不掉，不能盲目重发。这一段在 `OrderSubmitter`，报备用例批量 / 新增报备也用它。
- `createOrder` 回 `NOT_SENT` = 503 表示**单没发出去**（没连上、连接超时、4xx 没受理），重发没有风险；平台明确拒绝这一单的仍是 500。
- 平台整个没反应 → 剩下的不发；连续 3 单同样的失败 → 停，原因写在 `job.message`。令牌失效会重登一次。
- `POST /{page}/stop`：手上这一单发完就停。后端重启后没发完的接着发（`resumeSending`）。
- 做完记一条操作记录（工具名 `multi_order_send`，「多订单发起 N 单（后台发单）」），不在这个页面时右上角提醒，点了回这个页面。

### 批量模拟

`POST /{page}/simulate` `{caseIds, techs, rescueOrgId, speedKmh, intervalSeconds, randomDestKm, autoTechnicianFlow, uploadPhotos, options}` → `BatchSimulation.startFromPage`，最多 200 单，立刻返回，后台先逐单检查（4 单一起查）、再分技师、开跑。`GET /techs` 是能选的技师（App 账号 / 客服代点、是否被占）。

- 技师怎么分、怎么排队、重启后怎么接着跑：和 AI助手一样，见 agent.md 的 `simulate_orders`。**同一时间只能跑一批**，AI助手或另一个页面占着时本页会写明是谁。
- 和 AI助手不同的地方：**一单不行只记那一单失败**，其余照跑（AI助手是整批不出确认卡）；每单可以带页面上的选项 `SimOptions`（调度项目、车辆、预计到达、公司名、报备…）；
  **别家已签收 / 已调度的单默认不动**、记失败，打开「别家已签收的单 → 收回来再派」才收回（对方的救援任务会取消）。
- 后端重启那一刻正在派单的那一单不自动重做（怕派两次），提示「再点一次「模拟」就会接着跑」；失败 / 跳过的单都可以再勾选重跑。
- **两种身份别混**：派单 / 调度用坐席 token，签收 / 到达 / 开始 / 完成用该技师自己的 App token（或客服代点），由后端按技师配好，页面不再选令牌。
- 旧页面里有、现在没有的：「坐席 + 手填技师ID」、启动间隔、页面自己的 ESB Token（单任务模拟页仍可手填技师）。

测试：`MultiOrderServiceTest`、`OrderSubmitterTest`、`BatchFromPageTest`、`ExternalOrderControllerCreateTest`。2026-12-23 用假平台 + 临时后端 + 浏览器实测：发单途中 `kill -9` 后端，6 单不多不少；
提交后立刻关页面照样发完；模拟途中 `kill -9` 后接着跑完，每单只调度一次；两个页面同时改不互相覆盖。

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
按组件缓存，同一组件挂两个路由会共用实例），列表是单独一份（`page=predispatch`）：建单 / 添加已有订单照旧，「模拟进度」列换成「预派单」，
「模拟」按钮换成「预派单」→ `components/order/PreDispatchDialog.vue`。弹窗只管选（按公司统一选，再单独改），**接单在后台做**，关页面、换设备、后端重启都接着报。

平台建单后**自动把订单预派给若干家救援公司**（实测 1069 南京单一次预派 9 家，各有 10 分钟接单窗口），
名单从 `rms/searchRescuePreAssignInfo` 查；各家调度在截止前**接单**：`rms/modifyRescuePreAssignInfo`
（`caseId` / `jisId` / `vehId` / `maybeArriveMinutes`），可派的技师 + 车取 `oms/monitorCenter/supplier`
里 `vehStatus=1` 且绑了技师的车（与平台接单页一致），预计到达时长是字典 `MAYBE_ARRIVE_TIMELEN`（15/30/45/60，70=超过60分钟）。
平台接口都在 `service/PreDispatchService`（AI助手派单、异常处理也用它的 `callAsSupplier`）。

- **接单只认被预派公司自己的调度账号**（入参里没有公司，公司由 token 决定）：坐席回「您无权操作此订单」；
  每家只能接一次，再报回「已有调度员接单，不可重复接单」（2026-10-22 实测）。截止时间过了平台仍收。
- 调度账号 = `supplier-auth` 那个报备账号 + `EXTERNAL_RESCUE_SUPPLIER_ACCOUNTS`（`.env`，`账号:密码;账号:密码`），
  **不用写机构编号**：登录返回的 `user.acctOrg.id` 就是所属公司。没账号的公司在对话框里只能看（默认隐藏）。
- **以名单为准**：不管平台怎么回，报完都再查一次名单，这家的 `jisId` 是选的那位才算接上。所以没收到回答但其实接上了的不会误报失败；
  平台回成功而名单里没有的算没接上。

### 后台接单（`com.rescue.multiorder.PreAcceptService`，表 `pre_accept_run`，每人一行，启动时建）

| 接口 | 做什么 |
|---|---|
| `POST /api/multi-order/predispatch/accept/plan` `{caseIds}` | 弹窗要的：`entries`（一单 × 一家）、各家能派的 `vehicles`、`arriveOptions`、`accounts`、没查到的写在 `notes`。4 单一起查，最多等 1 分钟（没查到的写进提示）；平台上已经接过的顺手记下来 |
| `POST …/accept` `{entries, intervalMs}` | 开始接，立刻返回；只接列表里有的单，一次最多 1000 条，上一次没做完不能再开 |
| `POST …/accept/stop` | 手上这一条报完就停 |
| `GET /api/multi-order/predispatch` | 多带 `accept`（进度，和发单的 `job` 一样的字段）和 `pre`（订单号 → 各公司最近一次的结果） |

- 每条先记成 `sending` 落库再报。没收到回答、重启前正在报的，直接再报一次就行：平台每家只收一次，又以名单为准，不会重复。
- 连续 3 条都没报上去（连不上平台、那家账号登不上）就停，原因写在 `accept.message`；平台明确拒绝的只算那一条，接着报下一条。
- `state`：`todo` 没报过 / `queued` / `sending` / `ok` / `fail` / `left`（停了没轮到）。没接上的再打开弹窗会带着上次的原因，可以重来。
- 做完记一条操作记录（工具名 `pre_accept`，「多任务预派单 N 条（后台接单）」），不在这个页面时右上角提醒。
- 弹窗里一条只显示文字，点「改」才出下拉框：每条都放两个 `el-select` 的话，150 单浏览器要卡 11 s。

测试：`PreAcceptServiceTest`、`PreDispatchServiceTest`。2026-12-23 用假平台 + 临时后端 + 浏览器实测：接单途中 `kill -9` 后端，10 条不多不少；关掉页面照样做完；丢了回答的按名单认回来。
