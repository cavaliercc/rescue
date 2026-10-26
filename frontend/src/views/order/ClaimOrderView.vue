<template>
  <div class="claim-page flex gap-4 h-full">
    <!-- 左：表单 -->
    <el-card class="flex-1 min-w-0 overflow-auto" body-style="padding: 20px;">
      <template #header>
        <div class="flex items-center justify-between gap-2 flex-wrap">
          <span class="font-semibold">一体化事故订单发起</span>
          <div class="flex items-center gap-2 flex-wrap">
            <el-select v-model="city" size="small" style="width:110px">
              <el-option v-for="c in CITIES" :key="c.name" :value="c.name" :label="c.name" />
            </el-select>
            <el-button size="small" type="primary" plain :loading="randomizing" @click="randomFill">一键随机</el-button>
            <el-button size="small" @click="importVisible = true">导入报文</el-button>
          </div>
        </div>
      </template>

      <!-- 接口连通性 -->
      <div class="flex items-center gap-2 mb-4 text-xs flex-wrap">
        <el-tag v-if="pinging" type="info" size="small">检测中…</el-tag>
        <el-tag v-else-if="ping?.reachable" type="success" size="small">接口可达</el-tag>
        <el-tag v-else type="danger" size="small">接口不可达</el-tag>
        <span class="text-gray-500 dark:text-gray-400 break-all">{{ ping?.url || '—' }}</span>
        <el-button link size="small" :loading="pinging" @click="doPing">重新检测</el-button>
      </div>
      <el-alert
        v-if="ping && !ping.reachable && !pinging"
        type="warning"
        :closable="false"
        show-icon
        class="mb-4"
        title="后端连不到下单接口"
        description="这个接口只在内网（10.9 网段）。后端要跑在能访问该网段的机器上（加路由或 VPN），或者用环境变量 CLAIM_BASE_URL 改地址后重启后端。表单照样可以填、可以复制报文。"
      />

      <el-form :model="form" :rules="rules" ref="formRef" label-width="120px" size="default">
        <el-divider content-position="left">案件 / 保单</el-divider>
        <el-row :gutter="16">
          <el-col :xs="24" :span="12">
            <el-form-item label="报案号" prop="accidentNo">
              <el-input v-model="form.accidentNo" placeholder="accidentNo" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :span="12">
            <el-form-item label="报案时间" prop="caseReptTime">
              <el-date-picker
                v-model="form.caseReptTime"
                type="datetime"
                value-format="YYYY-MM-DD HH:mm:ss"
                class="!w-full"
              />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :span="12">
            <el-form-item label="保单号" prop="policyNo">
              <el-input v-model="form.policyNo" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :span="12">
            <el-form-item label="保险机构代码">
              <el-input v-model="form.insuranceCode" placeholder="insuranceCode" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :span="12">
            <el-form-item label="估损单号">
              <el-input v-model="form.estimateNo" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :span="12">
            <el-form-item label="估损金额">
              <el-input v-model="form.estimateFee" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :span="12">
            <el-form-item label="案件来源标志">
              <el-input v-model="form.caseFromFlag" placeholder="caseFromFlag" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :span="12">
            <el-form-item label="案件类型">
              <el-input v-model="form.caseType" placeholder="caseType" />
            </el-form-item>
          </el-col>
        </el-row>

        <el-divider content-position="left">查勘员</el-divider>
        <el-row :gutter="16">
          <el-col :xs="24" :span="8">
            <el-form-item label="工号">
              <el-input v-model="form.surveyorCode" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :span="8">
            <el-form-item label="姓名">
              <el-input v-model="form.surveyorName" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :span="8">
            <el-form-item label="电话">
              <el-input v-model="form.surveyorPhone" />
            </el-form-item>
          </el-col>
        </el-row>

        <el-divider content-position="left">车主 / 车辆</el-divider>
        <el-row :gutter="16">
          <el-col :xs="24" :span="12">
            <el-form-item label="车主姓名" prop="userName">
              <el-input v-model="form.userName" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :span="12">
            <el-form-item label="车主电话" prop="userPhone">
              <el-input v-model="form.userPhone" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :span="12">
            <el-form-item label="车牌号" prop="vehNo">
              <el-input v-model="form.vehNo" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :span="12">
            <el-form-item label="车架号(VIN)">
              <el-input v-model="form.vehIdentiNum" maxlength="17" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :span="12">
            <el-form-item label="品牌">
              <el-input v-model="form.vehBrand" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :span="12">
            <el-form-item label="车辆类型">
              <el-input v-model="form.vehType" placeholder="vehType" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :span="12">
            <el-form-item label="座位数">
              <el-input v-model="form.seats" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :span="12">
            <el-form-item label="吨位">
              <el-input v-model="form.tonnage" />
            </el-form-item>
          </el-col>
        </el-row>

        <el-divider content-position="left">救援</el-divider>
        <el-row :gutter="16">
          <el-col :xs="24" :span="12">
            <el-form-item label="救援类型">
              <el-select v-model="form.rescueType" class="w-full">
                <el-option v-for="t in RESCUE_TYPES" :key="t.value" :value="t.value" :label="t.label" />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :xs="24" :span="12">
            <el-form-item label="主救援项目" prop="rescueCategory">
              <el-select v-model="form.rescueCategory" class="w-full" filterable>
                <el-option v-for="c in RESCUE_CATEGORIES" :key="c.value" :value="c.value" :label="c.label" />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="24">
            <el-form-item label="救援项目明细">
              <el-select v-model="form.categoryExt" class="w-full" multiple filterable placeholder="rescueCategoryExt，主项目自动包含">
                <el-option v-for="c in RESCUE_CATEGORIES" :key="c.value" :value="c.value" :label="c.label" />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :xs="24" :span="12">
            <el-form-item label="辅助轮数量">
              <el-input v-model="form.auxiliaryWheelQuantity" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :span="12">
            <el-form-item label="是否地库">
              <el-select v-model="form.basement" class="w-full">
                <el-option value="0" label="0 - 否" />
                <el-option value="1" label="1 - 是" />
              </el-select>
            </el-form-item>
          </el-col>
        </el-row>

        <el-divider content-position="left">救援地址</el-divider>
        <el-row :gutter="16">
          <el-col :span="24">
            <el-form-item label="救援地址" prop="rescueAddress">
              <el-input v-model="form.rescueAddress" placeholder="输入地址或「经度,纬度」后点搜索">
                <template #append>
                  <el-button :loading="geocoding.rescue" :icon="Search" @click="geocode('rescue')" />
                </template>
              </el-input>
            </el-form-item>
          </el-col>
          <el-col :xs="24" :span="12">
            <el-form-item label="经度" prop="rescueAddrLon">
              <el-input v-model="form.rescueAddrLon" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :span="12">
            <el-form-item label="纬度" prop="rescueAddrLat">
              <el-input v-model="form.rescueAddrLat" />
            </el-form-item>
          </el-col>
        </el-row>

        <el-divider content-position="left">目的地</el-divider>
        <el-row :gutter="16">
          <el-col :span="24">
            <el-form-item label="目的地地址">
              <el-input v-model="form.expdestAddress" placeholder="输入地址或「经度,纬度」后点搜索">
                <template #append>
                  <el-button :loading="geocoding.dest" :icon="Search" @click="geocode('dest')" />
                </template>
              </el-input>
            </el-form-item>
          </el-col>
          <el-col :xs="24" :span="12">
            <el-form-item label="经度">
              <el-input v-model="form.expdestLon" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :span="12">
            <el-form-item label="纬度">
              <el-input v-model="form.expdestLat" />
            </el-form-item>
          </el-col>
        </el-row>

        <el-form-item>
          <el-button type="primary" :loading="loading" @click="submit">发起事故订单</el-button>
          <el-button @click="copyPayload">复制报文</el-button>
          <el-button @click="previewVisible = !previewVisible">{{ previewVisible ? '收起报文' : '查看报文' }}</el-button>
        </el-form-item>
        <pre
          v-if="previewVisible"
          class="text-xs bg-gray-50 dark:bg-slate-950 p-2 rounded overflow-auto max-h-96 whitespace-pre-wrap break-all"
        >{{ JSON.stringify(buildPayload(), null, 2) }}</pre>
      </el-form>
    </el-card>

    <!-- 右：历史 + 结果 -->
    <el-card class="claim-side w-80 flex-shrink-0 overflow-auto" body-style="padding: 16px;">
      <template #header>
        <span class="font-semibold">历史 &amp; 结果</span>
      </template>

      <div v-if="result" class="mb-3">
        <div class="flex items-center gap-2 mb-2 flex-wrap">
          <el-tag :type="result.ok ? 'success' : 'danger'">{{ result.ok ? '成功' : '失败' }}</el-tag>
          <span class="text-xs text-gray-500 dark:text-gray-400">HTTP {{ result.httpStatus }} · {{ result.elapsedMs }} ms</span>
        </div>
        <div v-if="result.caseId" class="text-sm mb-1">订单号：<b>{{ result.caseId }}</b></div>
        <div v-if="result.message" class="text-xs text-gray-600 dark:text-gray-300 mb-2 break-all">{{ result.message }}</div>
        <pre class="text-xs bg-gray-50 dark:bg-slate-950 p-2 rounded overflow-auto max-h-80 whitespace-pre-wrap break-all">{{ JSON.stringify(result.response, null, 2) }}</pre>
        <el-divider class="my-3" />
      </div>
      <div v-else-if="errorMsg" class="mb-3">
        <el-tag type="danger" class="mb-2">请求失败</el-tag>
        <div class="text-xs text-gray-600 dark:text-gray-300 break-all">{{ errorMsg }}</div>
        <el-divider class="my-3" />
      </div>

      <div v-if="history.length">
        <div class="text-xs font-semibold text-gray-400 dark:text-gray-500 uppercase tracking-wide mb-2">最近 {{ history.length }} 条（点击带入）</div>
        <div
          v-for="(h, i) in history"
          :key="i"
          class="cursor-pointer hover:bg-blue-50 dark:hover:bg-slate-800 border border-gray-200 dark:border-slate-700 rounded-md p-2 mb-2 transition-colors select-none"
          @click="applyHistory(h)"
        >
          <div class="flex justify-between items-center gap-1">
            <span class="font-medium text-sm truncate">{{ h.form.vehNo || '(无车牌)' }}</span>
            <el-tag v-if="h.ok !== undefined" size="small" :type="h.ok ? 'success' : 'danger'">{{ h.ok ? '成功' : '失败' }}</el-tag>
          </div>
          <div class="text-xs text-gray-600 dark:text-gray-300 truncate">{{ h.form.accidentNo }}</div>
          <div class="text-xs text-gray-400 truncate mt-0.5">{{ formatTime(h.time) }} · {{ h.form.rescueAddress }}</div>
        </div>
      </div>
      <el-empty v-if="!result && !errorMsg && !history.length" description="暂无记录" :image-size="60" />
    </el-card>

    <!-- 导入报文 -->
    <el-dialog v-model="importVisible" title="导入报文" width="600px">
      <el-input v-model="importText" type="textarea" :rows="14" placeholder="粘贴 allotOrder 的 JSON 报文" />
      <template #footer>
        <el-button @click="importVisible = false">取消</el-button>
        <el-button type="primary" @click="doImport">带入表单</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { ref, reactive, onMounted } from 'vue'
import type { FormInstance, FormRules } from 'element-plus'
import { ElMessage } from 'element-plus'
import { Search } from '@element-plus/icons-vue'
import { claimApi, type ClaimOrderPayload, type ClaimPing, type ClaimResult } from '@/api/claim'
import { RESCUE_TYPES, RESCUE_CATEGORIES, CATEGORIES_NEED_DEST } from '@/constants/rescue'
import { geocodeAddress, regeoPoint, randomPointInCircle, offsetPoint } from '@/utils/amap'
import { platePrefixOf, randomPlate, randomName, randomPhone } from '@/utils/mock'
import { useHandoffStore } from '@/stores/handoff'

defineOptions({ name: 'ClaimOrderView' })

const handoff = useHandoffStore()

// ---------- 表单 ----------
// 默认值取自理赔侧给的样例报文，字段名与报文一致（categoryExt 除外，提交时转成 rescueCategoryExt）
function defaultForm() {
  return {
    accidentNo: '',
    caseReptTime: nowStr(),
    policyNo: '',
    insuranceCode: '02110000',
    estimateNo: '',
    estimateFee: '',
    caseFromFlag: '22',
    caseType: 'H',
    surveyorCode: '',
    surveyorName: '',
    surveyorPhone: '',
    userName: '',
    userPhone: '',
    vehNo: '',
    vehIdentiNum: '',
    vehBrand: '',
    vehType: '0',
    seats: '5',
    tonnage: '0',
    rescueType: 0,
    rescueCategory: 1,
    categoryExt: [1] as number[],
    auxiliaryWheelQuantity: '0',
    basement: '0',
    rescueAddress: '',
    rescueAddrLon: '',
    rescueAddrLat: '',
    expdestAddress: '',
    expdestLon: '',
    expdestLat: '',
  }
}
type ClaimForm = ReturnType<typeof defaultForm>

const form = reactive<ClaimForm>(defaultForm())
const formRef = ref<FormInstance>()

const req = (message: string) => [{ required: true, message, trigger: 'blur' }]
const rules: FormRules = {
  accidentNo: req('请输入报案号'),
  caseReptTime: req('请选择报案时间'),
  policyNo: req('请输入保单号'),
  userName: req('请输入车主姓名'),
  userPhone: req('请输入车主电话'),
  vehNo: req('请输入车牌号'),
  rescueCategory: req('请选择救援项目'),
  rescueAddress: req('请输入救援地址'),
  rescueAddrLon: req('请输入经度'),
  rescueAddrLat: req('请输入纬度'),
}

function categoryName(value: number): string {
  const c = RESCUE_CATEGORIES.find((x) => x.value === value)
  return c ? c.label.replace(/^\d+\s*-\s*/, '') : String(value)
}

function buildPayload(): ClaimOrderPayload {
  // 主项目一定在明细里且排第一
  const ext = [form.rescueCategory, ...form.categoryExt.filter((v) => v !== form.rescueCategory)]
  return {
    accidentNo: form.accidentNo,
    auxiliaryWheelQuantity: form.auxiliaryWheelQuantity,
    basement: form.basement,
    caseFromFlag: form.caseFromFlag,
    caseReptTime: form.caseReptTime,
    caseType: form.caseType,
    estimateFee: form.estimateFee,
    estimateNo: form.estimateNo,
    expdestAddress: form.expdestAddress,
    expdestLat: form.expdestLat,
    expdestLon: form.expdestLon,
    fileList: [{}], // 样例报文就是这样传的
    insuranceCode: form.insuranceCode,
    policyNo: form.policyNo,
    rescueAddrLat: form.rescueAddrLat,
    rescueAddrLon: form.rescueAddrLon,
    rescueAddress: form.rescueAddress,
    rescueCategory: String(form.rescueCategory),
    rescueCategoryExt: ext.map((type) => ({ name: categoryName(type), type })),
    rescueType: form.rescueType,
    seats: form.seats,
    surveyorCode: form.surveyorCode,
    surveyorName: form.surveyorName,
    surveyorPhone: form.surveyorPhone,
    tonnage: form.tonnage,
    userName: form.userName,
    userPhone: form.userPhone,
    vehBrand: form.vehBrand,
    vehIdentiNum: form.vehIdentiNum,
    vehNo: form.vehNo,
    vehType: form.vehType,
  }
}

/** 报文 → 表单（导入、历史带入共用） */
function applyPayload(p: Partial<ClaimOrderPayload>) {
  const f = defaultForm()
  for (const k of Object.keys(f) as (keyof ClaimForm)[]) {
    const v = (p as Record<string, unknown>)[k]
    if (v === undefined || v === null) continue
    if (k === 'rescueType') f.rescueType = Number(v)
    else if (k === 'rescueCategory') f.rescueCategory = Number(v)
    else if (k !== 'categoryExt') (f as Record<string, unknown>)[k] = String(v)
  }
  if (Array.isArray(p.rescueCategoryExt) && p.rescueCategoryExt.length) {
    f.categoryExt = p.rescueCategoryExt.map((x) => Number(x.type)).filter((n) => !Number.isNaN(n))
  } else {
    f.categoryExt = [f.rescueCategory]
  }
  Object.assign(form, f)
}

// ---------- 连通性 ----------
const ping = ref<ClaimPing | null>(null)
const pinging = ref(false)
async function doPing() {
  pinging.value = true
  try {
    ping.value = await claimApi.ping()
  } catch (e) {
    ping.value = { baseUrl: '', url: '', reachable: false, detail: (e as Error).message, elapsedMs: 0 }
  } finally {
    pinging.value = false
  }
}

// ---------- 地址 ----------
const geocoding = reactive({ rescue: false, dest: false })
const LON_LAT_RE = /^(-?\d+\.?\d*),\s*(-?\d+\.?\d*)$/

async function geocode(which: 'rescue' | 'dest') {
  const address = (which === 'rescue' ? form.rescueAddress : form.expdestAddress).trim()
  if (!address) return
  const setLL = (lon: string, lat: string) => {
    if (which === 'rescue') { form.rescueAddrLon = lon; form.rescueAddrLat = lat }
    else { form.expdestLon = lon; form.expdestLat = lat }
  }
  const m = address.match(LON_LAT_RE)
  if (m) { setLL(m[1], m[2]); return }
  geocoding[which] = true
  try {
    const r = await geocodeAddress(address)
    if (!r) { ElMessage.warning('地址未找到，请修改后重试'); return }
    setLL(r.lon, r.lat)
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    geocoding[which] = false
  }
}

// ---------- 一键随机 ----------
const CITIES = [
  { name: '北京', lon: '116.407526', lat: '39.904030' },
  { name: '天津', lon: '117.200983', lat: '39.084158' },
  { name: '上海', lon: '121.473701', lat: '31.230416' },
  { name: '南京', lon: '118.796877', lat: '32.060255' },
  { name: '杭州', lon: '120.155070', lat: '30.274084' },
  { name: '广州', lon: '113.264385', lat: '23.129112' },
  { name: '深圳', lon: '114.057868', lat: '22.543099' },
  { name: '武汉', lon: '114.305393', lat: '30.593099' },
  { name: '成都', lon: '104.066541', lat: '30.572269' },
  { name: '郑州', lon: '113.625368', lat: '34.746600' },
]
const CITY_KEY = 'claimOrderCity'
const city = ref(readLs(CITY_KEY) || '北京')
const randomizing = ref(false)

const BRANDS = ['一汽奔腾', '大众朗逸', '丰田卡罗拉', '本田雅阁', '日产轩逸', '别克英朗', '比亚迪秦', '吉利帝豪', '长安逸动', '哈弗H6']
// 事故单常见的救援项目组合，第一个是主项目
const CATEGORY_COMBOS = [[1], [1, 4], [1, 13], [1, 10], [4], [14, 12]]

function digits(n: number): string {
  let s = ''
  for (let i = 0; i < n; i++) s += Math.floor(Math.random() * 10)
  return s
}
function randInt(min: number, max: number) {
  return min + Math.floor(Math.random() * (max - min + 1))
}
/** VIN 17 位，不含 I / O / Q */
function randomVin(): string {
  const chars = 'ABCDEFGHJKLMNPRSTUVWXYZ0123456789'
  let s = ''
  for (let i = 0; i < 17; i++) s += chars[Math.floor(Math.random() * chars.length)]
  return s
}

async function randomFill() {
  randomizing.value = true
  try {
    const c = CITIES.find((x) => x.name === city.value) ?? CITIES[0]
    writeLs(CITY_KEY, c.name)
    const year = new Date().getFullYear()
    const combo = CATEGORY_COMBOS[Math.floor(Math.random() * CATEGORY_COMBOS.length)]

    // 救援地址：城市中心 10 km 内随机点 → 逆地理
    let rescue = randomPointInCircle(c, 10000)
    let rescueAddr = ''
    let prefix = ''
    for (let i = 0; i < 4 && !rescueAddr; i++) {
      try {
        const r = await regeoPoint(rescue.lon, rescue.lat)
        if (r) { rescueAddr = r.address; prefix = platePrefixOf(r.province, r.city) }
        else rescue = randomPointInCircle(c, 10000)
      } catch {
        break
      }
    }

    // 目的地：拖车类才要，5~20 km 外随机方位
    let dest = { lon: '', lat: '' }
    let destAddr = ''
    if (combo.some((v) => CATEGORIES_NEED_DEST.has(v))) {
      dest = offsetPoint(rescue.lon, rescue.lat, randInt(5, 20) * 1000, Math.random() * 360)
      try {
        destAddr = (await regeoPoint(dest.lon, dest.lat))?.address ?? ''
      } catch { /* 用坐标兜底 */ }
      if (!destAddr) destAddr = `${dest.lon},${dest.lat}`
    }

    Object.assign(form, {
      accidentNo: `C0211${digits(4)}${year}${digits(6)}`,
      caseReptTime: nowStr(),
      policyNo: `10211${digits(2)}${year}${digits(8)}`,
      estimateNo: digits(8),
      estimateFee: String(randInt(3, 30) * 50),
      surveyorCode: `0104${digits(4)}`,
      surveyorName: randomName(),
      surveyorPhone: randomPhone(),
      userName: randomName(),
      userPhone: randomPhone(),
      vehNo: randomPlate(prefix || '京A'),
      vehIdentiNum: randomVin(),
      vehBrand: BRANDS[Math.floor(Math.random() * BRANDS.length)],
      rescueType: 0,
      rescueCategory: combo[0],
      categoryExt: [...combo],
      rescueAddress: rescueAddr || `${rescue.lon},${rescue.lat}`,
      rescueAddrLon: rescue.lon,
      rescueAddrLat: rescue.lat,
      expdestAddress: destAddr,
      expdestLon: dest.lon,
      expdestLat: dest.lat,
    })
    if (!rescueAddr) ElMessage.warning('逆地理失败，救援地址先用坐标代替，可手动改')
    else ElMessage.success('已随机填充')
  } finally {
    randomizing.value = false
  }
}

// ---------- 提交 ----------
const loading = ref(false)
const result = ref<ClaimResult | null>(null)
const errorMsg = ref('')

async function submit() {
  const valid = await formRef.value?.validate().catch(() => false)
  if (!valid) return
  loading.value = true
  result.value = null
  errorMsg.value = ''
  const payload = buildPayload()
  let ok: boolean | undefined
  try {
    const r = await claimApi.allotOrder(payload)
    result.value = r
    ok = r.ok
    if (r.ok) {
      if (r.caseId) {
        handoff.setOrderCaseId(r.caseId)
        ElMessage.success(`下单成功，订单号 ${r.caseId} 已带入单任务模拟`)
      } else {
        ElMessage.success('下单成功')
      }
    } else {
      ElMessage.error(r.message || '下单失败')
    }
  } catch (e) {
    ok = false
    errorMsg.value = (e as Error).message
    ElMessage.error(errorMsg.value || '下单失败')
  } finally {
    loading.value = false
    pushHistory(payload, ok)
  }
}

async function copyPayload() {
  try {
    await navigator.clipboard.writeText(JSON.stringify(buildPayload()))
    ElMessage.success('报文已复制')
  } catch {
    previewVisible.value = true
    ElMessage.warning('复制失败，已展开报文，请手动复制')
  }
}

// ---------- 报文预览 / 导入 ----------
const previewVisible = ref(false)
const importVisible = ref(false)
const importText = ref('')
function doImport() {
  try {
    const p = JSON.parse(importText.value)
    if (!p || typeof p !== 'object' || Array.isArray(p)) throw new Error('不是 JSON 对象')
    applyPayload(p)
    importVisible.value = false
    ElMessage.success('已带入表单')
  } catch (e) {
    ElMessage.error('解析失败：' + (e as Error).message)
  }
}

// ---------- 历史 ----------
const HISTORY_KEY = 'claimOrderHistory'
interface HistoryEntry {
  time: string
  ok?: boolean
  form: ClaimOrderPayload
}
const history = ref<HistoryEntry[]>([])

function pushHistory(payload: ClaimOrderPayload, ok?: boolean) {
  history.value = [{ time: new Date().toISOString(), ok, form: payload }, ...history.value].slice(0, 8)
  writeLs(HISTORY_KEY, JSON.stringify(history.value))
}
function applyHistory(h: HistoryEntry) {
  applyPayload(h.form)
  ElMessage.success('已带入历史数据')
}

// ---------- 工具 ----------
function nowStr(): string {
  const d = new Date()
  const p = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
}
function formatTime(iso: string) {
  const d = new Date(iso)
  const p = (n: number) => String(n).padStart(2, '0')
  return `${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`
}
function readLs(key: string): string | null {
  try { return localStorage.getItem(key) } catch { return null }
}
function writeLs(key: string, value: string) {
  try { localStorage.setItem(key, value) } catch { /* 隐私模式等 */ }
}

onMounted(() => {
  try {
    const raw = readLs(HISTORY_KEY)
    if (raw) history.value = JSON.parse(raw)
  } catch { /* 坏数据忽略 */ }
  doPing()
})
</script>

<style scoped>
@media (max-width: 768px) {
  .claim-page { flex-direction: column; height: auto; }
  .claim-side { width: 100%; }
}
</style>
