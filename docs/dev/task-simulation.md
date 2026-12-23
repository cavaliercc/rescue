# GPS 模拟任务（TaskService）与 H5 模拟

> 从 CLAUDE.md 拆出（2026-12-03），内容原样保留；CLAUDE.md 里只留要点和索引。

## TaskService (GPS Simulation)

`TaskService` runs **many concurrent tasks**, keyed by `taskId` (`TASK_<epochMillis>`) in an in-memory `ConcurrentHashMap<String, TaskContext>` and mirrored to the `rescue_task` table. Each task walks a list of route points, calling `ExternalRescueApiService.reportLocation()` once per `intervalSeconds` via a shared `ThreadPoolTaskScheduler` (`TaskSchedulerConfig`). State per task: `idle → running ↔ paused → stopped/completed`.

代码分在 `com.rescue.service` 的几个类里（都由 `TaskService` 建，不是单独的 Bean）：

| 类 | 管什么 |
|---|---|
| `TaskService` | 对外的入口（启动 / 暂停 / 继续 / 停止 / 续跑 / 查状态和日志）、逐点上报的节拍、存库和重启恢复、过程中报备 |
| `TechnicianFlow` | 签收 → 到达 → 开始 → 完成（三种通道）、照片闸门、停止点、完工轨迹上传 |
| `AutoDuty` | 车辆位置上报，自动上班 / 下班 |
| `StageHooks` | 步骤钩子（「到达时报备」这类） |
| `TaskStatuses` / `TaskContext` / `AppTrack` | 拼状态 / 内存里的一个任务 / 完工整段轨迹 |

- **Persistence & restart**: `start`/`pause`/`resume`/`stop` and every report tick write status + `currentPointIndex` + serialized `logsJson`/`routePointsJson` to `rescue_task`. On boot, `@PostConstruct init()` reloads all rows with `status='running'` and reschedules them, so tasks survive a restart.
- **taskId vs workId**: lookups (`getStatus`, `getLogs`, pause/resume/stop) accept either the internal `taskId` or the external `workId` — active tasks are searched first, then the DB. Only one active (running/paused) task is allowed per `caseId`.
- **Auto technician flow**: when `autoTechnicianFlow=true` (requires `workId`), the task auto-fires jisSign on start, then jisArrive / jisStart / jisComplete as route progress crosses 25% / 50% / 100% (`triggerSign/Arrive/Start/Complete`, each with one retry via `tryWithRetry`). A technician can only hold **one** in-flight task on the external platform (`技师已经有执行中的任务，不能同时签收其他任务!`), so two concurrent auto-flow tasks sharing a jisId will strand all but the first at 供应商已调度 — which is why the batch page rotates technicians and caps a batch at the number of available ones.
- **Photo upload during the rescue**: `uploadPhotos=true` (column `rescue_task.upload_photos`) uploads each step's photos after jisSign/jisArrive/jisStart and gates the next jis* on them (see 救援中分步上传). Existing databases need `ALTER TABLE rescue_task ADD COLUMN IF NOT EXISTS upload_photos BOOLEAN DEFAULT FALSE;` — `db/*.sql` only runs on a fresh Postgres volume.
- **Channel (APP / H5)**: `rescue_task.channel` picks how the technician side talks to the platform. `APP` (default) is everything above — App token, `ExternalRescueApiService`. `H5` reuses the exact same scheduler / route-walking / 25-50-100% triggers / photo gating / restart recovery, but位置上报 and the four jis* steps go through `H5RescueApiService` instead (see 「H5 模拟」). `isH5(entity)` is the one switch; nothing else in the loop changes.
  `KEFU` is APP with the four jis* swapped for the customer-service 「调度介入」 (`KefuIntervene` → `POST rms/jisSign|jisArrive|jisStart|jisComplete`
  `{caseId, taskId=workId, jsStatue, dataTransMethod:0, remark}` with the **客服账号** token, -999/401 → re-login once). Those endpoints do not
  check the signer, so a technician without an App account can be walked 22→30→32→34→36 (2026-12-02, 2612022700001 / 技师王).
  The task carries no technician token: GPS goes out tokenless, photos with the operator token.
  Two platform extras (from v3.0 `intervene-modal.vue`, handled in `KefuIntervene`): **人保系订单的到达要先有现场照**——平台回
  `[-1] 没有现场照片，不允许进行到达操作` 时 `CaseFileService.uploadLiveImage` 先传一张（`oms/caseFile/uploadLiveImage`，multipart，
  `fileType=13101` + 拍照时间 / 技师 / 区域 / 救援地址坐标），等 3 s 再带 `handleTime` + `rescueRealAddress*` 重点到达。
  2026-12-03 实测：1129 车友部落（2612032700006）要，5489 飞马（008）不要，所以是「被拒才补」而不是照前端的人保系名单；
  App 通道（胡伟，5478 的 007）根本不要。**代驾单（rescueType=9）完成**带 `transferVehicleGpsKm`（模拟路线里程）——建不了代驾单，未实测。

## H5 模拟（TaskH5View `/task-h5` + TaskService 的 H5 通道）

和单任务模拟跑一样的流程，但**技师端全部走技师 H5 页面（`jisH5`）那套接口**，身份不是技师 App token，而是
**H5 链接里的 id + 任务级设备号 + 短信验证码**。为什么要单独一条路：H5 是发给「线下技师」用的，签收要短信验证码，
没有 App token。

**接口契约**（`H5RescueApiService`，2026-11 实测）：
- openApi/H5 调用（getOrderInfo / 验证码 / 设备号 / jis* / uploadJisPosition / getSampleImageAndCasePicture）
  **不带 token**，只要 `from-where: didisosJisH5` 头。
- POST body 要 `JSON → base64 → text/plain`；GET 不编码。成功响应 `retCode==1`；带 `data`（字符串）时是 base64 要解码
  （getOrderInfo / 取照片清单有 data，jis* / uploadJisPosition 的成功响应是纯 `{retCode,retMsg}` 无 data）。
- 验证码校验 / 设备号校验（`checkMobileVerifyCode` / `checkCaseIdDeviceNumber`）用**普通 JSON**（不编码）。
- genH5Link（`rms/openApi/H5/genH5Link/{rescueType}/{caseId}/{caseFromOrgId}/{caseToOrgId}`，明文 JSON）与派线下
  （`rms/offline/*`）是**坐席**接口：用运营 esb-token、普通 JSON、不带 from-where，token 失效自动强刷重试一次。

**关键：普通 dispatch 不行，必须「派线下」。** 用 `supplierDispatch`（单任务模拟那条）调度后，`getOrderInfo` 一直回
`[-1] 订单尚未调度`。H5 这条要用 `rms/offline/supplierDispatchExecutive`（首调，无 taskId）/ `orgDispatchUpdate`（改调，带 taskId），
**都带 `executeFlag:"3"`**（H5 执行方式）。派完 `getOrderInfo` 立刻可用。

**验证码只有签收这一次需要**，且响应不含码（靠真实短信，测试号 18912979138）。`checkMobileVerifyCode` 成功后设备号
与该单绑定，之后到达/开始/完成/GPS 只要 `checkCaseIdDeviceNumber`（不再要码）。所以 **H5 模拟是「签收半自动」**：
前端发码 → 人填码 → 启动；设备号由后端**任务级**生成（`h5sim-<uuid>`）并入库，之后每步都用它。

**启动**：前端（`TaskH5View`）准备阶段 查单 → agent-assign（`caseStatus<10` 才派）→ 派线下（executeFlag=3）→
genH5Link 拿 `h5Id` → 查救援任务号 `workId`（传照片用；`uploadPhotos = 开关 && !!workId`，**取不到 workId 照片开关直接关**）。
查 workId 走 `GET /api/external/rms/task-list/{caseId}`，这个代理和订单查询一样走 `ExternalCaller`——前端准备阶段不带 token，
**靠后端自动补缓存坐席 token**；曾经它是手写 try/catch、不带 token 就回「请求头缺少esb-token」，于是 workId 一直空、H5 单从不传照片。
然后发码拿 `sno`、人填 `verifyCode`，调
`POST /api/task/start`（`channel:"H5"` + `h5Id`/`jisPhone`/`verifyCode`/`sno`/`workId`/`uploadPhotos` +
`autoTechnicianFlow:true` + routePoints）。后端 `start()` 里 H5 的 `triggerSign` 在启动时
`checkVerifyCode → checkDevice → jisSign` 一次做完（验证码/sno 只在 `TaskContext` 里，不入库），之后 GPS + 25/50/100%
自动到达/开始/完成。jisComplete 要的 `rescueCategory` 从 `getOrderInfo` 的 `rescueCategoryList` 取一次后缓存。

**非拖车单（无目的地）跑路线**：搭电/换胎/送油等项目在平台上没有目的地，预览路线时就近随机一个终点——
和多订单发起造目的地同一套做法，`pickDestination` 已抽到 `utils/amap.ts` 两处共用（按「随机终点里程」默认 5 km 从救援点
反推、驾车路径校正到 ±15%）。终点只进 GPS 轨迹和 `/api/task/start` 的 `destination`，**不回传平台**（那单在平台上
依旧无目的地）；预览按钮只要有救援起点就能点，随机终点在路线信息上标「随机终点」tag。订单自带目的地（拖车）时照旧用真实终点。

**照片走 H5 自己的清单**：`uploadPhotos=true` + 有 `workId` 时，分步上传（复用 `CaseFileService.uploadStepPhotosAsync`）
对 H5 通道用 **`getSampleImageAndCasePicture/{h5Id}`**（按 h5Id 直接返回这单每步要拍什么，含 stepIdx/pictureType），
而非 App 的 `getRescueSampleImage?companyId=2200&rescueCategory=`；`caseFromOrgId` 从 `getOrderInfo` 取。上传仍走
`oms/caseFile/uploadImageAndDrawWatermark` + `from-where` 头，H5 任务没 token 就**回退坐席 token**（已验证能传）。
**空驶照（pictureType=207）正常完成流程不传**——它是技师放空/空驶结算才拍的，H5 页面处处 `!== PictureType.KongShi`
排除它，分步上传里一并排除。实测拖车单：到场 3 张（现场照2/人车合影202/行驶证4，stepIdx=2）+ 施救 4 张
（背车上101/门头108/背车下102/确认书3，stepIdx≥3），jisComplete 不强制照片。

**jisComplete 不强制照片**：那堆必拍照只是 H5 页面前端的校验，后端完成接口不卡，所以模拟即使不传照片也能走到 36 已完成。

**老库迁移**：`db/rescue_h5.sql`（ALTER 都是 IF NOT EXISTS，给 `rescue_task` 加 `channel/h5_id/device_number/jis_phone`），
文件名排在 `rescue_case.sql` 之后。`TaskController` 手工映射 `channel/h5Id/jisPhone/verifyCode/sno`（加字段两边都要改）。

**已实跑验证**（2026-11-03）：订单 2611032700003/004 经 `TaskH5View` 的完整流程走到平台 36 已完成——
H5 验证码签收、GPS 上报、到达/开始按 H5 清单自动补拍、完成；004 确认空驶照(207)被跳过（施救照 4 张而非 5 张）。
测试建的 2611032700001/002/003/004 都是 H5 联调用的测试单，现已全部 36 已完成，可忽略（平台订单不支持删除）。
