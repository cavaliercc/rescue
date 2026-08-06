<template>
  <div class="flex flex-col lg:flex-row gap-4 lg:h-full">
    <!-- Left: Form -->
    <el-card class="flex-1 min-w-0 lg:overflow-auto" body-style="padding: 20px;">
      <template #header>
        <span class="font-semibold">任务发起</span>
      </template>

      <el-form
        :model="form"
        :rules="rules"
        ref="formRef"
        :label-width="isMobile ? 'auto' : '140px'"
        :label-position="isMobile ? 'top' : 'right'"
        size="default"
      >
        <el-form-item label="ESB Token">
          <div class="flex items-center gap-2 w-full">
            <el-tag v-if="autoToken" type="success" class="shrink-0">
              <el-icon class="align-middle"><CircleCheck /></el-icon>
              已自动获取
            </el-tag>
            <el-tag v-else-if="tokenLoading" type="info" class="shrink-0">获取中…</el-tag>
            <el-tag v-else type="danger" class="shrink-0">未获取</el-tag>
            <span class="text-xs text-gray-400 dark:text-gray-500 dark:text-gray-400 truncate flex-1">{{ tokenHint }}</span>
            <el-button size="small" :disabled="!autoToken" @click="copyAutoToken">复制</el-button>
            <el-button size="small" :loading="tokenLoading" @click="fetchToken(true)">重新获取</el-button>
          </div>
        </el-form-item>

        <el-form-item label="技师 Token">
          <div class="flex flex-col gap-2 w-full">
            <div class="flex items-center gap-2 w-full">
              <el-tag v-if="techToken" type="success" class="shrink-0">
                <el-icon class="align-middle"><CircleCheck /></el-icon>
                已获取
              </el-tag>
              <el-tag v-else-if="techLoading" type="info" class="shrink-0">获取中…</el-tag>
              <el-tag v-else type="info" class="shrink-0">未获取</el-tag>
              <span class="text-xs text-gray-400 dark:text-gray-500 dark:text-gray-400 truncate flex-1">{{ techHint }}</span>
              <el-button size="small" :disabled="!techToken" @click="copyTechToken">复制</el-button>
              <el-button size="small" :loading="techLoading" @click="fetchTechToken">获取胡伟技师token</el-button>
            </div>
            <div class="flex items-center gap-2 w-full">
              <el-tag v-if="chenToken" type="success" class="shrink-0">
                <el-icon class="align-middle"><CircleCheck /></el-icon>
                已获取
              </el-tag>
              <el-tag v-else-if="chenLoading" type="info" class="shrink-0">获取中…</el-tag>
              <el-tag v-else type="info" class="shrink-0">未获取</el-tag>
              <span class="text-xs text-gray-400 dark:text-gray-500 dark:text-gray-400 truncate flex-1">{{ chenHint }}</span>
              <el-button size="small" :disabled="!chenToken" @click="copyChenToken">复制</el-button>
              <el-button size="small" :loading="chenLoading" @click="fetchChenToken">获取陈123456技师token</el-button>
            </div>
          </div>
        </el-form-item>

        <el-divider content-position="left">车辆信息</el-divider>

        <el-row :gutter="16">
          <el-col :xs="24" :sm="12">
            <el-form-item label="车牌号" prop="vehNo">
              <el-input v-model="form.vehNo" placeholder="例：苏AB0065" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :sm="12">
            <el-form-item label="车辆识别号">
              <el-input v-model="form.vehIdentiNum" placeholder="VIN码（选填）" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :sm="12">
            <el-form-item label="车型代码">
              <el-input v-model="form.carKindCode" placeholder="例：A" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :sm="12">
            <el-form-item label="座位数">
              <el-input-number v-model="form.seatCount" :min="1" :max="99" controls-position="right" class="w-full" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :sm="12">
            <el-form-item label="车辆信息来源">
              <el-input-number v-model="form.userVehInfoFromFlag" :min="0" controls-position="right" class="w-full" placeholder="1" />
            </el-form-item>
          </el-col>
        </el-row>

        <el-divider content-position="left">用户信息</el-divider>

        <el-row :gutter="16">
          <el-col :xs="24" :sm="12">
            <el-form-item label="用户姓名" prop="userName">
              <el-input v-model="form.userName" placeholder="用户姓名" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :sm="12">
            <el-form-item label="用户类型">
              <el-input v-model="form.userType" placeholder="0" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :sm="12">
            <el-form-item label="用户手机" prop="userPhone">
              <el-input v-model="form.userPhone" placeholder="手机号" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :sm="12">
            <el-form-item label="呼入手机">
              <el-input v-model="form.callInPhone" placeholder="同用户手机（选填）" />
            </el-form-item>
          </el-col>
        </el-row>

        <el-divider content-position="left">救援信息</el-divider>

        <el-row :gutter="16">
          <el-col :xs="24" :sm="12">
            <el-form-item label="救援类型" prop="rescueType">
              <el-select v-model="form.rescueType" class="w-full" placeholder="请选择救援类型">
                <el-option :value="0" label="0 - 事故" />
                <el-option :value="1" label="1 - 故障" />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :xs="24" :sm="12">
            <el-form-item label="救援项目" prop="rescueCategory">
              <el-select v-model="form.rescueCategory" class="w-full" placeholder="请选择救援项目" filterable>
                <el-option :value="1"  label="1 - 拖车" />
                <el-option :value="2"  label="2 - 换胎" />
                <el-option :value="3"  label="3 - 搭电" />
                <el-option :value="4"  label="4 - 困境救援" />
                <el-option :value="5"  label="5 - 特殊困境救援" />
                <el-option :value="6"  label="6 - 车库牵引" />
                <el-option :value="7"  label="7 - 简单困境" />
                <el-option :value="8"  label="8 - 送油" />
                <el-option :value="9"  label="9 - 特殊救援" />
                <el-option :value="10" label="10 - 加小轮" />
                <el-option :value="11" label="11 - 拖车+加小轮" />
                <el-option :value="12" label="12 - 地库+加小轮" />
                <el-option :value="13" label="13 - 困境+拖车" />
                <el-option :value="14" label="14 - 地库+拖车" />
                <el-option :value="15" label="15 - 拖车无油无电" />
                <el-option :value="16" label="16 - 充气" />
                <el-option :value="17" label="17 - 加车衣" />
                <el-option :value="18" label="18 - 送水" />
                <el-option :value="19" label="19 - 备用钥匙取送" />
                <el-option :value="20" label="20 - 小修" />
                <el-option :value="21" label="21 - 送防冻液" />
                <el-option :value="22" label="22 - 拖车+搭电" />
                <el-option :value="23" label="23 - 新能源车充电" />
                <el-option :value="24" label="24 - 简单困境+拖车" />
                <el-option :value="25" label="25 - 代客充电" />
                <el-option :value="26" label="26 - 拖车充电" />
                <el-option :value="31" label="31 - 吊车" />
                <el-option :value="32" label="32 - 现场救援(平安)" />
                <el-option :value="33" label="33 - 拖车+吊车" />
                <el-option :value="34" label="34 - 大灾救援" />
                <el-option :value="35" label="35 - 叉车" />
                <el-option :value="36" label="36 - 拖拉机/牵引车" />
                <el-option :value="37" label="37 - 勾车" />
                <el-option :value="41" label="41 - 使用灭火器" />
                <el-option :value="42" label="42 - 下水穿绳(非冬季)" />
                <el-option :value="43" label="43 - 潜水穿绳(非冬季)" />
                <el-option :value="44" label="44 - 使用重型托架" />
                <el-option :value="45" label="45 - 等候费用" />
                <el-option :value="56" label="56 - 城市住宿关怀" />
                <el-option :value="61" label="61 - 车辆定期保养" />
                <el-option :value="65" label="65 - 货车救援" />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :xs="24" :sm="12">
            <el-form-item label="故障描述">
              <el-input v-model="form.malfunctionDesc" placeholder="例：启动不了" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :sm="12">
            <el-form-item label="附加单标志">
              <el-input-number v-model="form.additionalOrderFlag" :min="0" controls-position="right" class="w-full" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :sm="12">
            <el-form-item label="是否拖楼">
              <el-input-number v-model="form.isDragFloor" :min="0" :max="1" controls-position="right" class="w-full" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :sm="12">
            <el-form-item label="备注">
              <el-input v-model="form.remark" placeholder="备注（选填）" />
            </el-form-item>
          </el-col>
        </el-row>

        <el-divider content-position="left">救援地址</el-divider>

        <el-row :gutter="16">
          <el-col :xs="24" :sm="12">
            <el-form-item label="县区代码" prop="rescueCountyCode">
              <el-input v-model="form.rescueCountyCode" placeholder="例：320102" />
            </el-form-item>
          </el-col>
          <el-col :span="24">
            <el-form-item label="救援地址" prop="rescueAddress">
              <el-input
                v-model="form.rescueAddress"
                placeholder="输入地址或经纬度（118.79,32.04）后点搜索"
                @blur="geocodeRescue"
              >
                <template #append>
                  <el-button :loading="geocoding.rescue" :icon="Search" @click="geocodeRescue" />
                </template>
              </el-input>
            </el-form-item>
            <div v-if="form.rescueLon && form.rescueLat" :class="['flex items-center gap-1 -mt-3 mb-3', isMobile ? '' : 'ml-36']">
              <el-icon class="text-green-500"><CircleCheck /></el-icon>
              <span class="text-xs text-gray-500 dark:text-gray-400">{{ form.rescueLon }}, {{ form.rescueLat }}</span>
              <el-button link size="small" @click="form.rescueLon = ''; form.rescueLat = ''">清除</el-button>
            </div>
          </el-col>
          <el-col :xs="24" :sm="12">
            <el-form-item label="经度" prop="rescueLon">
              <el-input v-model="form.rescueLon" placeholder="例：118.795778" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :sm="12">
            <el-form-item label="纬度" prop="rescueLat">
              <el-input v-model="form.rescueLat" placeholder="例：32.044777" />
            </el-form-item>
          </el-col>
        </el-row>

        <el-divider content-position="left">目的地（选填）</el-divider>

        <el-row :gutter="16">
          <el-col :xs="24" :sm="12">
            <el-form-item label="目的地县区代码">
              <el-input v-model="form.expdestCountyCode" placeholder="例：320104" />
            </el-form-item>
          </el-col>
          <el-col :span="24">
            <el-form-item label="目的地地址">
              <el-input
                v-model="form.expdestAddress"
                placeholder="输入地址或经纬度（118.79,32.04）后点搜索"
                @blur="geocodeDest"
              >
                <template #append>
                  <el-button :loading="geocoding.dest" :icon="Search" @click="geocodeDest" />
                </template>
              </el-input>
            </el-form-item>
            <div v-if="form.expdestLon && form.expdestLat" :class="['flex items-center gap-1 -mt-3 mb-3', isMobile ? '' : 'ml-36']">
              <el-icon class="text-green-500"><CircleCheck /></el-icon>
              <span class="text-xs text-gray-500 dark:text-gray-400">{{ form.expdestLon }}, {{ form.expdestLat }}</span>
              <el-button link size="small" @click="form.expdestLon = ''; form.expdestLat = ''">清除</el-button>
            </div>
          </el-col>
          <el-col :xs="24" :sm="12">
            <el-form-item label="目的地经度">
              <el-input v-model="form.expdestLon" placeholder="例：118.788144" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :sm="12">
            <el-form-item label="目的地纬度">
              <el-input v-model="form.expdestLat" placeholder="例：32.007068" />
            </el-form-item>
          </el-col>
        </el-row>

        <el-divider content-position="left">机构信息</el-divider>

        <el-row :gutter="16">
          <el-col :xs="24" :sm="12">
            <el-form-item label="来源机构ID" prop="caseFromOrgId">
              <el-input-number v-model="form.caseFromOrgId" controls-position="right" class="w-full" placeholder="例：1069" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :sm="12">
            <el-form-item label="自动分配机构ID">
              <el-input-number v-model="form.autoAssignToOrgId" controls-position="right" class="w-full" placeholder="例：1057" />
            </el-form-item>
          </el-col>
        </el-row>

        <el-form-item>
          <el-button type="primary" :loading="loading" @click="submit">发起任务</el-button>
          <el-button @click="reset">重置</el-button>
        </el-form-item>
      </el-form>
    </el-card>

    <!-- Right: History + Result -->
    <el-card class="w-full lg:w-80 lg:flex-shrink-0 lg:overflow-auto" body-style="padding: 16px;">
      <template #header>
        <span class="font-semibold">历史 &amp; 结果</span>
      </template>

      <!-- History -->
      <div v-if="history.length" class="mb-3">
        <div class="text-xs font-semibold text-gray-400 dark:text-gray-500 dark:text-gray-400 uppercase tracking-wide mb-2">最近 {{ history.length }} 条记录（点击带入）</div>
        <div
          v-for="(h, i) in history"
          :key="i"
          class="cursor-pointer hover:bg-blue-50 dark:bg-slate-800 active:bg-blue-100 border border-gray-200 dark:border-slate-700 rounded-md p-2 mb-2 transition-colors select-none"
          @click="applyHistory(h)"
        >
          <div class="flex justify-between items-center gap-1">
            <span class="font-medium text-sm text-gray-800 dark:text-gray-100 truncate">{{ (h.data.vehNo as string) || '(无车牌)' }}</span>
            <span class="text-xs text-gray-400 dark:text-gray-500 dark:text-gray-400 shrink-0">{{ formatTime(h.time) }}</span>
          </div>
          <div class="text-xs text-gray-600 dark:text-gray-300 truncate">{{ h.data.userName }} · {{ h.data.userPhone }}</div>
          <div class="text-xs text-gray-400 dark:text-gray-500 dark:text-gray-400 truncate mt-0.5">{{ h.data.rescueAddress }}</div>
        </div>
        <el-divider class="my-3" />
      </div>

      <!-- Result -->
      <div v-if="result !== null">
        <el-tag :type="resultOk ? 'success' : 'danger'" class="mb-3">
          {{ resultOk ? '成功' : '失败' }}
        </el-tag>
        <pre class="text-xs bg-gray-50 dark:bg-slate-950 p-2 rounded overflow-auto max-h-80 whitespace-pre-wrap break-all">{{ JSON.stringify(result, null, 2) }}</pre>
      </div>
      <el-empty v-else description="暂无结果" :image-size="60" />
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { ref, reactive, onMounted, onUnmounted } from 'vue'
import type { FormInstance, FormRules } from 'element-plus'
import { ElMessage } from 'element-plus'
import { Search, CircleCheck } from '@element-plus/icons-vue'
import { taskApi } from '@/api/task'
import type { CreateOrderRequest } from '@/types/task'
import { geocodeAddress } from '@/utils/amap'

const HISTORY_KEY = 'taskCreateHistory'
const MAX_HISTORY = 5

interface HistoryEntry {
  time: string
  data: Record<string, unknown>
}

const history = ref<HistoryEntry[]>([])

// 移动端适配：屏幕宽度 < 768px 时表单标签置顶、栅格单列
const isMobile = ref(false)
function updateIsMobile() {
  isMobile.value = window.innerWidth < 768
}

// 自动获取的 ESB Token（从 sos.jsecode.com/v3 登录获取）
const autoToken = ref('')
const tokenLoading = ref(false)
const tokenHint = ref('页面加载时自动获取')

async function fetchToken(force = false) {
  tokenLoading.value = true
  try {
    const res = force ? await taskApi.refreshToken() : await taskApi.autoLogin()
    autoToken.value = res.token
    tokenHint.value = force ? '已重新获取 token' : '自动登录成功'
  } catch (e: unknown) {
    autoToken.value = ''
    tokenHint.value = e instanceof Error ? e.message : '自动获取失败'
    ElMessage.error('ESB Token 自动获取失败')
  } finally {
    tokenLoading.value = false
  }
}

async function copyAutoToken() {
  if (!autoToken.value) return
  try {
    await navigator.clipboard.writeText(autoToken.value)
    ElMessage.success('已复制 ESB Token')
  } catch {
    ElMessage.error('复制失败，请手动选择复制')
  }
}

// 救援技师 token（独立功能，仅展示+可复制，不参与下单/GPS 流程）
const techToken = ref('')
const techLoading = ref(false)
const techHint = ref('点击获取技师 token')

async function fetchTechToken() {
  techLoading.value = true
  try {
    const res = await taskApi.appLogin('hu')
    techToken.value = res.token
    techHint.value = '胡伟技师登录成功'
  } catch (e: unknown) {
    techToken.value = ''
    techHint.value = e instanceof Error ? e.message : '获取失败'
    ElMessage.error('胡伟技师 Token 获取失败')
  } finally {
    techLoading.value = false
  }
}

async function copyTechToken() {
  if (!techToken.value) return
  try {
    await navigator.clipboard.writeText(techToken.value)
    ElMessage.success('已复制胡伟技师 Token')
  } catch {
    ElMessage.error('复制失败，请手动选择复制')
  }
}

// 陈123456 技师 token（独立功能，仅展示+可复制）
const chenToken = ref('')
const chenLoading = ref(false)
const chenHint = ref('点击获取陈123456技师 token')

async function fetchChenToken() {
  chenLoading.value = true
  try {
    const res = await taskApi.appLogin('chen')
    chenToken.value = res.token
    chenHint.value = '陈123456技师登录成功'
  } catch (e: unknown) {
    chenToken.value = ''
    chenHint.value = e instanceof Error ? e.message : '获取失败'
    ElMessage.error('陈123456技师 Token 获取失败')
  } finally {
    chenLoading.value = false
  }
}

async function copyChenToken() {
  if (!chenToken.value) return
  try {
    await navigator.clipboard.writeText(chenToken.value)
    ElMessage.success('已复制陈123456技师 Token')
  } catch {
    ElMessage.error('复制失败，请手动选择复制')
  }
}

function loadHistory() {
  try {
    const raw = localStorage.getItem(HISTORY_KEY)
    if (raw) history.value = JSON.parse(raw)
  } catch {}
}

function saveHistory() {
  const entry: HistoryEntry = { time: new Date().toISOString(), data: JSON.parse(JSON.stringify(form)) }
  const list = [entry, ...history.value].slice(0, MAX_HISTORY)
  history.value = list
  localStorage.setItem(HISTORY_KEY, JSON.stringify(list))
}

function applyHistory(entry: HistoryEntry) {
  Object.assign(form, entry.data)
  ElMessage.success('已带入历史数据')
}

function formatTime(iso: string) {
  const d = new Date(iso)
  const mm = String(d.getMonth() + 1).padStart(2, '0')
  const dd = String(d.getDate()).padStart(2, '0')
  const hh = String(d.getHours()).padStart(2, '0')
  const mi = String(d.getMinutes()).padStart(2, '0')
  return `${mm}-${dd} ${hh}:${mi}`
}

const formRef = ref<FormInstance>()
const geocoding = reactive({ rescue: false, dest: false })

const LON_LAT_RE = /^(-?\d+\.?\d*),\s*(-?\d+\.?\d*)$/

async function geocodeRescue() {
  const address = form.rescueAddress.trim()
  if (!address) return
  const m = address.match(LON_LAT_RE)
  if (m) { form.rescueLon = m[1]; form.rescueLat = m[2]; return }
  geocoding.rescue = true
  try {
    const r = await geocodeAddress(address)
    if (!r) { ElMessage.warning('救援地址未找到，请修改后重试'); return }
    form.rescueLon = r.lon
    form.rescueLat = r.lat
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    geocoding.rescue = false
  }
}

async function geocodeDest() {
  const address = form.expdestAddress.trim()
  if (!address) return
  const m = address.match(LON_LAT_RE)
  if (m) { form.expdestLon = m[1]; form.expdestLat = m[2]; return }
  geocoding.dest = true
  try {
    const r = await geocodeAddress(address)
    if (!r) { ElMessage.warning('目的地地址未找到，请修改后重试'); return }
    form.expdestLon = r.lon
    form.expdestLat = r.lat
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    geocoding.dest = false
  }
}
const loading = ref(false)
const result = ref<unknown>(null)
const resultOk = ref(false)

const form = reactive({
  // 车辆
  vehNo: '',
  vehIdentiNum: '',
  carKindCode: '',
  seatCount: 5,
  userVehInfoFromFlag: 1,
  // 用户
  userName: '',
  userType: '0',
  userPhone: '',
  callInPhone: '',
  // 救援
  rescueType: 1,
  rescueCategory: 1,
  malfunctionDesc: '',
  additionalOrderFlag: 0,
  isDragFloor: 0,
  remark: '',
  // 救援地址
  rescueCountyCode: '',
  rescueAddress: '',
  rescueLon: '',
  rescueLat: '',
  // 目的地
  expdestCountyCode: '',
  expdestAddress: '',
  expdestLon: '',
  expdestLat: '',
  // 机构
  caseFromOrgId: undefined as number | undefined,
  autoAssignToOrgId: undefined as number | undefined,
})

const rules: FormRules = {
  vehNo: [{ required: true, message: '请输入车牌号', trigger: 'blur' }],
  userName: [{ required: true, message: '请输入用户姓名', trigger: 'blur' }],
  userPhone: [{ required: true, message: '请输入用户手机', trigger: 'blur' }],
  rescueCountyCode: [{ required: true, message: '请输入县区代码', trigger: 'blur' }],
  rescueAddress: [{ required: true, message: '请输入救援地址', trigger: 'blur' }],
  rescueLon: [{ required: true, message: '请输入经度', trigger: 'blur' }],
  rescueLat: [{ required: true, message: '请输入纬度', trigger: 'blur' }],
  rescueType: [{ required: true, message: '请输入救援类型', trigger: 'blur' }],
  rescueCategory: [{ required: true, message: '请输入救援项目', trigger: 'blur' }],
  caseFromOrgId: [{ required: true, message: '请输入来源机构ID', trigger: 'blur' }],
}

onMounted(() => {
  updateIsMobile()
  window.addEventListener('resize', updateIsMobile)
  loadHistory()
  fetchToken()
})

onUnmounted(() => {
  window.removeEventListener('resize', updateIsMobile)
})

async function submit() {
  await formRef.value?.validate(async (valid) => {
    if (!valid) return
    if (!autoToken.value) {
      ElMessage.warning('ESB Token 未获取，请点击"重新获取"')
      return
    }
    saveHistory()
    loading.value = true
    result.value = null
    try {
      const body: CreateOrderRequest = {
        caseFromOrgId: form.caseFromOrgId!,
        additionalOrderFlag: form.additionalOrderFlag,
        rescueType: form.rescueType,
        rescueCategory: form.rescueCategory,
        isDragFloor: form.isDragFloor,
        userName: form.userName,
        userPhone: Number(form.userPhone),
        callInPhone: form.callInPhone ? Number(form.callInPhone) : Number(form.userPhone),
        userType: form.userType,
        userVehInfoFromFlag: form.userVehInfoFromFlag,
        ...(form.malfunctionDesc && { malfunctionDesc: form.malfunctionDesc }),
        ...(form.remark && { remark: form.remark }),
        rescueCountyCode: form.rescueCountyCode,
        rescueAddress: form.rescueAddress,
        rescueLon: form.rescueLon,
        rescueLat: form.rescueLat,
        ...(form.expdestCountyCode && { expdestCountyCode: form.expdestCountyCode }),
        ...(form.expdestAddress && { expdestAddress: form.expdestAddress }),
        ...(form.expdestLon && { expdestLon: form.expdestLon }),
        ...(form.expdestLat && { expdestLat: form.expdestLat }),
        vehNo: form.vehNo,
        ...(form.vehIdentiNum && { vehIdentiNum: form.vehIdentiNum }),
        ...(form.carKindCode && { carKindCode: form.carKindCode }),
        seatCount: form.seatCount,
        ...(form.autoAssignToOrgId && { autoAssignToOrgId: form.autoAssignToOrgId }),
      }
      const data = await taskApi.createOrder(body, autoToken.value)
      result.value = data
      resultOk.value = true
      ElMessage.success('任务发起成功')
    } catch (e: unknown) {
      resultOk.value = false
      result.value = e instanceof Error ? e.message : String(e)
      ElMessage.error('任务发起失败')
    } finally {
      loading.value = false
    }
  })
}

function reset() {
  formRef.value?.resetFields()
  result.value = null
}
</script>
