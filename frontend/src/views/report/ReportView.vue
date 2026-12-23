<template>
  <div class="rp">
    <div class="rp-head">
      <span class="rc-eyebrow">REPORT · 报备</span>
      <h2 class="rp-title">报备话术生成</h2>
    </div>

    <div class="rc-card rp-card">
      <div class="rc-panel-title">订单信息 <span class="rc-sub">查询后自动回填模板里的工单号/车牌/服务项目/目的地</span></div>
      <el-input v-model="caseId" placeholder="订单号 caseId，如：2604102700015" clearable style="max-width: 360px" @keyup.enter="queryOrder">
        <template #append>
          <el-button :loading="querying" @click="queryOrder">查询</el-button>
        </template>
      </el-input>
      <div v-if="orderData" class="rp-order-summary">
        <span>车牌：{{ orderData.vehNo }}</span>
        <span>服务项目：{{ orderData.rescueCategoryName }}</span>
        <span>状态：{{ orderData.caseStatusName }}</span>
        <span v-if="orderData.destAddress">目的地：{{ orderData.destAddress }}</span>
      </div>
    </div>

    <div v-for="s in scenarios" :key="s.key" class="rc-card rp-card">
      <div class="rc-panel-title">{{ s.title }}</div>

      <div class="rp-btns">
        <el-button
          v-for="b in s.buttons"
          :key="b.label"
          type="warning"
          plain
          round
          size="small"
          :icon="Plus"
          @click="insertSnippet(s.key, b.insert)"
        >
          {{ b.label }}
        </el-button>
        <el-button size="small" :icon="RefreshLeft" @click="resetTemplate(s.key)">重置模版</el-button>
      </div>

      <div class="rp-field">
        <label class="rp-label"><span class="rp-required">*</span> 报备客户模板</label>
        <el-input
          v-model="texts[s.key]"
          type="textarea"
          :rows="6"
          maxlength="200"
          show-word-limit
          placeholder="点击上方按钮插入内容，或直接编辑"
        />
      </div>

      <div class="rp-actions">
        <el-button type="primary" :icon="DocumentCopy" @click="copyText(s.key)">复制文案</el-button>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { Plus, RefreshLeft, DocumentCopy } from '@element-plus/icons-vue'
import { taskApi } from '@/api/task'
import type { OrderDetail } from '@/types/task'

type ScenarioKey = 'picc' | 'nonPicc'

interface SnippetButton {
  label: string
  insert: string
}

interface ScenarioConfig {
  key: ScenarioKey
  title: string
  buttons: SnippetButton[]
  defaultTemplate: string
}

const PICC_TEMPLATE =
  '工单号：{workId} 或 服务号：{SDAAServerNo}\n车牌号：{vehNo}\n服务项目：{category}\n报备内容：{remark}'
const NON_PICC_TEMPLATE = '工单号：{workId}\n车牌号：{vehNo}\n服务项目：{category}\n报备内容：{remark}'

// 变更项目 / 客户失联 / 人保预约报备 三个按钮插入多行固定话术，其余按钮都是单行「标签：{token}」
const CHANGE_CATEGORY_SNIPPET =
  '原项目：{oldCategory}\n变更后项目：{category}\n报备内容：报备客户"{oldCategory}"改"{category}"，辛苦老师修改此单项目'
const CUSTOMER_UNREACHABLE_SNIPPET = '报备内容：订单号码联系不上客户，辛苦老师查询是否有其他联系方式'
const PICC_BOOKING_SNIPPET =
  '此单已与客户沟通确认预约\n预约时间点{bookTime}\n客户不愿意联系95518申请，辛苦老师操作'

const scenarios: ScenarioConfig[] = [
  {
    key: 'picc',
    title: '人保客户处理场景',
    defaultTemplate: PICC_TEMPLATE,
    buttons: [
      { label: '甲方工单号', insert: '工单号：{workId}' },
      { label: '人保服务号', insert: '服务号：{SDAAServerNo}' },
      { label: '报案车牌', insert: '车牌号：{vehNo}' },
      { label: '服务项目', insert: '服务项目：{category}' },
      { label: '报备内容', insert: '报备内容：{remark}' },
      { label: '变更项目', insert: CHANGE_CATEGORY_SNIPPET },
      { label: '拖车目的地', insert: '拖车目的地：{destAddress}' },
      { label: '人保预约报备', insert: PICC_BOOKING_SNIPPET },
      { label: '客户失联', insert: CUSTOMER_UNREACHABLE_SNIPPET },
    ],
  },
  {
    key: 'nonPicc',
    title: '非人保客户处理场景',
    defaultTemplate: NON_PICC_TEMPLATE,
    buttons: [
      { label: '甲方工单号', insert: '工单号：{workId}' },
      { label: '报案车牌', insert: '车牌号：{vehNo}' },
      { label: '服务项目', insert: '服务项目：{category}' },
      { label: '报备内容', insert: '报备内容：{remark}' },
      { label: '变更项目', insert: CHANGE_CATEGORY_SNIPPET },
      { label: '拖车目的地', insert: '拖车目的地：{destAddress}' },
      { label: '客户失联', insert: CUSTOMER_UNREACHABLE_SNIPPET },
    ],
  },
]

// 草稿持久化：只存输入过的订单号和两个文本框的当前内容，刷新/切标签页不丢——
// 不存查询到的订单详情本身，避免刷新后展示一份可能已经过期的订单摘要。
const DRAFT_STORAGE_KEY = 'reportDraftConfig'
function loadDraft(): { caseId?: string; picc?: string; nonPicc?: string } {
  try {
    const raw = localStorage.getItem(DRAFT_STORAGE_KEY)
    return raw ? JSON.parse(raw) : {}
  } catch {
    return {}
  }
}
const savedDraft = loadDraft()

const texts = reactive<Record<ScenarioKey, string>>({
  picc: savedDraft.picc ?? PICC_TEMPLATE,
  nonPicc: savedDraft.nonPicc ?? NON_PICC_TEMPLATE,
})

const caseId = ref(savedDraft.caseId ?? '')
const querying = ref(false)
const orderData = ref<OrderDetail | null>(null)

watch(
  () => ({ caseId: caseId.value, picc: texts.picc, nonPicc: texts.nonPicc }),
  (val) => localStorage.setItem(DRAFT_STORAGE_KEY, JSON.stringify(val)),
  { deep: true },
)

// 只有这四个 token 在系统里有真实数据源；{remark}/{oldCategory}/{bookTime}/{SDAAServerNo} 没有对应字段，查完单仍需手填
const TOKEN_FIELD_MAP: Record<string, keyof OrderDetail> = {
  '{workId}': 'workId',
  '{vehNo}': 'vehNo',
  '{category}': 'rescueCategoryName',
  '{destAddress}': 'destAddress',
}

function substituteOrderTokens(text: string): string {
  if (!orderData.value) return text
  let result = text
  for (const [token, field] of Object.entries(TOKEN_FIELD_MAP)) {
    const value = orderData.value[field]
    if (value !== undefined && value !== null && value !== '') {
      result = result.split(token).join(String(value))
    }
  }
  return result
}

async function queryOrder() {
  const id = caseId.value.trim()
  if (!id) { ElMessage.warning('请先输入订单号'); return }
  querying.value = true
  try {
    orderData.value = await taskApi.queryOrder(id)
    texts.picc = substituteOrderTokens(texts.picc)
    texts.nonPicc = substituteOrderTokens(texts.nonPicc)
    ElMessage.success('已获取订单信息，模板与插入按钮会自动带入真实值')
  } catch {
    // error shown by axios interceptor
  } finally {
    querying.value = false
  }
}

// 插入的每一行若与模板中已有某行共享同一个「标签：」前缀，则整行替换，避免同一标签重复出现；
// 否则追加为新的一行（例如"变更项目"里的"原项目/变更后项目"两行、"人保预约报备"整段都没有已存在的同前缀行，均为追加）。
function insertSnippet(key: ScenarioKey, snippet: string) {
  const lines = texts[key].split('\n')
  for (const newLine of snippet.split('\n')) {
    const prefix = newLine.match(/^([^：:]+[：:])/)?.[1]
    const idx = prefix ? lines.findIndex((l) => l.startsWith(prefix)) : -1
    if (idx !== -1) {
      lines[idx] = newLine
    } else {
      lines.push(newLine)
    }
  }
  texts[key] = substituteOrderTokens(lines.join('\n')).slice(0, 200)
}

function resetTemplate(key: ScenarioKey) {
  const scenario = scenarios.find((s) => s.key === key)
  if (scenario) texts[key] = substituteOrderTokens(scenario.defaultTemplate)
}

// navigator.clipboard 只在 HTTPS/localhost 这类安全上下文里可用；这套系统常见部署方式是裸 HTTP 直连
// （无反向代理 TLS），走那种路径时 clipboard API 要么不存在要么写入被拒绝，所以要退回到 execCommand('copy')。
function legacyCopy(text: string): boolean {
  const textarea = document.createElement('textarea')
  textarea.value = text
  textarea.style.position = 'fixed'
  textarea.style.opacity = '0'
  document.body.appendChild(textarea)
  textarea.focus()
  textarea.select()
  let ok = false
  try {
    ok = document.execCommand('copy')
  } catch {
    ok = false
  }
  document.body.removeChild(textarea)
  return ok
}

async function copyText(key: ScenarioKey) {
  const text = texts[key]
  if (window.isSecureContext && navigator.clipboard) {
    try {
      await navigator.clipboard.writeText(text)
      ElMessage.success('已复制到剪贴板')
      return
    } catch {
      // 继续走下面的兼容方案
    }
  }
  if (legacyCopy(text)) {
    ElMessage.success('已复制到剪贴板')
  } else {
    ElMessage.error('复制失败，请手动选中文本复制')
  }
}
</script>

<style scoped>
.rp { display: flex; flex-direction: column; gap: 16px; height: 100%; overflow: auto; }
.rp-head { display: flex; flex-direction: column; }
.rp-title { font-size: 20px; font-weight: 800; color: var(--rc-text); margin-top: 4px; }

.rp-card { padding: 18px 20px; display: flex; flex-direction: column; gap: 14px; }

.rp-order-summary { display: flex; flex-wrap: wrap; gap: 16px; font-size: 13px; color: var(--rc-text-2); }

.rp-btns { display: flex; flex-wrap: wrap; gap: 10px; }
.rp-btns .el-button { margin: 0; }

.rp-field { display: flex; flex-direction: column; gap: 8px; }
.rp-label { font-size: 13px; font-weight: 600; color: var(--rc-text-2); }
.rp-required { color: var(--rc-danger); margin-right: 2px; }

.rp-actions { display: flex; justify-content: flex-end; }
</style>
