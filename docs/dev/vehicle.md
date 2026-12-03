# 供应商车辆管理

> 从 CLAUDE.md 拆出（2026-12-03），内容原样保留；CLAUDE.md 里只留要点和索引。

## 供应商车辆管理（SupplierVehicleView `/vehicle-supplier` + PlatformVehicleView `/vehicle-platform`）

按《供应商车辆管理0821.docx》做的两个页面，**数据来自 SOS 平台**（`/api/oms/vehicle/manage/*`），
经后端 `VehicleManageController`（`/api/external/vehicle/**`）代理——前端不能直连（跨域 + 坐席 token 缓存在后端），
转发逻辑与 `ExternalOrderController` 一致：缓存 token、401 刷新重试一次。

**路径前缀是 `/api/oms/`**，不是 `/api/`（接口清单里写成 `/api//vehicle/...` 的那个位置实际是 `oms`，照写会 404）。

| 前端 | 外部平台 | 说明 |
|---|---|---|
| `POST /list` `/list-by-manage` | `vehicle/manage/list` `listByManage` | 供应商视图 / 平台视图 |
| `GET /detail/{vehId}` | `vehicle/manage/detail/{vehId}` | 详情才有 `policyList` + `fileInfos` |
| `POST /add` `/modify` | 同名（**multipart**，发 JSON 会 404） | 见下方「写接口」 |
| `POST /approve` | `vehicle/manage/approve` | `approveStatus` 3=通过 1=不通过（必带 `rejectReason`） |
| `GET /delete|disable|enable/{vehId}` | 同名 | |
| `POST /expire/count` `/expire/annual-inspect` `/expire/insurance` | `expireReminder/*` | count 认 `companyId`（全平台 7421 → 某供应商 5） |
| `GET /wait-approve-count` | `vehicle/manage/waitApproveCount` | |
| `POST /company-list` `/dict` | `company/rescueCompanyList` `getDictItemList` | |

**语义以平台自己的前端为准**（`~/.openclaw/workspace/rescue/web-refactoring/v3.0` 的 `src/views/order/vehManage/`
与 `src/api/oms/vehManage.ts`，那是这套接口的真实客户端）：
- `approveStatus`：**0=未更新 1=待审批 2=被退回 3=审批通过**（v3.0 `CommonModule.getStatusParams`），
  审批动作 **2=不通过 3=通过**。
  ⚠️ 线上数据看着像反的：`approveStatus=1` 的 vehId 14783 带着 `rejectReason`「不通过的理由」和 `approveTime`，
  而 `approveStatus=2` 的 vehId 4485 两者皆空。按 v3.0 走能自洽（退回动作写 2、被退回列表查 2），
  14783 更像是「退回后重新提交、退回原因没清」的旧数据。**若平台页面显示与本系统的子页对不上，先怀疑这里。**
- `expireType`：`1`=年检 `2`=保险 **`3`=全部**（平台原生支持全部过期，不需要自己合并两次查询）；
  列表出参另有 `expireTypeDesc`。**过期是平台算好的**，前端不再本地推导日期（原来的 `expiryOf` 已删）。
- `policyType`：1=交强险 2=商业险 3=货物险；`fileInfos.fileType`：1=车辆照片 2=行驶证正本 3=行驶证副本。
- `retCode=4098` 是**「未查询到满足条件的数据」= 空结果不是错误**，`VehicleManageController` 把它按成功放行并置 `empty=true`，
  否则五个子页只要没数据就弹红色报错。
- 列表筛选全部走服务端：`vehNo`（模糊）、`companyId`、`rescueCategory`、`approveStatus`、`expireType`。
- **字典为准**：车型走 `RESCUE_VEH_TYPE`（只有 6 种：小型救援车/平板拖车/中型救援车/重大型救援车辆/电动车/代步车，
  与文档的 8 类车型对不上，以平台为准），服务项目走 `RESCUE_CATEGORY`（49 项）；车牌颜色平台是自由文本。
- **身份**：配置里的坐席是运营代理商（江苏亿科达迪迪），不带 `companyId` 时列表返回全平台 7432 辆，
  所以供应商页顶部有「当前供应商」选择器（存 `localStorage.vehicle_company_id`），平台页则按省市区 + 供应商筛选。

**写接口**：`add`/`modify` 只接受 multipart（发 JSON 会 404）。前端仍发 JSON，由 `VehicleManageController.multipart()`
转成表单——`fields` 平铺为表单项、`photos` 交给 `VehiclePhotoService` 生成占位 PNG（`BufferedImage`，不依赖静态资源）。
拼法照抄 v3.0 `VehicleFormModal.vue` 的 submit（`utils/vehicleMapper.ts` 的 `toWritePayload` 是唯一改动点）：

- 基础字段平铺：`vehNo` `vehVinNo` `vehType` `vehPlateColor` `vehOwnerType` `ownerName` `companyId`
  `vehTon` `annualInspectExpireDate` `hasSpecialQualification` `rescueCategory`（逗号串）
- **车辆编号就是 `vehId`**，新增时由平台生成、不提交；编辑才带
- 保单走 **`policyListJson`**（`JSON.stringify([{policyType,policyNo,insuranceBeginDate,insuranceExpireDate}])`），
  不是 `policyList[i].xxx` 索引形式
- 证照 part 名固定：`vehFile`(车辆照片) `mainFile`(行驶证正本) `copyFile`(行驶证副本)
  `jqFile`/`syFile`/`hwFile`(交强险/商业险/货物险保单，仅投保时传)
- **代理商视图要附带 `provinceCode`/`cityCode`/`countyCode`**（取自 `rescueCompanyList`）——本系统的坐席就是代理商
- 平台**没有单独的「提交审批」接口**，`add`/`modify` 本身即提交，前端不发 `approveStatus`

**已实跑验证**（2026-08-31，一键造数往 companyId=1057 造了 8 辆，vehId 14792/14793/14807-14812）：
读回 vehId 14807 的详情确认三处拼法都对——3 条保单全部落库（保单号仍是造数生成的
`J2027…/P2026…/H2025…`）说明 `policyListJson` 正确，保单与证照的 `policyUrl`/`fileUrl` 都有值说明
`jqFile`/`syFile`/`hwFile`、`vehFile`/`mainFile`/`copyFile` 六个 part 名正确。
**新增后车辆落在 `approveStatus=0`（未更新）**，不是直接进待审批。

新增/编辑弹窗按平台表单编排成四段——**车辆基本信息 / 保单信息 / 年检信息 / 其他**，右侧六个附件槽位；
保单切「无」时，该险种的字段与对应的保单附件槽位一起隐藏（与 v3.0 同步）。
未上传的槽位显示「提交时生成」，因为证照是后端生成的占位图，不做真实选文件。
表单最上面是「供应商信息」段，里面是可手工录入的 **`companyId`**（默认带入页面上选中的供应商，
按 id 回显名称核对；提交时的 `provinceCode/cityCode/countyCode` 也按它反查），所以能把车建到别的供应商名下。
新增时「车辆基本信息」标题栏有 **一键生成数据**（`makeDraft` 填满整张表单，车牌前缀跟随当前供应商所在地市），
生成后每个字段仍可手改再提交——与批量的「一键造数」不同，它只填表不提交；编辑已有车辆时不显示该按钮。

**一键造数**按「车辆信息新增」表单的字段生成后逐条 `POST /add`：车型/服务项目取平台字典，
年检与保单日期按临期/过期比例分布，六张证照由后端生成占位图。
**目标供应商在弹窗里手工录入 `companyId`**（可点「用当前供应商」带入页面上选中的那个，并按 id 回显名称核对），
所以能把数据造到与当前浏览视图不同的供应商名下。

前端文件：`api/vehicle.ts`（接口 + 平台字段类型）、`utils/vehicleMapper.ts`（平台字段 ↔ 页面模型的唯一映射处）、
`stores/vehicle.ts`（字典 / 供应商名录 / 提醒计数；车辆列表服务端分页，不进 store）、
`components/vehicle/VehicleTable.vue`（两侧共用，服务端分页）。注意 `console.css` 把 `--el-table-tr-bg-color`
设成了透明，固定列会透出下层文字，组件里用 `--vt-cell-bg` 补了不透明底色。
