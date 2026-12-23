# 报备：模拟报备 / 报备用例批量 / 新增报备 / 平台报备配置

> 从 CLAUDE.md 拆出（2026-12-03），内容原样保留；CLAUDE.md 里只留要点和索引。

## 模拟报备（ReportSceneView `/report-scene` + 批量任务模拟的「模拟报备」段）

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
    老库执行 `rescue_report.sql` 末尾三条 ALTER）。「模拟记录」页的「报备客户」列把**本地规则**（`notifyCustomer`）和**平台实际**（有没有这条记录）并排显示，平台提交成功而两边不一致时标「不一致」；`GET /api/report/records?customer=yes|no` 按任一边触发过滤。「新增报备」页
    不写 `report_record`，在那里跑的报备不会出现在模拟记录里。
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

## 报备用例批量（`/report-batch`）和新增报备（`/report-add`）

两个页面都是「建一单 → 派给救援公司 → 逐条提交报备」。2026-12-23 起**全程在后端跑、结果存库**（之前在浏览器里跑，刷新就断、结果也没了）：
关页面、换设备、后端重启都不影响，每个登录用户每个页面留最近 10 次。

| 在哪 | 做什么 |
|---|---|
| `views/report/ReportCaseBatchView.vue` / `ReportAddView.vue` | 页面：选表 / 填条件、看进度、停止、继续、重试、取消测试单、下载 |
| `composables/useReportRuns.ts` | 最近几次运行和服务器同步：有在跑的每 2 s 轮询，按版本只取变过的来源 |
| `utils/reportCaseSheet.ts` | 读表、把结果写回原表（**exceljs**，用到时才加载） |
| 后端 `com.rescue.reportrun` | `ReportRunController`（`/api/report-runs`）→ `ReportRunService`（后台任务、重启恢复、提醒）→ `TrialOrder`（逐个城市 × 项目试着建单）、`ReportSteps`（派单 / 报备 / 取消）、`ReportRunStore`（表 `report_run`，启动时建） |
| 后端 `multiorder/OrderSubmitter` | 真正提交建单、没收到结果时按车牌找，和多订单发起共用（见 orders.md「后台发单」） |

### 报备用例批量

上传《报备来源用例.xlsx》这种表，按「按来源汇总」**一个来源建一单** → `agent-assign` 派给救援机构（默认 1057）→ 按「按来源明细」该来源的每条
一级/二级/场景跑模拟报备（`ReportSimulationService`，「同步到平台」默认开）。

- 表在浏览器里解析，来源、用例和**原表文件**一起存到服务器；下载时取回原表，只改「订单号 / 建单派单结果」（汇总）、「订单号 / 本地报备 / 平台提交结果」（明细），其它格子和样式不动。
  列**按表头名**找，回写列存在就复用。**已有订单号的来源不重跑**，下载的结果表可以再上传接着跑；没有订单号的来源，表里上一次留下的报备结果不算进这一次。
- 传了一直没点开始的表，再传一张就替换掉，不占那 10 次。一张表最多 500 个来源、5000 条用例、5 MB。
- 模拟报备按名字找**本地**场景（`/api/report/config`），带上建单实际用的 `rescueType`，平台那边由后端再按名字匹配。

### 新增报备

选一个来源（客户名录下拉，也可手输编号）→ 建一单 → 派给救援机构 → 从平台 `listCategoryByCompanyIdForApp?companyId=<来源>&rescueType=<订单实际服务类型>`
的场景里凑满 N 条——每轮洗牌依次取，场景不够就轮流重复（大多数来源平台只给 1~2 个场景，以前按「不重复」取，条数填多少都只报 1 条）。
**手选了场景时每个选中的场景至少报一次**，条数 = max(N, 选中数)（曾经只取 N 条，1069 全选 40 个、N=2 只报了 2 条）。

报备走 `ProblemReportRecordService.submit`：不经本地场景、不写 `report_record`，本地没有同名场景也能报，返回值就是平台结果说明。
页面上的场景预览按故障（1）拉；建成事故单时后端按事故单适用的场景来。

### 建单兜底（`TrialOrder`）

平台按来源配了开通城市和救援项目，同一个南京地址有约 1/3 的来源建不了单。所以逐个「城市 × 项目」试（36 城 × 故障搭电 → 故障换胎 → 故障拖车 → 事故拖车，
来源名里带的城市 / 省份优先）：「此城市尚未开通救援」换城市，「未开通的救援项目」把该项目从候选里去掉，其它错误（免费次数上限、缺起保日期、没有救援权益）直接记原因跳过。
事故单要带 `accidentNo`，以前没带，平台一律不收。2026-10-10 用 133 个来源实跑：80 个能建单，剩下 53 个 36 城 × 4 项目全不通，属平台配置。

### 停、接着跑、重启

- **每一步先存库再动平台**：建单前存「这次提交的内容」（`report_run.attempt`），交报备前把那条记成「提交中」。
- 停止：手上这一步做完就停。「继续」从停下的那条场景接着，已经报过的不再报。
- 后端重启后自动接着跑。正在建的那单**先按车牌到平台找**，找到就认回单号，确实没有才重建。正在提交的那条报备查不出结果，标「结果不明」，要人到平台核对，**不自动重交**；
  没开「同步到平台」的只在本系统模拟，直接重跑那条。
- 没收到平台结果的建单也算「建单失败」，但记着那次提交（`Source.unsure`）：点重试时先到平台找它，找不到才重建。平台订单删不掉，不能盲目重发。
- 派单没收到回答时查一眼订单现在归谁，已经归这家的算派好了。没派出去的单平台不收报备，算「没跑完」，「继续」时先补派。
- 平台整个有问题就停下，剩下的留着，原因写在 `job.message`：连不上 / 没反应马上停；连续 3 个来源没收到结果、连续 3 单派不出去、连续 3 条报备交不上去也停。
- 每个用户每个页面同一时间只能跑一批；两个页面互不影响。
- 跑完记一条操作记录（`report_run` / `report_cancel`），不在这个页面时右上角提醒，点了回到对应页面。

### 取消测试单

`POST /api/report-runs/{id}/cancel-orders`：把这一次里有订单号的单都取消（4 单一起做，用客服账号，和 AI助手的取消同一条路 `OrderClosing`）。只由用户自己点，不会自动取消。
下面这些跳过并写明原因：已完成 / 空驶的；**备注里没有「报备用例批量自动建单」/「新增报备自动建单」的**（上传的表里可能填着别的单号，靠备注认）；本系统正在模拟的。
平台回了成功但状态没变成 40 的算失败。取消过的来源「继续」时不再报。

测试：`ReportRunServiceTest`、`TrialOrderTest`、`OrderSubmitterTest`。2026-12-23 用假平台 + 临时后端 + 浏览器实测：建单、报备、取消途中 `kill -9` 后端，都接得上、不重复；
133 个来源、205 条用例的真实表格跑通，下载的表除结果列外一格不差。

## 平台报备配置（ReportSceneView `/report-scene` 的「平台配置」页）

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
