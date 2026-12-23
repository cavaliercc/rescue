/** 救援类型（rescueType） */
export const RESCUE_TYPES = [
  { value: 0, label: '0 - 事故' },
  { value: 1, label: '1 - 故障' },
] as const

/**
 * 订单状态（caseStatus），用来筛选和给标签上色；列表里的状态文字用平台给的 caseStatusName。
 * 和后端 `OrderList.STATUSES` 一致
 */
export const ORDER_STATUSES = [
  { value: 0, label: '未派单', type: 'warning' },
  { value: 10, label: '已派单', type: 'primary' },
  { value: 20, label: '供应商已签收', type: 'primary' },
  { value: 22, label: '供应商已调度', type: 'primary' },
  { value: 25, label: '救援中', type: 'primary' },
  { value: 35, label: '救援失败', type: 'danger' },
  { value: 36, label: '已完成', type: 'success' },
  { value: 38, label: '空驶', type: 'info' },
  { value: 40, label: '已取消', type: 'info' },
] as const

/** 救援项目（rescueCategory），与外部 SOS 平台一致 */
export const RESCUE_CATEGORIES: Array<{ value: number; label: string }> = [
  { value: 1, label: '1 - 拖车' },
  { value: 2, label: '2 - 换胎' },
  { value: 3, label: '3 - 搭电' },
  { value: 4, label: '4 - 困境救援' },
  { value: 5, label: '5 - 特殊困境救援' },
  { value: 6, label: '6 - 车库牵引' },
  { value: 7, label: '7 - 简单困境' },
  { value: 8, label: '8 - 送油' },
  { value: 9, label: '9 - 特殊救援' },
  { value: 10, label: '10 - 加小轮' },
  { value: 11, label: '11 - 拖车+加小轮' },
  { value: 12, label: '12 - 地库+加小轮' },
  { value: 13, label: '13 - 困境+拖车' },
  { value: 14, label: '14 - 地库+拖车' },
  { value: 15, label: '15 - 拖车无油无电' },
  { value: 16, label: '16 - 充气' },
  { value: 17, label: '17 - 加车衣' },
  { value: 18, label: '18 - 送水' },
  { value: 19, label: '19 - 备用钥匙取送' },
  { value: 20, label: '20 - 小修' },
  { value: 21, label: '21 - 送防冻液' },
  { value: 22, label: '22 - 拖车+搭电' },
  { value: 23, label: '23 - 新能源车充电' },
  { value: 24, label: '24 - 简单困境+拖车' },
  { value: 25, label: '25 - 代客充电' },
  { value: 26, label: '26 - 拖车充电' },
  { value: 31, label: '31 - 吊车' },
  { value: 32, label: '32 - 现场救援(平安)' },
  { value: 33, label: '33 - 拖车+吊车' },
  { value: 34, label: '34 - 大灾救援' },
  { value: 35, label: '35 - 叉车' },
  { value: 36, label: '36 - 拖拉机/牵引车' },
  { value: 37, label: '37 - 勾车' },
  { value: 41, label: '41 - 使用灭火器' },
  { value: 42, label: '42 - 下水穿绳(非冬季)' },
  { value: 43, label: '43 - 潜水穿绳(非冬季)' },
  { value: 44, label: '44 - 使用重型托架' },
  { value: 45, label: '45 - 等候费用' },
  { value: 56, label: '56 - 城市住宿关怀' },
  { value: 61, label: '61 - 车辆定期保养' },
  { value: 65, label: '65 - 货车救援' },
]

/** 需要目的地（拖/吊/牵引类）的救援项目，多订单发起据此决定是否按里程生成目的地 */
export const CATEGORIES_NEED_DEST = new Set([1, 6, 11, 12, 13, 14, 15, 22, 24, 26, 33])
