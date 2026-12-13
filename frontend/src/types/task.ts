export interface Coordinate {
  address: string
  lon: string
  lat: string
}

export type TaskState = 'idle' | 'running' | 'paused' | 'stopped' | 'completed'

export interface TaskStartParams {
  caseId: string
  origin: Coordinate
  destination: Coordinate
  speed: number
  interval: number
  routePoints?: Array<{ lon: string; lat: string }>
  workId?: string
  jisId?: string
  jisName?: string
  vehId?: string
  vehNo?: string
  companyName?: string
  companyId?: number
  appVersion?: string
  esbToken?: string
  autoTechnicianFlow?: boolean
  uploadPhotos?: boolean
  /** H5 模拟：通道 + 链接 id + 技师手机号 + 签收短信验证码及其 sno */
  channel?: 'APP' | 'H5' | 'KEFU'
  h5Id?: string
  jisPhone?: string
  verifyCode?: string
  sno?: string
  /** 订单服务类型 / 项目名，模拟报备匹配场景、渲染模板用 */
  rescueType?: number
  rescueCategoryName?: string
  /** 模拟报备：指定场景或按类型匹配，到 reportTrigger 阶段由后端提交 */
  reportEnabled?: boolean
  reportSceneId?: number
  reportCategoryId?: number
  reportRandom?: boolean
  reportTrigger?: string
  reportRemark?: string
  reportInputValue?: string
  /** 补贴类：补贴子类型（平台 AllowanceSubType）/ 预估里程（公里） */
  reportSubType?: number
  reportMile?: number
  reportSyncPlatform?: boolean
}

export interface TaskStartResult {
  taskId: string
  caseId: string
  totalPoints: number
  estimatedDuration: number
  routeDistance: number
}

export interface TaskStatus {
  taskId: string
  caseId: string
  state: TaskState
  reportedCount: number
  totalPoints: number
  progress: number
  remainingTime: number
  currentPosition: { lon: string; lat: string }
  lastReportTime: string
  lastReportSuccess: boolean
  lastReportMsg?: string
  channel?: 'APP' | 'H5' | string
  autoTechnicianFlow?: boolean
  signed?: boolean
  arrived?: boolean
  started?: boolean
  completed?: boolean
  /** 救援过程中分步传照片：是否开启 + 当前进度（「到场照片 3/3 张已传」等） */
  uploadPhotos?: boolean
  photoMessage?: string
  /** 车辆位置有没有报到坐席监控地图、没报的原因（如技师未上班） */
  vehPositionNote?: string | null
  /** 自动技师流程的停止点：signed / arrived / started；空 = 走到完成 */
  stopAfter?: string | null
  /** 最近一次技师步骤失败的原因（平台原话） */
  flowError?: string | null
  /** 步骤钩子（如 AI助手「到达时报备」）的状态 / 结果 */
  stageNote?: string | null
  reportEnabled?: boolean
  reportMessage?: string
  reportDone?: boolean
  reportReply?: string
  /** 同步到平台的结果；没开「同步到平台」时为空 */
  reportPlatformResult?: string
  reportCustomerNotified?: boolean
  reportCsIntervene?: boolean
  reportRecordId?: number
}

export interface ReportLog {
  seq: number
  timestamp: string
  lon: string
  lat: string
  success: boolean
  responseCode: number
  responseMsg: string
}

export interface LogsResult {
  total: number
  logs: ReportLog[]
}

export interface OrderDetail {
  caseId: string
  caseStatus?: number
  workId: string
  vehNo: string
  userName: string
  userPhone: string
  rescueAddress: string
  rescueLon: string
  rescueLat: string
  rescueCityName: string
  rescueCountyName: string
  caseFromOrgId: number
  rescueType: number
  rescueCategory?: number
  rescueCategoryName: string
  caseStatusName: string
  rescueJsName?: string
  destAddress?: string
  destLon?: string
  destLat?: string
}

export interface AgentAssignRequest {
  rescueOrgId: number
}

export interface DispatchTechnicianRequest {
  rescueJsId: string
  rescueVehId?: number
  realRescueCategory?: string
  dataTransMethod?: number
  projectUnit?: string
  estArrDur?: number
  carOwnerObjection?: number
}

export interface TechnicianActionRequest {
  taskId?: string
  handleUserId?: string
  handleOrgId?: string
  handleUserName?: string
  deviceToken?: string
  dataTransMethod?: number
  caseFromOrgId?: number
  rescueRealAddressLat?: number
  rescueRealAddressLon?: number
}

export interface CreateOrderRequest {
  caseFromOrgId: number
  additionalOrderFlag?: number
  rescueType: number
  rescueCategory: number
  isDragFloor?: number
  accidentNo?: string | null
  isUseCranes?: number | null
  userName: string
  userPhone: number | string
  callInPhone?: number | string
  insuredPlaceCode?: string | null
  autoAssignToOrgId?: number
  remark?: string | null
  malfunctionDesc?: string
  rescueCountyCode?: string
  rescueAddress: string
  rescueLon: string
  rescueLat: string
  expdestCountyCode?: string
  expdestAddress?: string
  expdestLon?: string
  expdestLat?: string
  vehNo: string
  vehIdentiNum?: string
  carKindCode?: string
  seatCount?: number
  userType?: string
  userVehInfoFromFlag?: number
}

export interface SavedRoute {
  routeId: string
  name: string
  origin: Coordinate
  destination: Coordinate
  usedCount: number
  lastUsedAt: string
}
