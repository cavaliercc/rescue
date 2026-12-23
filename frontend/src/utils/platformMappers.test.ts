import { describe, expect, it } from 'vitest'
import type { ReportScene } from '@/api/report'
import type { PlatformVehicle } from '@/api/vehicle'
import { branchNameOfLocal, toPlatformBranch } from './reportMapper'
import { toRecord, toWritePayload } from './vehicleMapper'

describe('本地报备场景 → 平台客户分支', () => {
  const scene = (more: Partial<ReportScene> = {}) => ({
    categoryId: 1, name: '超里程', sourceMode: 'include', sourceOrgIdsJson: '[1069,1002]', serviceTypesJson: '[1]', inputType: 'subsidy',
    systemReply: '收到', notifyCustomer: true, customerTemplate: '您好', csIntervene: false, enabled: true, ...more,
  }) as ReportScene
  const base = { sceneId: 'S1', branchName: '适用客户', dictCodes: [-1, 0, 1, 2] }

  it('整条规则照搬', () => {
    expect(toPlatformBranch({ ...base, local: scene() })).toEqual({
      categoryId: 'S1', branchName: '适用客户', branchRemark: '', applyCompanyIdList: [1069, 1002], applyWayTypeList: [1], typeInCategory: 1,
      systemReply: '收到', needReportCustomer: 1, reportCustomerTemplate: '您好', needCustomerServiceIntervene: 0,
    })
  })

  it('平台没有「排除客户」：按全部客户建，把排除了谁写进备注', () => {
    const got = toPlatformBranch({ ...base, local: scene({ sourceMode: 'exclude' }) })
    expect(got.applyCompanyIdList).toEqual([])
    expect(got.branchRemark).toContain('本地为排除客户 1069、1002')
  })

  it('平台字典里没有的录入类型按文本说明处理；适用服务没填就是全部', () => {
    expect(toPlatformBranch({ ...base, local: scene({ inputType: 'trap_bargain' }) }).typeInCategory).toBe(-1)
    expect(toPlatformBranch({ ...base, local: scene({ serviceTypesJson: undefined }) }).applyWayTypeList).toEqual([0, 1])
  })

  it('不通知客户时不带话术；已有同名分支时带编号去更新', () => {
    expect(toPlatformBranch({ ...base, local: scene({ notifyCustomer: false }) })).toMatchObject({ needReportCustomer: 0, reportCustomerTemplate: '' })
    expect(toPlatformBranch({ ...base, detailId: 'D9' }).detailId).toBe('D9')
  })

  it('分支名就用适用方式', () => {
    expect(['include', 'exclude', 'all'].map((sourceMode) => branchNameOfLocal(scene({ sourceMode } as Partial<ReportScene>)))).toEqual(['适用客户', '排除客户', '全部客户'])
  })
})

describe('平台车辆 ↔ 页面', () => {
  const vehicle = (more: Partial<PlatformVehicle> = {}) => ({
    vehId: 9, vehNo: '苏A12345', vehVinNo: 'VIN', vehType: 2, vehOwnerType: 1, companyId: 1057, approveStatus: 3, mulitRescueCategoryStr: '1,3',
    policyList: [{ policyType: 1, policyNo: 'P1', insuranceBeginDate: '2026-01-01', insuranceExpireDate: '2026-12-31' }], ...more,
  }) as PlatformVehicle

  it.each([[0, 'not_updated'], [1, 'pending'], [2, 'rejected'], [3, 'approved'], [undefined, 'not_updated']])('审批状态 %s → %s', (approveStatus, local) => {
    expect(toRecord(vehicle({ approveStatus })).approvalStatus).toBe(local)
  })

  it('读回来再提交，字段对得上；没投保的不提交', () => {
    const record = toRecord(vehicle())
    expect(record.policies.compulsory).toMatchObject({ insured: true, policyNo: 'P1' })
    expect(record.policies.commercial.insured).toBe(false)
    const { fields, photos } = toWritePayload(record, { withPhotos: true })
    expect(fields).toMatchObject({ vehId: 9, vehNo: '苏A12345', vehOwnerType: 1, companyId: 1057, rescueCategory: '1,3' })
    expect(JSON.parse(String(fields.policyListJson))).toEqual([{ policyType: 1, policyNo: 'P1', insuranceBeginDate: '2026-01-01', insuranceExpireDate: '2026-12-31' }])
    expect(photos!.map((p) => p.part)).toEqual(['vehFile', 'mainFile', 'copyFile', 'jqFile'])
  })

  it('新增时不带车辆编号，由平台生成', () => {
    const { fields, photos } = toWritePayload({ ...toRecord(vehicle()), vehId: undefined })
    expect(fields).not.toHaveProperty('vehId')
    expect(photos).toEqual([])
  })
})
