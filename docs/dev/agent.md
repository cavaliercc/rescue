# 自然语言控制 / AI助手（AgentChatView `/agent` + `com.rescue.agent`）

> 从 CLAUDE.md 拆出（2026-12-03），内容原样保留；CLAUDE.md 里只留要点和索引。

## 自然语言控制（AgentChatView `/agent` + `com.rescue.agent`）

用 OpenAI 兼容协议的 chat.completions（`tools` / function calling，非流式）驱动本系统。工具是**意图级**的——
不要把一百来个原始接口逐个暴露成工具（流程规则如 `<10` 才派单、`<22` 才调度、`realRescueCategory` 必须是原项目、
技师步骤必须用该技师的 App token，只靠工具描述模型迟早会串错，而平台订单删不掉）。写操作一律**先预检、用户确认后才执行**。
「模拟报备」（本地规则引擎）不在 AI助手里做，报备只走平台真实提交。

- **配置**：`agent.llm.*` ← `.env` 的 `LLM_BASE_URL`（形如 `https://host/v1`，后端拼 `/chat/completions`）、`LLM_API_KEY`、
  `LLM_MODEL`，可选 `LLM_TIMEOUT_SECONDS`（单次读超时，默认 60）、`LLM_USE_PROXY`（默认 false：`HTTP_PROXY_*` 是给 SOS 平台的）、
  `AGENT_MAX_ROUNDS`（默认 8）。没配时 `/config` 回 `configured:false` + 缺哪几个，页面顶部提示。
- **请求体要缓冲**：`LlmClient` 用 `BufferingClientHttpRequestFactory` 包一层，请求带 `Content-Length`——Spring 6.1 的
  `SimpleClientHttpRequestFactory` 默认分块发送，有的兼容服务 / 网关读不了分块请求体（端到端测试时踩到过）。
- **历史对话**（`AgentConversations`，表 `agent_conversation`，2026-12-22 起）：页面把整段对话存到服务器，「历史对话」抽屉里打开 / 删除，「新对话」取代原来的「清空对话」（旧的还在）。
  前端逻辑在 `utils/agentConversation.ts`：localStorage 是本浏览器的底稿，停手 1 秒后存服务器，存不上 30 秒后重试。
  - 不做「一个账号自动同步同一份」：线上大家共用 `admin`，会串。同一账号的人互相看得到历史对话。
  - 靠 `rev` 防覆盖：同一对话在两处改，后存的那份另存成新对话。每人最多留 100 个（删最久没动的），每个最多 60 条、约 800 KB（nginx 请求体上限 1 MB）。
  - 存下来时还在「执行中」的操作，再打开显示「结果未知，见操作记录」（以前标成「执行失败」，容易让人重做一遍）。
- **没做按场景加载工具**：2026-12-22 实测每次约 18770 token 的提示词有 18688 命中缓存、单次中位 1.9 s、评测 98 / 98；按场景换工具表会打掉缓存，还可能漏工具。
- **会话无状态**：前端（`localStorage.agentChat`）每次把 user/assistant 文本历史整段带上来；后端 `AgentService.sanitize`
  只收这两种角色的纯文本（丢掉 system 等）、最多 20 条、最后一条必须是 user。工具调用的中间消息只活在这一轮里，
  执行过的工具以 `steps`（名字 / 参数 / 成败 / 结果预览 / 耗时）回给页面折叠展示。单个工具结果喂给模型前截到 8000 字符。
- **工具**（一族一个类：`QueryTools`、`SimulationTools`、`OrderFlowTools` …，由 `RescueAgentTools.all()` 按固定顺序拼起来；直接调现有 controller / service 的 Java 方法，坐席 token 自动补齐与页面一致）：
  只读 `platform_status` `query_order`（订单详情 + 救援任务）`find_orders_by_key` `list_orders`（每行只留 14 个字段）
  `task_status` `task_logs` `list_customers` `list_platform_report_scenes` `list_report_records`；
  `batch_status` `action_history` `tech_busy` `list_duty_records` `list_abnormals` `check_order` `xpeng_check` `xpeng_run_status`；写 `create_orders` `simulate_order` `simulate_orders` `resume_order` `h5_prepare` `h5_start` `dispatch_order` `cancel_task` `empty_run` `retract_order` `supplier_return` `cancel_order` `submit_report` `task_control`（pause/resume/stop）
  `audit_order` `settle_order` `settle_orders` `query_cost` `return_cost` `skip_cost` `add_duty_record` `respond_order` `update_rescue_category` `arrive_order` `update_book_time` `add_rescue_case` `reorder_case` `update_address`（见下面「订单运营类工具」） `urge_order` `evaluate_order`（见下面「客户催单 / 客户评价」）
  `xpeng_create` `xpeng_update` `xpeng_cancel` `xpeng_urge` `xpeng_run_cases` `xpeng_run_stop`（见下面「小鹏多项目拆单」）。结果先 `compact` 去空字段。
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
  一轮最多自动执行 `MAX_AUTO_ACTIONS`=12 个，多出来的照常等确认；系统提示里另加一段，让模型只在用户明确要求时才调写工具。
  **同一轮里工具 + 参数完全相同的写操作只自动执行第一次**（参数按 JSON 键排序归一化比），重复的那次不执行，只留一张标「【重复】」的
  待确认卡，告诉模型 `duplicate_not_executed`。起因：2026-12-07「新建一单」模型一次回复里调了两遍 `xpeng_create`，免确认下两遍都执行，
  每遍又拆成 2 张，多下了 2 张单。确实要两次一样的操作，点那张重复卡的确认即可。
  （原来是 3：「建 3 单并派单」是 4 个写操作，第 4 个变成确认卡没人看见、10 分钟后过期，2026-11-30 ~ 12-02 线上 9 次派单过期全是这个，
  其中 5 次用户事后又手动让它派了一遍。12 = 一次最多建 10 单 + 建单本身 + 余量。）
  **始终要人点确认的**（2026-12-22 起，`AgentService.ALWAYS_CONFIRM` + `alwaysConfirm`）：取消整单（`cancel_order` `cancel_orders` `xpeng_cancel`）和
  核算（`settle_order(s)` `audit_order` `return_cost` `skip_cost`，以及带 `settle` / `settleStopAt` 的 `simulate_orders`）——恢复不了或步骤不回退。
  新加这类工具要把名字加进去。`retract_order` / `supplier_return` / `empty_run` / `cancel_task` 不在内，照常直接执行。
  流式对话在 `agent-sse` 线程里执行写操作，要用 `DelegatingSecurityContextRunnable` 带上登录用户：2026-12-22 前没带，`currentUser()` 是空，
  免确认下的批量模拟 / 后台结算发起人记成空，「跑完提醒」一直没弹过（线上 10 条「后台跑完」记录全是这样；旧记录不补）。
  预检拒绝的照样拒（技师被占、订单已结束…）。2026-11-30 用真实模型 + 假单号任务验证：开着「暂停任务」直接暂停，关着照常出确认卡。
- **`simulate_order`**（`OrderSimulation`，单技师）。`plan()` 只读预检：
  只收 **caseStatus ≤ 22** 的单（25 救援中 / 36 / 38 空驶 / 40 一律拒，自动流程从 jisSign 开始，>22 必然失败）、
  要有救援坐标、该单和该技师都不能已有活跃任务（`TaskService.activeTaskIds`）；**已调度的单只能用派单技师**
  （指定别人就拒）；未调度的单用指定技师，没指定挑第一位空闲的（先 hu / chen，再 1057 别的技师）。
  **技师不限 hu / chen**：`OrderSimulation.candidates()` = hu / chen + `VehicleTasks.bindings()`（1057 绑了车的技师），`tech` 可以是
  key / 姓名（唯一包含也行）/ jisId。没有 App 账号的技师（`Tech.app()==false`，key=jisId）任务走 `KEFU` 通道、由客服账号代点，确认卡会写；
  已调度给非 hu/chen 的单也照此跑。没点名技师、默认那位在平台上被别的单占着时，`SimulationTools.swapBusyTech` 自动换一位本地和平台都空着的
  （路线不重算，确认卡第一条 ⚠ 写明换人）。`resume_order` / `tech_busy` / `simulate_orders(techs)` 同样认这些技师；批量不点名时用 1057 所有绑了车、本系统手上没任务的技师（见下）。
  车辆默认按 `preDispatch.vehicles`（供应商账号查监控中心）找技师绑定的在线车，`AGENT_VEH_ID` 可固定。
  **别的救援公司的 App 技师**（2026-12-07 接入）：`.env` 的 `EXTERNAL_RESCUE_APP_TECHS=账号,appUUID,deviceToken[,密码];…`
  （现配 1035 菜鸟救援 达达 `dd@1035` / 黄万 `diaodu@1035`，1030 三盟 测试技师 `jishiceshi@1030` / ddd `dd@1030`）。
  启动时并进 `OrderSimulation.TECHS`，key = 账号小写；密码不填用坐席默认密码 `EXTERNAL_RESCUE_PASSWORD`，登录时现取
  `openApi/getPublicKey` 做 SM2 加密（App 登录认网页公钥加密的密码，实测）。所属公司取登录结果的 `user.acctOrg`。
  点名他们（姓名 / 账号 / jisId）时 `check()` 把 `rescueOrgId` 换成他的公司：派单 / 改派到那家、调度给他、用他自己的 App 账号签收，
  GPS 任务的公司名也用那家；`rescueOrgId` 填了别家直接拒。**不点名**时只从 1057 挑（`candidatesFor(orgId)`），批量轮转、自动换人同理，
  别家技师只在点名时用。已调度给他们的单续跑 / 模拟会按 jisId 认回 App 技师。每位技师要有自己固定的设备标识，换了会挤掉在跑任务的会话。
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
- **大模型调用失败重试**（`LlmClient`，2026-12-22 起）：超时 / 连不上 / 408 / 429 / 5xx / 响应残缺自动再试一次（等 1.5 s，听 `Retry-After`，超过 10 s 就不等直接报），
  400 / 401 / 403 / 404 不重试。工具要拿到完整回复才执行，所以重试不会重复动平台。单次超时从 120 s 降到 60 s，两次加起来不超过页面的 240 s。
  页面显示「大模型没响应，正在重试…」。每次调用记一行日志 `[agent] llm model= took= attempt= promptTokens= cachedTokens= completionTokens=`。
  - **中途失败不丢结果**：前面几轮已经有写操作（免确认已执行 / 已出确认卡）时，`AgentService` 不再整轮报错，而是照常返回这些操作 + 「大模型中途出错」说明。
    以前只显示一句失败、单号全丢，用户再发一遍就重复建单。只查过东西、没有写操作的照旧报错。
- **常用指令**（`AgentTemplates`，表 `agent_template`，2026-12-22 起）：每个登录用户自己的，最多 30 条、每条 500 字；`send=true` 点一下直接发，
  `false` 只填进输入框。输入框上方一排按钮；自己发过的每句话下面有「再发一次」「存为常用」。带 13 位订单号的默认存成只填不发。
- **技师被平台禁止接单**（2026-12-22 起）：调度时平台回「该技师因违规被禁止接单」→ `OrderSimulation.TechBannedException`，记进内存 2 小时
  （禁令何时解除查不到），这段时间自动挑人（单单 / 批量 / 换忙技师）都跳过他。这时订单停在「已派单」，换人重新预检后直接调度即可。
  - `simulate_order` **没点名**：`runSwapping` 自动换同公司下一位空闲的（最多换 4 次），确认卡上写明会换；**点名了**不擅自换，报错里列同公司空闲的人
    （线上 2 次都是点名黄万，12-14 那次用户随后自己换成同公司的达达）。
  - 批量：只在这批的技师里换，要同公司、没被批外的单占着，挑剩余单数最少的；停在中途时不会给一位技师叠第二单。每位技师一把锁（`techLocks`），
    换过去的单和他自己队列里的单不会同时跑。`dispatch_order` 只记不换（技师总是点名的）。`xpeng_run_cases` 没接换人。
- **`list_orders` 按状态筛选 / 计数**（`OrderList`）：用平台的状态区间查（见 external-api.md「订单列表」）。带 `statuses` / `countOnly` 时每个状态各查一次总数，
  回 `total` / `matched` / `byStatus`（三个月约 1 秒，没有单数上限）；要的状态在状态码上挨着就并成一段查，不挨着的分段查了按报案时间合并。都不带就只取那一页。
  状态码不在 `STATUSES` 里直接拒绝；平台冒出新状态时，`byStatus` 里会多一行「其他状态」。
- **建完接着做 `create_orders.then`**（`CreateThen`，2026-12-22 起）：`dispatch` 派单 / `simulate` 启动模拟，和建单合成一张确认卡
  （起因：操作记录里最多的就是「建 N 单 → 派单」「建 2 单 → 批量模拟」）。配套参数 `company` `technicians` `maxRouteKm` `stopAfter`，没填 `then` 却填了它们就拒绝。
  后一步直接调现成的 `dispatch_order`（多单一次）/ `simulate_order`（建成 1 单）/ `simulate_orders`（≥2 单）的 handler，规则不变；
  没有单号没法预检，所以建单前只查公司名、技师名、有没有批量在跑。**后一步失败不抛异常**（订单已建、删不掉）：操作记录仍是 done，
  `followed=false`，原因写在 `done` 里。结果顶层带 `taskId` / `batchId`，页面照常挂进度卡。建单的 `done` 原样保留（`cancel_orders` 靠「订单号 xxx」找单）。
  报备、结算、车速、H5 这些 `then` 里没有，要用就还是分两步。
- **`create_orders`**（`OrderCreation`）= 多订单发起 `buildRow` + `bodyOf` 的服务端版。`plan()` 不碰平台：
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
- **只跑前 N 公里 `maxRouteKm`**（`simulate_order` / `simulate_orders` / `h5_start` 参数，0.5~100，不传 = 全程）：
  有目的地的单在 `previewRoute` 里先 `AmapService.truncate` 把高德路线截到前 N km 再重采样，技师流程（签收 0% / 到达 25% / 开始 50% / 完成走完）
  按点数比例压在这段里走完，完工轨迹里程按实际上报点算；**平台上的目的地不改**，确认卡写「驾车 3.0 km（全程 16.0 km，只跑前 3.0 km，轨迹停在半路…）」。
  没目的地的单直接拿 N 当随机终点里程（覆盖 `randomDestKm`），路线比 N 长也照样截。批量存进 `agent_batch` 快照，老快照没有这个键按 0。
  系统提示词要求「跑 N 公里」一律用它，不要改用 `randomDestKm` / `update_address`。建单时的「里程 N 公里」是 `create_orders.mileageKm`（默认 5）。
- **上报间隔 `intervalSeconds`**（三个模拟工具都有，5~120）：默认 **10 秒**（原来 30）；前端 单任务 / H5 模拟 / 多订单发起 页也默认 10 秒（H5 页把本地存的旧默认 30 换成 10，别的值保留）。
  路线按「车速 × 间隔」取点，60 km/h 时每 167 m 一个点：同一条路时长不变、点数是原来的 3 倍，平台上的轨迹更顺，
  每点的车辆位置上报（App 通道）也多 3 倍。客服通道不报任何位置。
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
- **`h5_prepare` / `h5_start`**（`OrderH5`，2026-12-05 起）：让技师走「技师 H5 页面」（线下技师，不是 App），即 `/task-h5` 页面那条路的
  服务端版，通道契约见 `task-simulation.md`「H5 模拟」。签收要**真实短信验证码**，所以拆两张确认卡，中间等用户把收到的码发回来：
  - `h5_prepare`（caseId，可选 `phone` 默认 18912979138、`jisName` 默认「H5测试技师」、`rescueOrgId` 默认 1057）：按需派单 →
    `offlineDispatch` 首调 / 改调成线下技师（`executeFlag=3`，已调度的单带原 `taskId` 改调）→ `genH5Link` 拿 h5Id →
    取救援任务号（传照片用，取不到就不传照片）→ `sendVerifyCode` 拿 sno。h5Id / workId / sno 存在**内存**会话里（按 caseId，30 分钟，
    重启即丢）；30 分钟内同一手机号再调只重发验证码。
  - `h5_start`（caseId + `verifyCode` 4~8 位数字，可选 `speedKmh` / `intervalSeconds` / `randomDestKm` / `maxRouteKm` / `uploadPhotos` / `stopAfter`，
    默认值与上下限同 `simulate_order`）：规划路线 → `TaskService` 走 `CHANNEL_H5` 启动（启动时 校验验证码 → 绑设备号 → jisSign），
    之后到达 / 开始 / 完成按 25/50/100% 自动走，照片按 H5 清单分步传。签收没成（验证码错 / 过期）就停掉任务报平台原因，**会话保留**，
    `h5_prepare` 重发后再试；成功后会话清掉。`stopAfter` 不能是 `dispatched`。
  - 订单检查、派单 / 收回、等救援任务、组装启动请求、签收检查、「已启动 / 约 N 分钟」提示都调 `OrderSimulation` 的同一套
    （`startable` / `assign` / `awaitRescueTask` / `baseRequest` / `launch` / `startedNotes`），所以和 `simulate_order` 一样：只做 0~22 的单、
    本系统有运行中任务拒、别家已签收 / 已调度的先收回再派、`realRescueCategory` 一律订单原项目。
  - **不支持续跑**（`resume_order` 拒 H5 通道）：停在中途后只能去 H5 页面手动点，或收回后重新准备。
  - 系统提示词写明：用户说「H5 / 线下技师」走这两步、不用 `simulate_order`；**验证码只能用户给，绝不自己编**。评测用例 `h-*`（6 条）。
  - 还**没在真实平台上走过**（只有 `OrderH5Test` 的 mock 和评测），第一次实跑后在这里补记录。
- **`dispatch_order`**（`OrderDispatch`）：派单 / 改派给救援公司 + 调度给技师，不跑模拟，一张确认卡。平台「人工派单」`rms/agentAssign`
  + 「供应商人工调度」`rms/supplierDispatch`，坐席令牌，`realRescueCategory` 一律订单原项目。公司可给编号或名称（`rescueCompanyList` 模糊查，
  多家就列候选）；不给时未派单的派给 1057、已派单的保持原公司。**平台建单后常自动派给别家**（2611302700016 被自动派到 1030 三盟），
  此时给了别的公司就是改派（status 10 才行，≥20 已被签收拒）。已调度（22）的单再给一位技师就是**换技师**：先撤回当前救援任务
  （`OrderClosing` 的 taskCancel，技师到达即任务状态 ≥32 后不行）、订单回到 20，再调度新技师；调度后不能改派公司。技师按那家公司监控中心里
  **在线且绑了技师的车**按姓名匹配（`PreDispatchService.vehicles`，要那家的调度账号），车一起带上——1057 除了胡伟 / 陈还有
  技师王 / 岳京礼 / 张林林；他们之后也能 `simulate_order`（没有 App 账号，客服代点，确认卡会说明）。
  接了自己系统的救援公司（如 2114 重庆同协）派单时平台要先调对方接口，对方不通时 `agentAssign` 回
  「[-1] 对接供应商系统接口派单失败…<对方地址> 404…」加一大段原始响应；`ExternalRescueApiService.explainSupplierSystem`
  把它换成一句话（对方地址 + 状态码 + 换一家派），原文只进日志。所有派单入口（AI助手 / 订单页）都走这一处。
  2026-12-03 再派 2114 已经成功（对方系统自动签收到 20），所以这条只在单测里覆盖。
  **批量派单**（2026-12-06 起，`planMany` / `runMany`）：`caseIds` 多单派给同一家公司（/ 同一位技师）一张确认卡，逐单预检，没过的列在「跳过」里；
  确认后逐单执行（每单照样 `run` 重新预检），单个失败不影响其它，全失败才算失败，一次最多 10 单。起因：操作记录里「建 N 单 → 逐单派单」最常见，
  N 张卡来不及点，9 张过期（2026-12-02 成都 5 单）。多项逐个执行的循环在 `EachRun`，多条报备也用它。评测用例 `s-dispatch-many`。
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
  - **供应商拒绝 / 退回**（`supplier_return`，`SupplierReturn`，2026-12-30 起）= 救援公司侧订单详情的「拒绝」「退回」。两个按钮是**同一个接口
    `POST rms/supplierBack {caseId, handleReason(字符串), remark, dataTransMethod:0, cancelType:0}`**，只看状态：10 已派单叫拒绝、20 已签收叫退回；
    **只能用这家公司自己的调度账号**（`PreDispatchService.callAsSupplier`，没配账号预检就拒）。用户明说「拒绝」而单已签收的不替他改成退回（`rejectOnly`）；
    自有订单（`policyClauseFlag=32`）平台没有这两个按钮，拒。原因字典 `RESCUE_REJECT_BACK_REASON` + `itemGroup:COMPANY_BACK`：1 车主取消、2 联系不上车主、
    3 无法施救、4 其它（默认）、5 不在服务区域内、6 无救援车或无技师、7 空驶里程太长、8 没有地库车、9 没有落地平板。
    22 / 25 且技师没到达的单先 `taskCancel` 撤回技师、等订单回到 20 再退，一张卡；到达后（任务 ≥32）拒。`caseIds` 一次最多 10 单。
    实测：两种都让订单**回到 0 未派单**、`caseBackFlag=1`、记下 `caseBackTime`；拒绝的 2612302700023 约 50 秒后被平台自动派给 1035
    （`caseBackFlag` 归 0，`caseBackTime` 留着）；已调度胡伟的 2612302700024 撤回 + 退回约几秒做完。没收到平台回答时不重发，
    看 `caseBackTime` 有没有变 / 订单还在不在这家手里来判断。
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
- **`check_order`**（`OrderCheck`，只读，2026-12-06 起）：跑完自动核对，一次查完 平台订单状态 + 本系统这单最近一次模拟
  （`TaskService.latestFlow`：走到哪步、GPS 点数；`getStatus` 的 `flowError` / `photoMessage`；`getLogs` 数上报失败次数）+ 平台案件附件
  （`OrderAudit.pictures` = `GET oms/getCasePictures/v2/{caseId}`，管理员令牌：有效照片张数 + `fileTypeDesc` 带「-缺照片」的必拍类型），
  给出 `verdict`（正常 / 有问题 / 还在跑）+ `problems` + `details`。算问题的：本系统完成但平台不是 36、自动流程没走到设定停止点就停了、
  流程报错、GPS 上报失败、平台已完成（或模拟走完且开了传照片）还缺必拍照片。按 `stopAfter` 停在中途的不算问题，缺的照片只记在 details。
  本系统没模拟记录的单只核对平台。**「-缺照片」的语义只在 `OrderAudit` 里用过，还没对着真实平台核对过**，第一次实跑时确认。
  多单（`caseIds`，最多 10 单，如批量模拟后「核对一下这批」）：逐单核对，返回「共 N 单：正常 x 单，有问题 y 单…」+ 每单结论和问题（不带明细），查不了的单记「查询失败」不影响其它单。
- **小鹏多项目拆单（广州）**（2026-12-06 起，`XpengOrders` + `service/XpengLink`）：测平台「小鹏一单多项目按项目拆成几张迪迪订单、
  按项目派给不同救援公司、同一技师的同组单签收 / 到达联动」这个需求（测试用例 `docs/小鹏广州多项目拆单测试用例.xlsx`）。
  - **小鹏 workId** = 订单详情里的 `workId`（小鹏工单号），不是救援任务号；同组订单用 `queryCaseIdListByKey/{workId}` 查得到
    （2612032700003 实测）。只认来源 `external.xpeng.org-id`（默认 4098 小鹏汽车）。订单详情另有 `workSubId` / `multiRescueCount`，目前都是空 / 0。
  - **`xpeng_create` 的 `count`**（1~5，2026-12-22 起，`planMany` / `runMany`）：一张确认卡下多张工单，workId 是 `test_日期_时间_序号`；某张没成就停、
    已下的照样回。之前没有这个参数，模型用相同参数连调几次，后几次被防重复拦下（12-08 ~ 12-22 出现 5 次）。`workId` 只能配 `count=1`。
  - **`xpeng_create`**（写，需确认）：`POST {base-url}/api/order/appApi/insurer/xiaopeng`，报文 `{head:{cmd:"addRescue",seqno,flowintime,userid,token}, body}`，
    body 照小鹏样例：`workId`（默认 `test_yyyyMMdd_HHmmss`）、`vehNo`、`vehIdentiNum`（随机 17 位）、`vehBrand`「小鹏」、`carKindCode`、`userName`、`userPhone`、
    `rescueTypeList`（报案项目编号数组）、`isCarCover`、`rescueAddrLon/Lat`、`rescueAddress`（默认在广州撒点）。**没有目的地字段**，拖吊类模拟时随机终点。
    head 的 token 只和 seqno 绑定（换 seqno 回「无效的key！」；flowintime 填当前时间也过，2026-12-07 实测），同一套 head 四个 cmd 都能用。
    签名算法没拿到之前整套 head 走 `.env` 的 `XPENG_USERID` / `XPENG_SEQNO` / `XPENG_FLOWINTIME` / `XPENG_TOKEN`（照抄一份能用的样例）。
    **这个接口 retCode=1 是失败**（「无效的key！」；3 =「xxx, 订单不存在！」；99 =「[workId] 不能为空！」这类校验），和 SOS 平台相反；
    `XpengOrders.FAIL_CODES` 之外都按「已提交」处理。四个 cmd 成功都回 `retCode=0`（2026-12-07 起实测；
    `addRescue` 的 retMsg 还带订单号列表，如 `result.success,[2612072700169, 2612072700170]`）。回 0 不等于真的生效（见下面首轮结果），
    所以提交后一律按 workId 每 3 s 回查、最多 30 s，看平台生成了几张单，并核对拆单：广州按去重后的项目每项一张，非广州 1 张。
    查不到单就按失败报，带上接口原话。2026-12-03 那张 `rescueTypeList:[1,3]` 的样例单只生成了 1 张拖车单（平台当时还没拆单）。
  - **`xpeng_check`**（只读，小鹏 workId 或组里任一订单号）：每单的项目 / 状态 / 派给哪家 / 哪位技师 / 救援任务状态 + 本系统模拟时的联动记录；
    结论：拆单（期望项目用 `expectCategories`，没给就用本系统下单时记在内存里的）、派单（同一家时注明）、
    同一技师名下几张单的签收 / 到达是否一致（任务状态按 22 / 30 / 32 / >32 分级，有签收有没签收 =「签收没联动」，有到达有只签收 =「到达没联动」，开始不比）。
    合并结算提交还没有可查的接口，只提示逐单 `query_cost`。
  - **`xpeng_update`**（写，需确认）：`cmd: updateRescue`，body 同报案但项目拆成 `rescueType`（报案项目，没说就沿用这组最早那张）+
    `appendRescueType`（**变更后完整的**附加项目，不是只写新增的），车辆 / 车主 / 地址取这组最早那张单的详情（车架号字段 `vehIdentiNo`）；
    `carKindCode` 固定传小鹏的 `A`（平台详情里的 carKindCode 是平台编码，客车 = 1，不能回填）；不带 caseId（小鹏说可以去掉）。
    **还要带 `rescueTypeList`**（报案项目 + 附加项目，同下单）：不带小鹏回「[99] rescueTypeList 不能为空」（2026-12-07 实测，接口文档里没有）。
    **改救援地址**也走它：`address`（中文地址，高德 `geocode` 转经纬度，优先在原单城市里找；body 的 `rescueAddress` 用用户写的原文）。
    只给地址、不传项目时项目照这组在途单原样报（`appendCategories` 不传 = 附加项目不变，传 `[]` = 去掉全部）；确认卡写新旧地址，
    跨城市、组里各单地址本来就不一致时标 ⚠。提交后逐单回查 `rescueAddress`（最多等 30 s），列出没改过来的单。
    确认卡按需求算预期：广州新增「新项目里这组还没有在途单的」那几个项目，原单不变；没再报的项目不自动取消、要客服人工取消
    （`cancel_order` 取消那一张）；这组有过已取消的同项目单时按新建算并标 ⚠（评审意见 Q5 未定）。提交后回查：列新订单、原单状态变化，
    原单被自动取消或新增张数 / 项目不符记 ✗。
  - **`xpeng_cancel`**（写，需确认）：`cmd: cancelRescue`，body `{workId, cancelReason}`，原因默认 `"1"`（别的取值没拿到）。整张工单撤单，
    提交后最多 30 s 回查这组每张单是否都已结束（36 / 38 / 40），没取消的记 ✗。这组单都已结束就预检拒绝。只取消组里一张用 `cancel_order`。
  - **`xpeng_urge`**（写，需确认）：`cmd: insurerUrge`，body `{workId, liaisonContent}`（内容默认「请尽快安排救援」，≤ 200 字），不带 caseId。
    催单在平台哪张单上、怎么展示还没核对，执行结果里提示去订单详情看。
  - **同组并行模拟**：`simulate_order` 预检对「技师正在跑 / 平台上挂着同组另一张」不拒（本系统任务按 `TaskService.activeCaseIds`、平台占用按 `TechBusy`
    的 Holding 排除同组单号），确认卡写「本单和它并行」；执行时**不重新登录技师**（同一设备再登录会挤掉那单的 token），用缓存身份的 token。
    `simulate_orders` 按技师排队，测不了并行，系统提示词让模型逐单 `simulate_order`。
  - **联动探测**：模拟任务带 `linkGroup`（`rescue_task.link_group`，启动时 `ADD COLUMN IF NOT EXISTS`；`/api/task/start` 也收），
    签收 / 到达 / 开始前 `XpengLink.probe` 先查这单的救援任务：已到这一步（签收 ≥30、到达 ≥32、开始 >32）就**跳过不点**、记「平台已联动」
    （开始本不该联动，记 ⚠）；没到但同组有同一技师已做过这一步的单 → 隔 2 s 再看一次，仍没有就记「✗ 联动没生效」并照常自己点，让流程跑完；
    都没有就记「本单先签收 / 到达」。记录一步一行存 `rescue_task.link_note`，任务状态 `linkNote` 和 `xpeng_check` 都显示。查不了照常自己点。
  - **测试用例执行器**（`XpengCaseRunner`，2026-12-07）：`xpeng_run_cases`（写，需确认；`cases` 不填 = 全部、「明确」= 不带待澄清的、
    或编号 / 前缀如 `XP-05`）在后台逐条跑测试用例表里执行方式为「自动」的 40 条，**不经大模型**，直接调 `XpengOrders` / `OrderSimulation` /
    `OrderClosing`。进度 / 结果 `xpeng_run_status`（`onlyProblems` 只看没过的），停 `xpeng_run_stop`（当前这条停在下一步并收尾）。
    - 用例步骤是结构化 JSON `backend/src/main/resources/xpeng/cases.json`，由 `docs/gen_xpeng_split_cases.py` 的 `RUN` 和测试用例表一起生成
      （**别手改 JSON**）。步骤：`create`（小鹏下单，`as` / `reuse` 管多张工单）、`update`、`xpCancel`、`urge`、`cancelOrder`（客服取消单张）、
      `dispatch`（只派单调度）、`run`（技师跑到 `stop`，`wait:false` 不等）、`awaitTasks`、`sleep`；断言：`expectOrders`（张数 + 项目）、
      `expectStatus`（订单状态 in / notIn）、`expectTask`（救援任务 dispatched / signed / arrived / started，`atLeast`）、`expectSame`（公共字段）、
      `expectOrg`（派到哪家救援公司）、`expectLast`（上一步结果行）。`tech` 写 `hu` / `chen` 或别家 App 技师的账号（`dd@1035` …），
      跨公司用例 XP-04-010 / XP-04-011 / XP-05-013 用 1035 达达、1030 测试技师。订单按项目名在当前工单里找（同项目几张时取没取消的）。
      状态断言不写 `hold` 就最多轮询 30 s 等它满足；写 `hold` 是「等这么久再看一次」，用来验证**不应该变**（不联动）。
    - 模拟压短：120 km/h、10 s 上报、只跑前 2 km、上传照片；一条用例几分钟，全量约 2 小时。用例串行。
    - 结论：步骤出错 = 阻塞（后面的断言不跑）；断言没过 = 不通过；预期带【待澄清】的 12 条照跑、断言按用例表的假设记，结论一律「待判定」；其余通过。
      每条最后附一份 `xpeng_check` 的核对行（拆单 / 派单 / 联动），当实际结果的证据。
    - **收尾**：每条用例无论结果，先停本系统还在跑的任务，再把建的小鹏工单整单 `xpeng_cancel`；小鹏取消不通 / 没取消干净就逐张客服 `cancelOrder`，
      取消不掉的写进实际结果。
    - 结果落库 `xpeng_case_run`（启动时 `CREATE TABLE IF NOT EXISTS`；后端重启会中断批次，不续跑），跑完写
      `{photo-dir}/xpeng-runs/<runId>.json`（宿主机 `./photo/xpeng-runs/`），弹「（后台跑完）」提醒。
      回填测试用例表：`python3 docs/fill_xpeng_results.py photo/xpeng-runs/<runId>.json`（只写实际结果 / 是否通过 / 执行人 / 执行日期；
      待判定留「未执行」）。
    - 预检只看本系统里用到的技师有没有在跑的任务；平台上他们挂着别的执行中单本系统看不全，签收会被拒、用例阻塞。
    - 单测 `XpengCaseRunnerTest`（含 cases.json 合法性：步骤 / 项目 / 技师 / 停止点都认识，43 条、31 条明确）。
    - **2026-12-07 第一次真实平台全量**（批次 XPRUN_1207_1241_480b 55 分钟 + 修了工具 bug 后重跑 13 条 XPRUN_1207_1339_c0d0，
      共下 106 张单、全部取消干净；结果已回填用例表）：自动 43 条 通过 20 / 不通过 11 / 阻塞 1 / 待判定 11。
      平台侧的发现：签收 / 到达联动、调度时联动一次都没发生（XP-04-001/002、XP-05-001~006，同一技师名下另一张一直「已调度」）；
      同一工单第二张单签收被拒「技师已经有执行中的任务」（XP-04-009，需求 Q12）；变更项目接口回成功但**没有生成新订单**（XP-02 全部）；
      已有单到达 / 完成后小鹏整单取消，没派单的那张 30 秒内没被取消（XP-09-003/004，Q17）。
      跑出来的工具 bug（已修）：变更项目缺 `rescueTypeList`；不指定城市时在广州市中心 10 km 撒点会落到佛山、平台按非广州不拆单
      （现在逆地理不是这个地市就重撒）。
  - 状态回传小鹏、合并结算提交的接口还没拿到，没做。评测用例 `xp-*`（12 条，含小鹏侧 / 平台侧工具的区分：变更 vs `update_rescue_category`、整单撤单 vs `cancel_order`）。
  - 下单 / 变更 / 取消 / 催单都在真实平台上跑过（2026-12-07，见上面首轮结果），接口都回 `[0]`，实际效果：
    下单在广州按项目拆单生效；变更项目没有生成新订单；整单取消对未派单、已调度的单整组生效，组里有单已到达 / 已完成时没派单的那张 30 秒内没取消；
    催单在平台上落到哪张单、怎么展示还没核对。
- **客户催单 / 客户评价 `urge_order` `evaluate_order`**（`OrderInsurer`，2026-12-17 起，写，需确认）：以订单来源客户（保险公司）的身份调客户侧接口，
  报文带 `appId` / `appSecret`，**不带 esb-token**。
  - appId / appSecret 是平台「客户管理」里每家客户公司的接口凭证（如 1016 江苏人保 = `P0040194@1016`，1513 四川人保 = `P0004250@1513`），
    不写配置：预检按订单 `caseFromOrgId` 用**管理员账号**（admin@1000）现查 `GET /api/oms/company/{orgId}` 的 `detail.appId / appSecret`
    （坐席账号查回 `[10] 无权做此操作`，2026-12-17 实测）。这家没配凭证就在预检里拒。确认卡只显示 appId，不显示 secret。
  - **催单**：`POST /api/order/appApi/insurer/insurerUrge`，`{caseId, liaisonContent}`。订单 36 / 38 / 40 拒；内容默认「请尽快安排救援」，≤ 200 字。
    小鹏工单催单仍走 `xpeng_urge`；坐席响应客户催单异常是 `respond_order`。
  - **评价**：`POST /api/order/appApi/insurer/evaluationRescue`，`{caseId, evaluationScore}`。分值**原样传**（用户说的，0~100 整数），
    实测 `1` → 平台显示「不满意」、记 40 分、`typeName` 为「用户短信评价」；其它分值对应哪档平台前端代码里查不到（换算在服务端）。
    只评已完成 / 空驶（36 / 38）的单。提交前后用管理员账号查 `POST /api/oms/evaluation/queryCaseEvaluationByCaseId`
    （`detail.scoreName / score / typeName / time`，没评过是 `scoreName: 未评价`）：已评过的在确认卡上警告，执行结果写平台回查到的档位。
    **分值没有默认值**：执行纪律「没说就用默认值」对它例外，系统提示词和工具描述都写了没给分先问
    （加这条之前 grok-4.7 三次里有一次自己编 5 分，回归用例 `evaluate-no-score`）。
  - 不存在的 caseId 催单接口回 `[99] 系统错误！`（不是「查无订单」），所以预检先查单。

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
- **`simulate_orders`**（`BatchSimulation`，2~10 单）：**按技师各自排队**（多订单发起页的批量模拟也走它，入口 `startFromPage`，差别见 orders.md「批量模拟」）：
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
- **`submit_report`**（`ReportFiling`）= 「新增报备」页提交报备的同一条路（`ProblemReportRecordService.submitWithRecord`，
  救援公司账号提交、不写 `report_record`）。`plan()` 只读：查单 → **订单必须已派给 `agent.simulate.rescue-org-id`（1057，报备账号所属）**，
  没派 / 派给别家直接拒（平台会回「订单已改派」）→ `ProblemReportRecordService.catalog(caseFromOrgId, rescueType)`
  （新加的只读方法，复用 5 分钟树缓存，带补贴子类型名）→ 选场景：精确名（可带分类）> 唯一包含匹配 > 多个就列候选；
  名字都对不上但**录入类型**对得上（「报一条预约时间」）就列那个类型的场景 → 按第一条客户分支的 `typeInCategory` 定值：
  -1 报备描述 → remark；0 → `bookTime`（只收 `yyyy-MM-dd HH:mm[:ss]`，过去的时间拒，没给随机 1~24h 后整 / 半点）；
  >0 补贴 → 金额 / 里程 / 子类型（编号或名称），没给随机；-2 无录入。所有值写在确认卡上，`run()` 原样提交，平台回「失败…」就抛。
  2026-11-30 真实模型预览验证：客户等不及 / 架小轮（无录入）/ 报一条预约时间 → 列出转预约下两个场景 → 选定出卡；未派单的单被拒。
  **一次报多条**（2026-12-06 起，`planMany` / `runMany`）：`scenes` 列多个场景（每个至少一次，`count` 更多才轮流补），或只给 `count`
  从这单适用的场景（有客户分支，可用 `category` 过滤）里随机挑——每轮洗牌取完再洗下一轮，同「新增报备」页。一张确认卡逐条列出场景和值，
  场景重复会提示「平台可能不落库」；确认后逐条提交，单条失败记原因接着报，全失败才算执行失败。一次最多 10 条。录入值共用，没给的每条各自随机。
  订单检查（已派给 1057、未结束）只做一次。评测用例 `o-report-multi` / `o-report-random`。
- **「有未通过」状态**（`partial`，2026-12-22 起）：`xpeng_run_cases` 跑完但有用例不通过 / 阻塞记 `partial`，不再记 `failed`；只有待判定的仍记 `done`。之前的旧记录没改。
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
  - `settle_order`（`OrderSettlement` + `CostAccounts`，2026-12-03 上线）：**按真实角色走完整核算链**，不强改状态，从当前核算状态接着走，
    `stopAt` = submitted / audited / confirmed / settled（默认）可停在中间。核算状态（收入 / 支出各一个）：-1 待提交、0 待审核、1 待确认、
    2 待结算、3 已结算、9 不结算；其它值（被退回 / 申诉）预检拒绝。订单要 36 / 38，刚完成时核算记录要平台算一两分钟（字段全空就拒，提示稍后再试）。
    步骤与账号（语义照 v3.0 `case-account-info.vue` 的按钮）：
    1. 供应商核算员（**200103**，派单救援公司 `caseToOrgId` 的账号）`oms/rescueOrgCost/rescueOrgCommit`（multipart）：-1/-1 → 0/0；
    2. 平台核算员（100111，`PlatformAccounts.audit()`，管理员优先）`oms/lockCase` 后 `oms/agentCost/agentCommit`（multipart）——
       **正常链路上一次只真推一侧**：第一次提交后**立刻读会看到 1/1，过一会儿收入又回到 0**（2612032700024 实测），
       要再提交一次收入才到 1；用 resetCostStatus 改回 0/0 再提交则一次两侧都到 1。所以每次提交后重读，看着做完了再隔 1.5 s
       复读一次，没做完接着提交，最多三次；日志记「agentCommit 第 N 次：支出 a→b 收入 c→d」「复读发现还没审核完」；
       支出 / 收入有一侧是 1 时 lockCase 回「待提交/待确认不容许绑定操作」，不绑也能提交，忽略；
    3. 客户核算员（**3005**，订单来源 `caseFromOrgId` 的账号）`oms/insurerCost/insurerConfirm`（`totalCost` = incomeBaseCost）：收入、支出**一起** → 2；
    4. 平台核算员绑定后 `oms/agentCost/agentAccount`：支出 → 3；
    5. 客户核算员 `oms/insurerCost/insurerPay`（`incomeBaseCost`）：收入 → 3。
    供应商 / 客户两头的账号放 `.env` 的 `EXTERNAL_RESCUE_COST_ACCOUNTS`（`账号:密码;账号:密码`，→ `external.rescue.cost-accounts`），
    机构（`user.acctOrg.id`）和角色（`moduleIdList`）登录后自动识别；缺哪个机构的哪个角色，预检就拒并说明。测试库可用：
    hesuan123@1057（供应商核算员，200103）、hesuan@1016（客户核算员，3005）——所以只有「来源 1016、派给 1057」的单能走完全程。
    **后台等待**（2026-12-03 起）：订单还没完成但有在跑的模拟任务（`TaskService.activeTaskIds`），或已完成但核算记录还没生成
    （平台回 `-1 订单未同步完成，尚未产生核算记录`，或字段全空 → `CostNotReady`）时，预检不拒，确认卡写「确认后在后台等」，
    确认后 `TaskScheduler.scheduleWithFixedDelay` 每 30 s 看一次、最长 45 分钟；就绪后**按当时的实际状态重新预检**再执行，
    结果（done / failed）另记一条操作记录（标题带「后台等待后执行」，发起人 = 确认的人）。订单取消、模拟任务停了 90 s 订单还没完成、
    超时都记 failed。同一单只能排一个。所以「建单 → 跑单 → 跑完结算」一句话就行，系统提示要求 simulate_order 之后直接调 settle_order。
    `query_cost` 查两侧状态 / 金额 / 绑定人 / 是否被退回过 / 后台是否在等。
    - **落库**（`SettleWaitStore`，`agent_settle_wait` 表，一单一行，启动时 `CREATE TABLE IF NOT EXISTS`）：排上就写、结束就删；
      后端起来后 `OrderSettlement.resumeSaved`（`ApplicationReadyEvent`）读回接着等，开始时间沿用原来的（45 分钟照旧算）。
    - **一次只走一单**：所有后台等待共用 `execLock`，`tryLock` 拿不到这一轮直接跳过（不发请求、不占调度线程），免得同一批核算账号并发操作平台。
      已经能走的单 5 s 看一次锁，要等的 30 s 看一次。
    - **撤销**：`cancel_settle`（单号或 `all=true`，需确认）先拿 `execLock`（= 没有哪一单正在执行，最多等正在走的那单这一轮走完），
      再把等待器标结束、删库、记一条 `cancelled` 操作记录；已走的步骤不回退。最近结束（完成 / 失败 / 撤销）的结果在内存里留一句（≤200 单），
      内存里没有（后端重启过）就查操作记录里这单最近一条「（后台等待后执行）」（`ActionLog.background`），
      `query_cost` 的 `backgroundSettle` 和 `batch_status` 每单的 `settle` 字段显示它（或「后台等：…」）。
      2026-12-03 实测：排上 → 撤销 → 重启后端 →「核算到哪了」仍答「已被 admin 撤销」。
    - **每一步执行前按实时状态再判断要不要走**（`needed`），不要就记「不用走，跳过」：**空驶单（38）审核提交直接到待结算（2），没有客户确认**
      （2026-12-03 2612032700033 实测：第一次 agentCommit 支出 0→2、收入读到 2 又回 0，第二次收入 0→2，跳过客户确认，结算到 3/3）。
    - **自费事故单**（`rescueType=0`、`ownExpenseFlag=1`）：完成后**支出直接是待结算（2），没有收入核算**（`incomeStatus` 为空，不是 9）。
      为空的一侧按「没有这一侧」处理（`Side.on()`，显示「无」），只走平台结算支出；不需要客户核算员账号。
      2026-12-03 2612032700031（事故拖车，388 元）实测结算到 3。事故单建单要 `accidentNo`（见 orders.md「多订单发起」）。
      **非自费事故单没测到**：经 `addOrderForDidi` 建的事故单平台一律置 `ownExpenseFlag=1`（2026-12-03 测试平台 58 张事故单全是自费；
      显式传 `ownExpenseFlag=0` + `policyNo` 建的 2612032700035 也被改成 1）。非自费事故单只能从理赔侧 `claim/allotOrder` 进来，那个接口只在内网，
      这里连不上——它的核算（可能有收入侧、改事故总费用等）要到内网环境再测。
    - **批量**：`settle_orders`（≤30 单）逐单走 `plan(…, mayWait=true)`，走不了的列成「⚠ 跳过」，其余全部排进后台；
      `simulate_orders` 加 `settle` / `settleStopAt`：预检时核对每单「派给的救援公司 / 来源客户」的核算账号（`requireAccounts`），
      不能和 `stopAfter`、关掉技师流程同时用；每单跑完（任务 completed 且技师流程走到完成）调 `enqueueAfterSimulation` 排进后台，
      批次里这单的说明后面带「已排上后台结算」或失败原因；`settleStopAt` 跟着批次快照落库，老快照没有这个字段按 null 读。
  - `return_cost` / `skip_cost`（`OrderCostAdjust`，2026-12-03 上线，v3.0 return-modal / not-account-modal）：
    - 退回：平台退回 `oms/agentCost/agentBack`（平台核算员，支出 0）→ **两边都回到 -1**、`backFlag=1`，等救援公司重新提交；
      客户退回 `oms/insurerCost/insurerBack`（客户核算员，收入 1 / 2）→ **只有收入回到 0**，支出不动。`by` 不传按状态自动选。
      原因字典 `COST_BACK_REASON`（默认 11 其它）。退回后 `settle_order` 照常接着走（实测两种都走回 3/3）。
    - 不结算：支出 -1 → 供应商核算员 `oms/rescueOrgCost/rescueOrgNonAccount`，**两边都 9**（没法只改一边，卡片会提示）；
      支出 0 / 2 → 平台核算员 `oms/agentCost/agentNonAccount`（`isJY` / `isBX` / `unAccountType` 1 救援、2 保险、3 两边），
      从 0/0 起：1 → 支出 9、**收入跳到 2**；2 → 收入 9、**支出跳到 2**；3 → 9/9。原因字典 `NO_ACCOUNT_REASON`（默认 7 其他）。
      剩下没标的那侧 `settle_order` 照常结算（9 的一侧跳过）。
    - 原因按平台字典（`oms/getDictItemList`）实时匹配编号或名称；平台操作前若不是自己绑定先 lockCase（失败忽略，实测被别人绑定也能退回）。
    - 2026-12-03 在 2612032700024 上用 resetCostStatus 摆好状态后逐个实测，结果如上。
    2026-12-03 实测：2612032700021 手工逐步走到 3/3；2612032700022 用 AI助手分两段（`stopAt=audited`，再接着走完）到 3/3；
    2612032700024 用 AI助手一次从 -1/-1 走到 3/3（17 s，复读兜住了收入回退）。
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
    限故障单且 `isSupportChangeBookRescue=1`；`mode=supplier` 时还要订单客户开了「供应商转预约」——
    `GET oms/company/business/abnormalCfg/{客户}` 的 `orderGroup.supplierBookedEnable`（平台 保险异常设置 页），没开 / 没配就在预检拒绝并提示改用坐席，
    读不到配置不拦。2026-12-01 2612012700021（客户 4098 没配）供应商调度账号连续 3 次「[99] 您没有转预约的操作权限」，坐席账号一次成功；
    2026-12-03 查测试平台全部 8 个客户，这个开关都是 0 或没配）；`add_rescue_case`（`rms/additionRescueProcess`，要 `showAddRescueButton=1`）；
    `update_address`（中文地址经高德解析坐标 / 区县编码）；`reorder_case`（按原单复制重新下单，`OrderCreation` 新增
    `bookRescueTime` / `additionalOrderFlag` 补单标识 / `sourceCaseId`）。
  - **平台角色预检**（`PlatformAccounts`）：平台按登录返回的 `user.moduleIdList` 控制按钮（v3.0 `useRoleAuthority`）。
    预检时先读账号角色（`ExternalAuthController.rolesOf`，用缓存的登录结果）：核算审核要 **100111 核算员**；
    响应异常要 **100101 坐席或 100102 监管员**，普通异常还要能写值班记录；新增值班记录要 **100101 / 100111**，或订单已完成（≥36）时的 100102。
    默认账号（核算 = 管理员，其余 = 客服）没有就换另一个已配置、有这个角色的账号，确认卡写「改用…」，执行时写操作和 acctId 都用它
    （查询类接口仍用默认账号）；两个都没有就在预检拒绝，说缺哪个角色、改哪个环境变量。读不到角色（登录失败 / 没有 moduleIdList）
    的账号照用，交给平台判断。2026-12-03 实测：kefugm@1000（客服岗）只有 100101；admin@1000（系统管理员）有 100102 / 100103 / 100111、
    没有 100101——默认配置下各操作都不用换。对调两个账号后核算审核自动改用 admin@1000，两个都设成 kefugm@1000 时预检拒绝。
    其余客服类操作同样预检（2026-12-03 起）：取消订单 / 修改服务项目 / 客服介入到达 / 坐席转预约要 **100101 坐席**
    （v3.0 `use-case-permissions` 的 zuoxiCancel / zuoxiRescueCategory / diaodu2Order、rescue-info 的 zuoxiBtn；平台另要求是这单的指派客服，
    由「未绑定先 bindCase」兜住），修改地址要 **100101 或 100108 供应商经理**；模拟里没有 App 账号的技师由客服代点（`KefuIntervene`）
    也要 100101，每一步按角色挑账号，`simulate_order` 预检时就核对。对调账号实测：取消 / 改项目自动改用 kefugm@1000，
    改地址留在 admin@1000（它有 100108）。
  - 所有工具的 caseId 都能直接填外部单号 / 报案号（如 HGDD2612010001），后端反查出唯一的平台单号再做。
- **流式进度**：`POST /api/agent/chat/stream`（`SseEmitter`，240 s）推 `status`（阶段）/ `tool_start` / `tool_done`，最后 `reply`（出错 `error`）；页面边等边显示
  「正在理解指令… / ● 查询订单… / ✓ 查询订单 820ms」。nginx 对这个 location 关了缓冲（`proxy_buffering off`），`/api/` 读超时也放到 240 s；
  `SecurityConfig` 放行 ASYNC / ERROR 分发（SSE 结束时 Tomcat 会再分发一次，STATELESS 下没有认证会 403）。
- **multipart 中文**：`RestTemplateConfig` 把 `FormHttpMessageConverter` 的字符集改成 UTF-8（默认 ISO-8859-1，值班记录 / 审核提交的中文会乱码）。
- **回归评测**（`AgentEvalTest` + `src/test/resources/agent-eval/cases.json`，2026-12-03 起）：一句话 → 应该调哪些工具、带什么参数。
  用真实大模型、线上同一份系统提示词（`AgentService.systemPrompt`）和工具定义，工具全是 mock——不碰平台、不建单。**改系统提示词或加 / 改工具前后都跑一遍。**
  - 平时 `mvn test` 跳过（`AGENT_EVAL=1` 才跑）；只把 `.env` 里的 `LLM_*` 传进去（别 `source .env`，账号串里有分号）：
    ```bash
    cd backend
    docker run --rm --add-host=host.docker.internal:host-gateway -e AGENT_EVAL=1 -e AGENT_EVAL_REPEAT=2 \
      $(grep -E '^LLM_(BASE_URL|API_KEY|MODEL)=' ../.env | sed 's/^/-e /') \
      -v "$PWD":/w -v /root/.m2:/root/.m2 -w /w maven:3.9-eclipse-temurin-17 mvn -q -o test -Dtest=AgentEvalTest
    ```
    可选 `AGENT_EVAL_ONLY`（用例 id 正则）、`AGENT_EVAL_THREADS`（默认 4）、`AGENT_EVAL_MIN`（及格线，默认 0.95）。
    报告在 `target/agent-eval/report.md`（没通过的列出期望 / 实际 / 问题），工具 schema 导出在 `target/agent-eval/tools.json`。
  - 用例字段见 `AgentEvalTest` 类注释：`expect`（必须调的工具，`[]` = 不该调、不写 = 不检查）、`args`（相等 / `~正则` / `null` = 不该带 / 数组按集合）、
    `allowExtra`、`forbid`、`maxCalls`；`rounds` + `fake` 把假结果喂回去跑多轮，抓「第一步报错后开始乱试」；
    `replyHas` / `replyLacks` 查最后回复（报错要如实转述、状态按工具结果说）。每条还自动查**不许编单号**：回复里的 26 开头 13 位号
    必须在用户的话、历史、工具参数或假结果里出现过。
  - `AgentEvalCasesTest`（不调模型，跟着 `mvn test` 跑）检查用例 id 不重复、用到的工具名都存在、判定逻辑本身。
  - 2026-12-03：57 条用例 × 2 次全过（grok-4.7）。`f-started-not-finished`：模型曾把「已启动模拟任务」说成「已启动并跑完全程模拟」
    （修前 10 次错 2～5 次）；现在 `simulate_order` / `resume_order` 结果最后一行写明「模拟刚启动，现在还在跑，约 N 分钟后跑完」，
    系统提示也加了一条，修后 20/20。验证过能抓问题：删掉「X 跑完后把核算走完 → 只调 settle_order」那条规则，
    `k-settle-running-noctx` 10 次只过 2 次（模拟报错后去 task_status / resume_order 试探，有的最后没结算），加回来 10/10。
  - 线上出过的问题、新加的规则都补一条用例，`note` 写来历。
- **群通知**（`ExternalNotifier`，2026-12-22 起）：`.env` 填 `NOTIFY_WEBHOOK_URL`（飞书 / 钉钉 / 企业微信群机器人，按域名识别，必须 https）后重启后端即启用，
  机器人开了加签再填 `NOTIFY_WEBHOOK_SECRET`；钉钉若用「自定义关键词」，关键词填「救援辅助系统」。和下面的后台提醒是同一批事，在 `JdbcActionLog.finished` 里发，不分发起人；
  用户自己撤销的不发。内容 = 标题 + 总结 + 最多 5 条没成功的单 / 用例 + 发起人。异步，失败隔 3 秒再试一次，再不行只打日志 `[notify]`。
  webhook 地址就是凭证，日志和报错都不带。配置后页面右上角有「测试通知」。没做定时建单（平台订单删不掉）。
- **后台提醒**（2026-12-03 起）：后台做完的事——后台结算（`OrderSettlement` 的「（后台等待后执行）」）、批量模拟跑完
  （`BatchSimulation.recordFinish`，「批量模拟 BATCH_x N 单（后台跑完）」，每单一行 + 总结，全部失败记 failed）、多订单发完（`MultiOrderService`）、预派单接完（`PreAcceptService`）——都记一条操作记录，
  标题里带 `ActionLog.BACKGROUND_MARK`「（后台」。`GET /api/agent/notices?after=毫秒` 回自己发起的、`after` 之后结束的（早的在前）和新的 `now`；
  不带 `after` 只回 `now`（不把旧的翻出来）；`now` 往回留 5 s 余量，所以可能重复，页面按 id 去重。
  前端 `utils/agentNotices.ts` 由 `MainLayout` 启动，每 30 s 拉一次：右上角弹 `ElNotification`（失败的不自动关，点一下去 `/agent`；标题以页面名「多订单发起」「多任务预派单」开头的去那个页面，正看着它就不弹），
  AI助手发起的再发 `agent-notice` 事件——AI助手页开着时在对话里记一条「【后台】标题\n完成 / 失败 / 已撤销：…」（系统提示里说明它是真实结果）。
  拉到的位置和看过的 id 存 `localStorage`（`agentNoticeAfter` / `agentNoticeSeen`），多个标签页只弹一次、刷新不重弹。
  2026-12-03 临时环境 + 浏览器实测：排上结算再撤销，30 s 内右上角弹「后台已撤销」，对话里多一条【后台】；刷新页面不再弹。
- **加工具**：在对应的族（`ToolFamily` 的子类，如改订单的 `OrderEditTools`）里加一个 `AgentTool`，拼参数 / 读参数用 `ToolSupport`；新的族在 `RescueAgentTools.all()` 里接上；会动平台的设 `write=true` 并返回 `Proposal`，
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
