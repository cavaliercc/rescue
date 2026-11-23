<template>
  <el-dialog
    :model-value="modelValue" title="外部平台令牌（esb-token）" width="640px"
    append-to-body class="token-dialog" @update:model-value="emit('update:modelValue', $event)" @open="onOpen"
  >
    <p class="td-intro">
      自动登录拿不到令牌时，在这里贴一个从平台网页复制的 <code>esb-token</code>。
      填了之后后端<b>优先用它、不再自动登录</b>；点「清除」恢复自动登录。
    </p>
    <details class="td-howto">
      <summary>从哪里复制？</summary>
      <ol>
        <li>浏览器打开平台网页并登录（坐席令牌用坐席账号，报备令牌用救援公司账号）</li>
        <li>按 F12 打开开发者工具 → 「网络 / Network」，刷新一下页面</li>
        <li>点任意一个 <code>/api/</code> 开头的请求 → 「请求标头」里 <code>esb-token</code> 的值</li>
      </ol>
      <p>整行 <code>esb-token: xxx</code> 连前缀一起粘也可以，后端会自己去掉。</p>
    </details>

    <el-alert
      v-if="store.status && !store.status.persistent" type="warning" :closable="false" show-icon class="td-alert"
      title="数据库不可用：令牌只存在后端内存里，后端重启后要重新填写"
    />

    <section v-for="slot in SLOTS" :key="slot.role" class="td-slot">
      <header class="td-slot-head">
        <div>
          <div class="td-slot-title">{{ slot.title }}</div>
          <div class="td-slot-sub">{{ slot.sub }}<template v-if="account(slot.role)"> · 账号 <span class="rc-mono">{{ account(slot.role) }}</span></template></div>
        </div>
        <el-tag :type="tagOf(slot.role).type" effect="light" round>{{ tagOf(slot.role).text }}</el-tag>
      </header>

      <div v-if="current(slot.role)?.set" class="td-current">
        <span class="rc-mono td-preview">{{ current(slot.role)?.preview }}</span>
        <span class="td-meta">（{{ current(slot.role)?.length }} 位，{{ fmt(current(slot.role)?.updatedAt) }} 填写）</span>
      </div>

      <el-input
        v-model="drafts[slot.role]" type="textarea" :rows="2" resize="none"
        :placeholder="current(slot.role)?.set ? '粘贴新令牌以替换当前的' : '粘贴 esb-token'"
      />

      <div v-if="results[slot.role]" class="td-result" :class="results[slot.role]!.ok ? 'is-ok' : 'is-bad'">
        {{ results[slot.role]!.message }}
      </div>

      <div class="td-actions">
        <el-button
          type="primary" :disabled="!drafts[slot.role].trim()" :loading="busy[slot.role] === 'save'"
          @click="save(slot.role)"
        >保存并校验</el-button>
        <el-button
          :disabled="!current(slot.role)?.set || !!busy[slot.role]" :loading="busy[slot.role] === 'verify'"
          @click="verify(slot.role)"
        >校验</el-button>
        <el-button
          type="danger" plain :disabled="!current(slot.role)?.set || !!busy[slot.role]"
          :loading="busy[slot.role] === 'clear'" @click="clear(slot.role)"
        >清除</el-button>
      </div>
    </section>
  </el-dialog>
</template>

<script setup lang="ts">
import { reactive } from 'vue'
import { ElMessage } from 'element-plus'
import type { ManualTokenRole, ManualTokenSlot } from '@/api/externalToken'
import { useExternalTokenStore } from '@/stores/externalToken'

defineProps<{ modelValue: boolean }>()
const emit = defineEmits<{ 'update:modelValue': [boolean] }>()

const store = useExternalTokenStore()

const SLOTS: { role: ManualTokenRole; title: string; sub: string }[] = [
  { role: 'operator', title: '坐席令牌', sub: '订单查询 / 建单 / 派单 / 车辆 / 报备配置等全部坐席接口' },
  { role: 'supplier', title: '报备账号令牌', sub: '只在「同步到平台」提交问题报备时用，须是订单所属救援公司的账号' },
]

const drafts = reactive<Record<ManualTokenRole, string>>({ operator: '', supplier: '' })
const busy = reactive<Record<ManualTokenRole, '' | 'save' | 'verify' | 'clear'>>({ operator: '', supplier: '' })
const results = reactive<Record<ManualTokenRole, { ok: boolean; message: string } | null>>({ operator: null, supplier: null })

function current(role: ManualTokenRole): ManualTokenSlot | undefined {
  return store.status?.[role]
}
function account(role: ManualTokenRole) {
  return current(role)?.account || ''
}

function tagOf(role: ManualTokenRole): { type: 'info' | 'success' | 'danger' | 'primary'; text: string } {
  const s = current(role)
  if (!s?.set) return { type: 'info', text: role === 'operator' ? '自动登录' : '自动登录 / 未配置' }
  if (s.rejectedAt && (!s.verifiedAt || s.rejectedAt > s.verifiedAt)) return { type: 'danger', text: '已被平台拒绝' }
  if (s.verifiedAt) return { type: 'success', text: '手动 · 已校验' }
  return { type: 'primary', text: '手动 · 未校验' }
}

function fmt(ms?: number) {
  if (!ms) return ''
  const d = new Date(ms)
  const p = (n: number) => String(n).padStart(2, '0')
  return `${d.getMonth() + 1}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`
}

function onOpen() {
  results.operator = null
  results.supplier = null
  store.load()
}

async function save(role: ManualTokenRole) {
  busy[role] = 'save'
  results[role] = null
  try {
    await store.save(role, drafts[role])
    drafts[role] = ''
    ElMessage.success('已保存，正在校验…')
  } catch {
    busy[role] = ''
    return // http 拦截器已弹错误
  }
  await runVerify(role)
}

async function verify(role: ManualTokenRole) {
  busy[role] = 'verify'
  results[role] = null
  await runVerify(role)
}

async function runVerify(role: ManualTokenRole) {
  busy[role] = 'verify'
  try {
    results[role] = await store.verify(role)
  } catch (e) {
    results[role] = { ok: false, message: e instanceof Error ? e.message : '校验失败' }
  } finally {
    busy[role] = ''
  }
}

async function clear(role: ManualTokenRole) {
  busy[role] = 'clear'
  try {
    await store.clear(role)
    results[role] = null
    ElMessage.success('已清除，恢复自动登录')
  } catch { /* 拦截器已弹 */ } finally {
    busy[role] = ''
  }
}
</script>

<style scoped>
.td-intro { margin: 0 0 8px; color: var(--rc-text-2); line-height: 1.7; }
.td-intro code, .td-howto code {
  font-family: var(--rc-mono, monospace);
  font-size: 12px;
  padding: 1px 5px;
  border-radius: 4px;
  background: var(--rc-surface-2);
}
.td-howto { margin-bottom: 12px; color: var(--rc-text-2); font-size: 13px; }
.td-howto summary { cursor: pointer; color: var(--rc-primary); width: fit-content; }
.td-howto ol { margin: 6px 0 4px; padding-left: 20px; line-height: 1.8; }
.td-howto p { margin: 0; }
.td-alert { margin-bottom: 12px; }

.td-slot {
  padding: 14px 16px;
  border: 1px solid var(--rc-border);
  border-radius: var(--rc-radius, 10px);
  background: var(--rc-surface-2);
}
.td-slot + .td-slot { margin-top: 12px; }
.td-slot-head { display: flex; justify-content: space-between; align-items: flex-start; gap: 12px; margin-bottom: 10px; }
.td-slot-title { font-weight: 700; color: var(--rc-text); }
.td-slot-sub { margin-top: 2px; font-size: 12px; color: var(--rc-text-3); line-height: 1.5; }
.td-current { margin-bottom: 8px; font-size: 13px; }
.td-preview { color: var(--rc-text); }
.td-meta { color: var(--rc-text-3); }
.td-result { margin-top: 8px; font-size: 13px; line-height: 1.6; word-break: break-all; }
.td-result.is-ok { color: var(--rc-success); }
.td-result.is-bad { color: var(--rc-danger); }
.td-actions { display: flex; flex-wrap: wrap; gap: 8px; margin-top: 10px; }
.td-actions .el-button + .el-button { margin-left: 0; }

@media (max-width: 768px) {
  :global(.token-dialog) { width: calc(100vw - 32px) !important; }
}
</style>
