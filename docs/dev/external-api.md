# 外部平台对接（SOS 平台 API、照片上传、自动登录、手动令牌、订单状态码、双令牌）

> 从 CLAUDE.md 拆出（2026-12-03），内容原样保留；CLAUDE.md 里只留要点和索引。

## External API Integration

`ExternalRescueApiService` calls `sos.jsecode.com` using `RestTemplate`. All calls forward the `X-Esb-Token` request header as `esb-token` to the external service. Responses use `retCode`/`retMsg` (not `code`/`msg`), and the single place that decides success is `ExternalRetCode.isSuccess`: **only `0` and `1` are success** (every observed success is `retCode=1` / `Operate Successful!`). Do not go back to "`>= 0` means success" — `retCode=10001` 「任务状态已变更，请刷新列表」 is an *error* that slipped through that rule and made `jisArrive` report success, marking the task `arrived` while the platform had moved on.

`ExternalOrderController` directly uses `RestTemplate` (not `ExternalRescueApiService`) for order query/create endpoints. Network errors (timeout, unreachable) return structured Chinese error messages suggesting `HTTP_PROXY_HOST`/`HTTP_PROXY_PORT` if the external service is unreachable.

`supplierDispatch` carries **`realRescueCategory`（实际救援项目）and the platform overwrites the case's
救援项目 with it**, so it must always be the case's own `rescueCategory` read back from the order
(`OrderSimulation` reads it off the queried order, `useTaskOrder.rescueCategoryOf` uses
`orderSummary` and re-queries when the order has not been looked up yet). The batch dialog's 调度项目 select
(`SimOptions.dispatchCategory`) is the deliberate override: 保持订单原项目 (the default) keeps each order's own
project, picking a category means intentionally rewriting it on the platform. Both used to send a fixed value — the batch page sent
the page-level 生成条件, `TaskView` a hard-coded `'1'` — which silently turned 搭电/换胎 cases into 拖车 on dispatch.
`agentAssign` only sends caseId + rescueOrgId and never touches the project.

**Auto image upload** lives in `CaseFileService`. The required set is **per 救援项目**: `queryCaseInfo` reads
`caseFromOrgId` **and `rescueCategory`** off `queryOrderByCaseId` (after dispatch that field already holds the
project actually dispatched, see `realRescueCategory` above) and passes the category to `getRescueSampleImage`
— measured on 2026-08-26: 拖车 `1` → 7 required (`2,202,4,101,108,102,3`), 换胎 `2` → 6 (`…,104,105,…`),
搭电 `3` → 8 (`…,501,10301,10302,502,…`) — those are the **default** lists. Since 2026-12-04 `companyId` is the order's own
org (`caseToOrgId` when order `rescueType=2`, else `caseFromOrgId`, same as platform v3 `fill-photo-modal`); orgs with their own
config get it (1016 江苏人保 拖车 → 12 required: `131,13101,202,2,501,400,101,10100,132,108,102,3`), others fall back to the
default list (what the old hard-coded `2200` returned). `rescueResult=36` stays fixed — measured to have no effect on the list.
A project whose config has no `requiredFlag=1` entry returns 「没有必传照片，无需上传」 instead of throwing.
For each required sample-image type it picks a **random** file from `external.rescue.photo-dir` (default `/app/photo`) and uploads it to `oms/caseFile/uploadImage`, sleeping 3 s between images to stay under the platform's rate limit — so one case takes ~30-40 s. That dir is a bind mount → host `./photo/` (see `docker-compose.yml`), so adding/removing images takes effect immediately without rebuild/restart. Caveat: it uses `listFiles()` with **no extension filter** — keep only real images in `photo/` (a stray `.DS_Store`/dir could be randomly selected and fail the upload). The default path only resolves inside Docker; running natively, override `external.rescue.photo-dir`.

The manual `POST /api/external/caseFile/autoUpload` (单任务模拟's 自动上传照片 button) still uses the old `caseFile/uploadImage` all-at-once path.

**救援中分步上传**（`uploadPhotos=true` + 自动技师流程，`CaseFileService.uploadStepPhotosAsync`）follows the technician App
(H5 `app-signed.vue`): each config entry has `stepIdx/totalStep`, and the App gates each action on the previous step's
required photos — step 1 before 到达, step 2 before 开始, steps 3…N before 救援完成. Since 2026-12-04 the simulation matches
that (it used to upload step 1 right after jisSign at the origin, and steps ≥3 all at jisStart): at 25 % progress it uploads
**step 1** (e.g. 1016 到达里程照/到达现场照) at that point, then jisArrive → **step 2** (现场/人车合影/车架号…) → at 50 % jisStart →
**step 3** (上板/施救) → at the route end **steps ≥4** (目的地里程照/到达终点照/卸车/确认书) → jisComplete.
`TechnicianFlow.advanceTechnicianFlow` **does not fire the next jis* until the previous photo job is done**; `arrivePhotosQueued` /
`finishPhotosQueued` (in memory) stop re-uploading on later ticks. `fileTime` uses `PlatformTime` (Beijing; the container is UTC).
If the route ends while photos are still uploading, the task stays `running` (≤15 min) so batch waves don't release the technician early.
**Upload endpoint (since 2026-12-04)**: App-channel tasks (not H5 / not KEFU, `StepUpload.jisId` set) upload like the real App via
`POST oms/caseFile/appUploadSingleImage` (multipart, **no `from-where` header**): `imgFile, caseFromOrgId, caseId, taskId, fileLon,
fileLat, gpsType=wgs84, fileTime, fileInfo`(= app-login `client-name`)`, fileType, operId`(= technician acctId = jisId)`, thirdImgType,
fileFromClient=Android, aiCheckPoints=""` — field names from the platform OMS swagger, matched 1:1 to a real iOS log (2612042700008,
shown on the platform as `fileFromClient=iOS(即拍即传)`). Then, like the App, `GET oms/aiImageRecognition/caseAiImgRecognition/{caseId}/{fileId}`
(skipped for 确认书 `3`; fileId parsed from the upload response). If the App upload is rejected/throws it **falls back to the H5 upload** below.
**Whole-track upload after completion (since 2026-12-04)**: after a successful jisComplete on an App-channel task
(not H5, and not KEFU: 客服执行 has no technician phone, so no positions at all), `TechnicianFlow.uploadAppTrack` → `ExternalRescueApiService.uploadAppTrack` posts
`POST oms/addRescueAppPosPoints` (JSON, technician token) like the real App does right after 完成: `caseId, taskId`(workId)`,
kilomiles`(haversine over the reported route, km, 2 dp)`, posPointsSignToArrive, posPointsArriveToFinish`; each point
`{lat, lon, type:"unknow", time, ang:-1, speed:-1}` in WGS-84 with Beijing time (report logs are server-local/UTC). The split is the
reported-point count when jisArrive succeeded (in memory; falls back to 25 %). Failure is only logged.
The real App's request was truncated in our log, so `posPoints / gpsList / mileType / pathPoints / handleTime` are not sent.

H5 / KEFU tasks keep the H5 upload: Upload goes to H5's `oms/caseFile/uploadImageAndDrawWatermark` with the technician App token, the current GPS point
converted from the route's GCJ-02 to **WGS-84 (`gpsType=wgs84`, like the real App) with ≤3 m random drift**
(`CaseFileService.toPhotoWgs84` + `util/CoordUtil`; the platform's `getAddressByLonLat` resolves wgs84 to the same address as the
GCJ point, verified 2026-12-04), `getAddressByLonLat` address and `fileTime`; it **requires header `from-where: didisosJisH5`**.
Progress is exposed as `photoMessage` in task status (in memory only). Verified 2026-10-29 on 2610292700008 (拖车, 3+4 photos,
ended 36 已完成); uploading step-2 photos at 供应商已调度 did not change the case status. Note the test platform returns the
image pixel-identical — no watermark is actually drawn, so `photo/` assets keep their original watermark.

`ExternalAuthController` (`/api/external/auth/*`) is a **server-side auto-login proxy** so the frontend rarely needs to hand-enter a token:
- `POST /login` runs the external 3-step operator login (fetchVerifyCode → getPublicKey → `v2/login` with the password SM2-encrypted by `Sm2Util.encryptC1C3C2`) and caches the result per `loginName` for `token-ttl-minutes` (default 60). `POST /refresh` (or `forceRefresh=true`) forces a re-login. Verify code is fixed (`1234` in test).
- `getCachedToken()` / `getCachedToken(true)` expose the cached operator token to other beans. `ExternalOrderController` calls it for order query/create and retries once with a forced refresh if the external call rejects the token — so `X-Esb-Token` is auto-supplied when the client omits it.
- `POST /app-login?tech=hu|chen` performs the technician **App** login (single POST to `/api/auth/v2/appLogin`); a password in config is either plain text (SM2-encrypted at login with the web `openApi/getPublicKey` key) or SM2 ciphertext copied from an App login request (a long hex string, forwarded verbatim); the token is not cached. An account whose login name, password, `appUUID` or `deviceToken` is missing is not tried. **Each technician must send their own `appUUID`/`deviceToken`** (`app-uuid-2`/`device-token-2` for the second one): the platform keeps one App session per device, so logging two technicians in from the same device identity silently invalidates the first one's token and every later jis* call answers `[-999] 无效的token凭证`. Technicians beyond hu/chen (usually at other rescue companies) go in `app-login.techs` / `EXTERNAL_RESCUE_APP_TECHS` as `loginName,appUUID,deviceToken[,plainPassword];…` (`?tech=` takes the lower-cased login name, e.g. `dd@1035`); their password defaults to `EXTERNAL_RESCUE_PASSWORD` and is SM2-encrypted at login with the web `openApi/getPublicKey` key, which the App login accepts (verified 2026-12-07).
- All external calls retry transient failures (timeout/unreachable **and** truncated large-response extraction errors) up to `MAX_RETRIES` with linear backoff; HTTP 4xx/5xx are not retried.

**手动令牌**（自动登录用不了时）：顶栏「令牌」按钮 → `components/layout/TokenSettingsDialog.vue`，贴一个从平台网页
F12 复制的 `esb-token`。两个槽位：`operator`（坐席，`getCachedToken()` 的所有调用方）和 `supplier`
（报备账号，`getSupplierToken()`，只用于 `problemReport/record/add`）。**填了就优先用、完全不走自动登录**——
`getCachedToken(true)` 也回手动令牌（被拒的可能是前端带来的旧头令牌），`/login` `/refresh` 直接回它并带 `manual:true`；
清除才恢复自动登录。`ExternalCaller` 遇 401 且在用手动令牌时**不重试**，标 `rejectedAt` 并提示去顶栏换，
顶栏每 60 s 拉一次状态，被拒就变红。`/manual-token/verify` 拿令牌调一次 `oms/getDictItemList` 判断平台认不认。
令牌存在 `app_setting` 表（`ManualTokenService` 启动时 `CREATE TABLE IF NOT EXISTS`，老库不用手工迁移），重启不丢；
后端会清洗粘贴值（去引号 / `esb-token:` 前缀 / `Bearer `），状态接口只回首尾几位。前端保存 / 清除后会同步
`localStorage.esb_token` 并发 `esb-token-changed` 事件（`stores/externalToken.ts` 的 `onEsbTokenChanged`）：
单任务模拟 / H5 / 订单发起页各自缓存了一份令牌放进 `X-Esb-Token`，头令牌比后端手动令牌优先，所以它们要跟着换。
⚠️ 手动令牌只解决「登录拿不到令牌」：2026-11-20 前后这台服务器上的后端连 `sos.jsecode.com:443` 都 connect timeout，
网络不通时令牌填了也没用，`verify` 会直说「连不上平台」。2026-11-29 实测已恢复（自动登录 + 查单正常）。

Credentials and App-login device params live under `external.rescue.auth.*` / `external.rescue.app-login.*` and come from `.env` only
(`EXTERNAL_RESCUE_PASSWORD`, `EXTERNAL_RESCUE_APP_PASSWORD`…): nothing sensitive may have a default in the repo, `NoBuiltInCredentialsTest` checks it.
没配密码的账号**不会去平台试登**（平台会记失败次数、可能锁账号），直接回「没有配平台账号 … 的密码」。换密码的步骤见 operations.md。

**`TaskController` note**: manually maps raw `Map<String, Object>` body → `TaskStartRequest` setters. When renaming/adding fields in `TaskStartRequest`, update `TaskController` setters too.

## RescueCase Status Codes

`caseStatus` values from the external platform. **Verified** against live data on 2026-08-25 —
36 orders pulled through `POST /api/external/order/query` plus one case walked to completion:

| caseStatus | caseStatusName |
|---|---|
| `0` | 未派单 |
| `10` | 已派单，等待救援 |
| `20` | 供应商已签收（2026-10-09 实测，`supplierDispatch` 在此状态下可调用） |
| `22` | 供应商已调度（2026-10-09 实测，`supplierDispatch` 成功后） |
| `25` | 救援中（2026-11-29 在订单列表里看到；2026-11-30 实测技师签收 + 到达后就是 25） |
| `35` | 救援失败（2026-12-23 在订单列表里看到，三个月只有 1 单） |
| `36` | 已完成 |
| `38` | 空驶（2026-11-29 在订单列表里看到） |
| `40` | 已取消 |

**Unverified**: the supplier/technician intermediate steps (供应商签收 / 已调度技师 / 技师签收 / 到达 / 开始)
have their own codes, but none could be observed — no order sat in one of those states at the time, and the
`rescue_case` table is empty because the inbound callback is unused. An earlier version of this table listed
`20/30/40/50/60/70` for them; that guess is known wrong for at least `40` (已取消, not 技师已签收) and `70`
(完成 is `36`), so treat the remaining numbers as unknown and read the real value off an in-flight order
rather than trusting a remembered one.

What the code actually branches on: `useTaskOrder.query` and `OrderSimulation` treat `< 10` as "needs
agent-assign" and `< 22` as "needs dispatch" (it used to be `<= 10`, which skipped dispatch for a case
sitting at 20 供应商已签收 — every jis* then failed with `[供应商已签收->…：错误的操作流程]`); nothing else keys off a specific numeric status, and every
status *shown* to the user comes from `caseStatusName`, not from a local lookup table.

## 订单列表（`queryOrderManage`）

`POST /api/external/order/query` 把请求体原样转给平台的 `/api/order/queryOrderManage`。下面都是 2026-12-23 只读实测，状态那条拿 3 个月 2595 单逐页翻完核对过。

- **返回** `{list, totalNum, curRecordNum, nextStartRow}`，新的在前。总数字段是 **`totalNum`**，没有 `total` / `totalCount`。
- **分页**：`startRow`（从 0 起的行号）+ `maxSize`。耗时跟着返回的行数走（约 9 ms 一行，500 行 4.5 s，1 行 0.2 s），只要总数就用 `maxSize: 1`。
- **状态**是一段区间：`beginCaseStatus` ~ `endCaseStatus`，空串 = 不限。`caseStatus` / `caseStatusList` 会被忽略，结果和没带一样。
- **地区**：`rescueProvinceCode` / `rescueCityCode` / `rescueCountyCode`，填了几级就以最细的那级为准。约四成的单（来源 1208，浙江）只登记到省，按市、区查不到。
- 还认 `vehNo` `userPhone` `caseId` `caseFromOrgId` `caseToOrgId` `rescueCategory` `rescueType` `malfunctionDesc`。
- **没有符合条件的**（包括翻过了最后一页）：`retCode 4098` + 空 `list`，`ExternalOrderController` 当成功返回，`totalNum` 是 0。
- **日期范围太大**：`retCode 99`「请缩小查询时间范围！」，三个月可以，一年不行。

「订单查询」页（`OrderQueryView.vue`）和 AI助手的 `list_orders`（`OrderList`）都按这个查：每个状态的单数各查一次 `maxSize: 1`，不用翻完再数。
状态表两边各有一份：`OrderList.STATUSES` ↔ `constants/rescue.ts` 的 `ORDER_STATUSES`。
`TechBusy.scan` 和 `OrderBatchCancel.fromPlatform` 还是取回整个范围再在本地挑，嫌慢时可以改用状态区间。

**省市区编码表** `frontend/src/assets/regions.json` 由平台前端自己的 `https://sos.jsecode.com/static/data/provinces.js`（2025-12-25 行政区变更）转成 el-cascader 的 `{value, label, children}`，和订单里的编码一致。

**要知道某个接口认什么条件，去搜平台网页自己的脚本**（`https://sos.jsecode.com/js/*.chunk.js`，公开），别猜字段名：2026-12-22 猜的是 `caseStatus`，因此误以为平台不能按状态查。

## Tokens on the single-task page

`composables/useTaskTokens.ts` holds the operator token (auto login, or the one typed into 顶栏「令牌」; kept in `localStorage.esb_token`) and
the two technicians' App tokens (memory only, fetched again after a reload). 身份 picks which one is used (`localStorage.token_source`): it goes
out as `X-Esb-Token` on assign / dispatch / technician steps and as `esbToken` when a task starts, where `TaskService` keeps it for the App steps and the
GPS points. Picking a technician also fills in their ID and name, because the platform only lets the dispatched technician sign.
Order query / create do not depend on it: the backend uses its cached operator token when the header is absent or rejected.
Uploading photos by hand always uses the operator token (`utils/taskPhotos.ts`).

**GPS upload notes**:
- First point uploads after first `intervalSeconds` delay (not immediately on task start)
- `uploadAppCurPosition` succeeds without esb-token (`retCode=1`)
- **Per-point reports must be WGS-84.** The platform converts `rms/addRescueProcessAppPosPoints` points to GCJ-02 when it stores them.
  Until 2026-12-13 we sent the route's GCJ-02 as is, so the stored point was shifted twice (389–623 m off). `TaskService` now converts
  once per tick for both this call and the vehicle position; local logs stay GCJ-02.
- **Technician steps (`rms/jis/jisSign|jisArrive|jisStart|jisComplete`) send `rescueRealAddressLon/Lat` in WGS-84 too.**
  `TechnicianActionRequest` carries GCJ-02 (the current route point, or the `/task-single` page position);
  `ExternalRescueApiService.buildTechBody` converts it, so the auto flow and the manual buttons both send WGS-84 (PR #41, deployed 2026-12-15).
  The H5 channel (`openApi/H5/jis*`) is unchanged: it sends GCJ-02 with `gpsType=gcj02`. 客服介入 (`rms/jis*`) passes the order's own coordinates through unchanged.
  - **H5 is right as it is, do not convert it.** The platform honours `gpsType=gcj02` and stores the point as is. The App `rms/jis/*` body
    has no type field, so there the platform assumes WGS-84 and converts, which is what #41 fixed. Checked 2026-12-15 on the H5 orders
    already in `rescue_task` (run 2026-11-03 / 11-05, H5 code untouched since):
    | Order | Sign `appPos` vs route start | Arrive `appPos` vs nearest route point | A double conversion would be |
    |---|---|---|---|
    | 2611052700013 | 0 m | 0 m (point 4) | 541 m |
    | 2611052700006 | 0 m | 0 m (point 6) | 335–465 m |
    | 2611052700011 | 0 m | 0 m (point 6) | 542 m |
    | 2611032700004 | 0 m | 0 m (point 6) | 490–542 m |
    | 2611032700003 | — | 0 m (point 6) | 490 m |

    Arrive is matched to the nearest route point, not by time: those November `logs_json` timestamps do not line up with the platform's
    arrive time, so "which point was reported at arrival" cannot be read off. No new H5 order was run for this, because sign needs an SMS code
    on a real phone (`h5_prepare` default 18912979138). Run one if the platform may have changed since November.
  - Where to read it back: `queryRescueTaskListByCaseId` (`GET /api/external/rms/task-list/{caseId}`) →
    `jisSignPosition` / `jisArrivePosition` = `{"appPos":{lon, lat, addr, "type":"gcj02"}}`. The platform converts what we send
    to GCJ-02 when it stores it, the same as per-point reports. Start / complete have no stored position.
  - Verified 2026-12-15 (App channel, 胡伟, Nanjing, route points from `rescue_task.logs_json`):
    | Order | Code | Sign `appPos` vs route point | Arrive `appPos` vs route point |
    |---|---|---|---|
    | 2612152700001 | before #41 (GCJ-02 sent as is) | — | **538 m** off = the route point converted to GCJ-02 a second time (0 m from that) |
    | 2612152700004 | after #41 (WGS-84) | **0 m** (start point) | **0 m** (point 11); a double conversion would have been 535 m |
  - **`jisArrivePosition.sencePhotoPos` is a mismatch flag, so it is missing when things are right.** It is not in the platform
    frontend source, so this rule comes from the data. All 38 App-channel orders in `rescue_task` (2026-12-04 … 12-15) fit it:
    once the technician **completes**, the platform takes the **last photo of the arrival group** (type 2 + 400, or 2 + 202 + 4)
    and measures how far it is from the arrival `appPos`. If it is more than **~500 m** away, the platform stores that photo's
    position, as we uploaded it (`type:"wgs84"`), in `sencePhotoPos`.
    | Orders | Last arrival-group photo vs arrive `appPos` | `sencePhotoPos` |
    |---|---|---|
    | 26 completed, before #41 | 513–793 m (the arrive position was converted twice) | yes (= that photo, 0 m after GCJ conversion) |
    | 2612072700136, completed, before #41 (Guangzhou) | 453 m | no |
    | 10 never completed (stopped at arrival, or 2612072700064 stopped after start and was cancelled, photos 929 m off) | — | no |
    | 2612152700004, completed, after #41 | 169 m (the first two photos 2–3 m) | no |

    So the threshold is between 453 and 513 m, probably 500 m. The check happens at completion, not at start (see 064).
    After #41 a normal App-channel run should never get `sencePhotoPos`. If one does, its arrival and photos are 500 m+ apart again.
    To recheck, compare `getCasePictures/v2/{caseId}` (`fileType`, `uploadTime`, `fileLon/Lat`) with the task list (`jisArriveTime`, `jisStartTime`, `jisArrivePosition`).
- **No per-point reports on orders that upload the whole track.** The platform keeps only the last per-point report, and the segment it falls in
  shows that single point instead of the uploaded ones (`POST oms/getCasePostrackList/{caseId}`, ready ~40 s after completion). Compared on
  2026-12-13: 2612132700008 (reported all the way) 签收→到达 10 / 到达→完成 **1** of 24; 2612132700009 (stopped reporting at arrival)
  **1** of 9 / 25 of 25. That is also why 2612042700022/023 were complete: their per-point times were in UTC, outside both segments.
  So `TaskService` sends per-point reports only when `autoTechnicianFlow` is off (no whole-track upload follows). Not helpful: adding `vehId` to the bodies,
  or one more point after completion (the track is already final).
- **KEFU (客服执行) orders have no track or vehicle points, and that is correct** — nobody is driving with the App. `TaskService` sends no
  positions for them; the run only advances locally (log message 客服执行，不上报位置).
- To read positions back: `GET rms/searchLiveRescueGpsFeign?caseId=` (the order's live position; it is the **vehicle's** latest position, not the per-point report) and `POST oms/monitorCenter/agent`
  (`vehList[].appPosition`, the operator's map). `GET oms/feign/queryRescueVehPosition/{vehId}` answers 没有满足条件的数据 even while the real
  phone is updating the map — do not use it.

### Vehicle current position (App only)

Each tick of an App-channel task with a numeric `vehId` posts the vehicle's position. Two interfaces, compared on 2026-12-13 with 胡伟 / 879:

| Interface | Operator's map | Order's live position | Used when |
|---|---|---|---|
| `app-gw/didisosApp/uploadAppCurPosition` (the App's) | yes, within 10 s | yes | technician on duty (or clocked in automatically) |
| `rms/addRescueAppPosPoints` `{vehId, gpsContent}` | no (still answers `retCode=1`) | yes | off duty, vehicle not bound to the technician, or state unknown |

The App one: `POST app-gw/didisosApp/uploadAppCurPosition` (technician token): `jisId, jisName, vehId, vehNo, companyName, companyId` (the technician's rescue
company, not the order's source)`, appVersion, liveStatus, workStatus, mobileType, position {lon, lat, angle:-1, speed:-1, time, countyCode:"", type:"wgs84"}`.

- **The App interface also sets the technician's duty state** from `workStatus` / `liveStatus`: 1/1 → 接单中, 0/0 → 未上班, both within 8 s
  (2026-12-13, 胡伟). There is no separate clock-in interface in the platform's swagger. Tapping 上班 / 下班 on a phone whose location is off does not
  reach the platform. While someone is 接单中 the platform may send them real orders.
- **Automatic clock-in** (`task.auto-on-duty` / `TASK_AUTO_ON_DUTY`, default on; only `autoTechnicianFlow` + App channel + a vehicle bound to the technician):
  the first position report of a run clocks an off-duty technician in; the end of the run (completed, stopped, stop point, paused) clocks them off.
  Technicians who were already on duty are left alone. What keeps them from being left on duty:
  - `rescue_task.duty_restore` is saved **before** clocking in and cleared after clocking off. Failed clock-offs are retried 3 times, then reported in
    `vehPositionNote`; `finishPendingClockOffs` tries again at the next start of the backend.
  - Reports, clock-in and clock-off of one technician share a lock, and a late report of a finished run never uses the App interface.
  - If another order of the same technician is still running, the clock-off is handed over to it.
  - For 30 s after a clock-off, 接单中 read from the platform is treated as stale. A technician clocked off by hand mid-run is not clocked in again.
- `VehicleDuty` reads the state before **every** report (3 s cache per company); without automatic clock-in an off-duty technician gets the other interface.
- State: `GET oms/monitorCenter/jis/jisInfo/{jisId}` → `companyId`, then `POST oms/monitorCenter/agent {agentCompanyId, supplierCompanyId}` → `vehList[]`
  `jisOnDuty` (未上班 / 上班中 / 接单中), `jisLiveStatus` (1 only for 接单中). Only `supplierCompanyId` filters; other filters return all 7,500 vehicles.
  For someone already on duty we send `workStatus=1` and the current `jisLiveStatus`; 上班中 (1/0) is inferred, not tested.
- Runs on its own threads (a tick is skipped while the previous one is in flight). The result, or why the map is not updated, is `vehPositionNote`
  in the task status, shown on the task cards; in memory only.
- A real phone logged in as the same technician keeps reporting every ~100 s, so the vehicle jumps between the two places.
