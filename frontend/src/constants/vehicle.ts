import type { AttachmentKey, PolicyKind, SupplierRef, VehicleApprovalStatus } from '@/types/vehicle'

/**
 * 车型分类，来自《供应商车辆管理》文档的「平台车辆管理——车型分类」表。
 * tonnage: none=不填吨位，select=下拉框筛选，input=手工填写
 */
export const VEHICLE_TYPES: Array<{
  label: string
  tonnage: 'none' | 'select' | 'input'
  options?: string[]
  /** 默认服务项目 */
  services: string[]
  /** 可附加勾选的服务项目 */
  extraServices?: string[]
  /** 该车型常见车牌颜色 */
  plateColors?: string[]
  note?: string
}> = [
  {
    label: '路修车',
    tonnage: 'none',
    services: ['搭电', '换胎', '充气', '送水', '防冻液', '路面小修'],
    note: '默认服务项目包括搭电、换胎、充气、送水、防冻液、路面小修',
  },
  {
    label: '平板拖车',
    tonnage: 'select',
    options: ['3', '5', '8', '10'],
    services: ['拖车'],
    extraServices: ['搭电', '换胎'],
    plateColors: ['黄牌', '蓝牌'],
    note: '区分黄牌、蓝牌；拖车服务项目可附加搭电、换胎',
  },
  { label: '全落地板拖车', tonnage: 'input', services: ['拖车'], extraServices: ['搭电', '换胎'] },
  { label: '吊车', tonnage: 'input', services: ['吊车'] },
  { label: '随车吊', tonnage: 'input', services: ['吊车', '拖车'] },
  { label: '叉车', tonnage: 'none', services: ['叉车'] },
  { label: '地库专用拖车', tonnage: 'none', services: ['地库牵引', '拖车'] },
  { label: '其他改装特种车辆', tonnage: 'none', services: ['困境救援'] },
]

export const VEHICLE_TYPE_NAMES = VEHICLE_TYPES.map((t) => t.label)

export const PLATE_COLORS = ['蓝牌', '黄牌', '绿牌', '白牌']

export const OWNERSHIPS = ['自有', '外挂'] as const

/** 服务项目全集（查询条件与编辑弹窗共用） */
export const SERVICE_ITEMS = [
  '拖车', '搭电', '换胎', '充气', '送水', '防冻液', '路面小修',
  '困境救援', '送油', '吊车', '地库牵引', '叉车', '现场抢修',
]

/** 险种：文档为交强险、商业险（三责险）、货物险，均可选择「无」 */
export const POLICY_KINDS: Array<{ key: PolicyKind; label: string; required: boolean }> = [
  { key: 'compulsory', label: '交强险', required: true },
  { key: 'commercial', label: '商业险', required: false },
  { key: 'cargo', label: '货物险', required: false },
]

/** 附件槽位：车辆照片 + 行驶证正副本 + 三张保单 */
export const ATTACHMENT_SLOTS: Array<{ key: AttachmentKey; label: string; required: boolean }> = [
  { key: 'photo', label: '车辆照片', required: true },
  { key: 'licenseFront', label: '行驶证正本', required: true },
  { key: 'licenseBack', label: '行驶证副本', required: true },
  { key: 'policyCompulsory', label: '交强险保单', required: false },
  { key: 'policyCommercial', label: '商业险保单', required: false },
  { key: 'policyCargo', label: '货物险保单', required: false },
]

/** 审批状态展示文案 */
export const APPROVAL_LABELS: Record<VehicleApprovalStatus, string> = {
  not_updated: '未更新',
  pending: '审批中',
  rejected: '被退回',
  approved: '审批通过',
}

/** 保险公司（造数用） */
export const INSURERS = [
  '中国人民财产保险', '中国平安财产保险', '中国太平洋财产保险', '中华联合财产保险',
  '大地财产保险', '阳光财产保险', '国寿财产保险', '永安财产保险',
]

/**
 * 演示用供应商名录。平台侧的「供应商（省市区 + 名称）」筛选基于这份静态数据，
 * 不走高德行政区接口——车辆管理不需要坐标，静态表更快也更稳。
 */
export const SUPPLIERS: SupplierRef[] = [
  { id: 'S1030', name: '江苏亿科达救援服务有限公司', province: '江苏省', city: '南京市', district: '建邺区' },
  { id: 'S1031', name: '南京畅通道路救援有限公司', province: '江苏省', city: '南京市', district: '鼓楼区' },
  { id: 'S1032', name: '苏州快达汽车救援有限公司', province: '江苏省', city: '苏州市', district: '姑苏区' },
  { id: 'S1033', name: '无锡宏运道路救援有限公司', province: '江苏省', city: '无锡市', district: '梁溪区' },
  { id: 'S1040', name: '杭州安驰汽车救援有限公司', province: '浙江省', city: '杭州市', district: '西湖区' },
  { id: 'S1041', name: '宁波恒通道路救援有限公司', province: '浙江省', city: '宁波市', district: '鄞州区' },
  { id: 'S1050', name: '合肥皖通汽车救援有限公司', province: '安徽省', city: '合肥市', district: '蜀山区' },
  { id: 'S1060', name: '济南鲁安道路救援有限公司', province: '山东省', city: '济南市', district: '历下区' },
  { id: 'S1070', name: '武汉江城汽车救援有限公司', province: '湖北省', city: '武汉市', district: '江汉区' },
  { id: 'S1080', name: '上海浦江道路救援有限公司', province: '上海市', city: '上海市', district: '浦东新区' },
]

/** 当前登录的供应商身份（供应商侧只看自己的车辆） */
export const CURRENT_SUPPLIER = SUPPLIERS[0]

/** 当前登录的供应商经理（平台侧审批人署名） */
export const CURRENT_MANAGER = '杨英佳'

/** 供应商城市 → 车牌前缀（造数用，未收录则回退 苏A） */
export const SUPPLIER_PLATE_PREFIX: Record<string, string> = {
  南京市: '苏A', 苏州市: '苏E', 无锡市: '苏B',
  杭州市: '浙A', 宁波市: '浙B',
  合肥市: '皖A', 济南市: '鲁A', 武汉市: '鄂A', 上海市: '沪A',
}

/** 临期阈值：文档为「1 个月」 */
export const EXPIRING_DAYS = 30
