<template>
  <el-dialog
    :model-value="modelValue" title="随机规则" width="660px"
    destroy-on-close append-to-body @update:model-value="close"
  >
    <el-form label-width="110px" size="default">
      <el-form-item label="范围">
        <el-radio-group v-model="opts.scope">
          <el-radio value="all">全部场景（{{ scenes.length }}）</el-radio>
          <el-radio value="current" :disabled="!currentScenes.length">
            当前类型{{ currentLabel ? `「${currentLabel}」` : '' }}（{{ currentScenes.length }}）
          </el-radio>
        </el-radio-group>
      </el-form-item>

      <el-form-item label="随机哪些">
        <el-checkbox-group v-model="opts.fields">
          <el-checkbox value="customers">适用客户</el-checkbox>
          <el-checkbox value="inputType">录入类型</el-checkbox>
          <el-checkbox value="notify">是否报备客户</el-checkbox>
          <el-checkbox value="cs">客服介入</el-checkbox>
        </el-checkbox-group>
      </el-form-item>

      <template v-if="opts.fields.includes('customers')">
        <el-form-item label="每场景客户数">
          <el-input-number v-model="opts.minCount" :min="1" :max="opts.maxCount" style="width: 110px" />
          <span class="lr-sep">~</span>
          <el-input-number v-model="opts.maxCount" :min="opts.minCount" :max="20" style="width: 110px" />
          <span class="lr-tip">从系统客户名录（{{ customers.length }} 家）里抽，适用方式改为「适用客户」</span>
        </el-form-item>
        <el-form-item label="必含客户">
          <el-select
            v-model="opts.mustInclude"
            multiple filterable allow-create default-first-option
            placeholder="每个场景都带上的客户（可不填）"
            class="w-full"
          >
            <el-option
              v-for="c in customers" :key="c.companyId" :value="c.companyId"
              :label="`${c.shortName || c.companyName} (${c.companyId})`"
            />
          </el-select>
          <div class="lr-tip lr-tip--block">
            模拟报备按订单的来源机构 caseFromOrgId 匹配场景。下单用的来源机构如果不在某个场景的客户里，
            批量模拟时这个场景就匹配不上——所以默认带上多订单页上次用的来源机构。
          </div>
        </el-form-item>
      </template>
    </el-form>

    <div class="lr-preview">
      <div class="lr-preview-head">
        <span class="lr-preview-title">预览 · {{ targets.length }} 个场景</span>
        <el-button link type="primary" size="small" :disabled="running" @click="reroll">重新随机</el-button>
      </div>
      <div v-if="!targets.length" class="lr-tip">范围内没有场景</div>
      <template v-else>
        <div v-if="opts.fields.includes('inputType')" class="lr-row">
          <span class="lr-label">录入类型</span>
          <el-tag v-for="t in INPUT_TYPES" :key="t.value" size="small" effect="plain" :type="stats.input[t.value] ? 'primary' : 'danger'">
            {{ t.label }} {{ stats.input[t.value] ?? 0 }}
          </el-tag>
        </div>
        <div v-if="opts.fields.includes('notify')" class="lr-row">
          <span class="lr-label">报备客户</span>
          <el-tag size="small" effect="plain" :type="stats.notify.yes ? 'success' : 'danger'">是 {{ stats.notify.yes }}</el-tag>
          <el-tag size="small" effect="plain" :type="stats.notify.no ? 'info' : 'danger'">否 {{ stats.notify.no }}</el-tag>
          <span v-if="opts.fields.includes('inputType')" class="lr-tip">录入类型是「报备客户」的场景固定为「是」</span>
        </div>
        <div v-if="opts.fields.includes('cs')" class="lr-row">
          <span class="lr-label">客服介入</span>
          <el-tag size="small" effect="plain" :type="stats.cs.yes ? 'danger' : 'info'">介入 {{ stats.cs.yes }}</el-tag>
          <el-tag size="small" effect="plain" type="info">无需 {{ stats.cs.no }}</el-tag>
        </div>
        <div v-if="opts.fields.includes('customers')" class="lr-row">
          <span class="lr-label">适用客户</span>
          <span class="lr-tip lr-tip--inline">
            每场景 {{ stats.minPer }}~{{ stats.maxPer }} 家，共用到 {{ stats.distinct }} / {{ customers.length }} 家
          </span>
        </div>
        <div v-for="w in warnings" :key="w" class="lr-warn-line">{{ w }}</div>
      </template>
    </div>

    <template #footer>
      <el-button @click="close(false)">取消</el-button>
      <el-button
        type="primary" :loading="running"
        :disabled="!targets.length || !opts.fields.length || (opts.fields.includes('customers') && !customers.length)"
        @click="apply"
      >
        应用到 {{ targets.length }} 个场景
      </el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  reportApi, INPUT_TYPES,
  type ReportCategory, type ReportCustomer, type ReportScene,
} from '@/api/report'
import { applyChange, planRandomRules, type RandomChange, type RandomField } from '@/utils/reportRandom'

interface RandomOptions {
  scope: 'all' | 'current'
  fields: RandomField[]
  minCount: number
  maxCount: number
  mustInclude: Array<number | string>
}

const props = defineProps<{
  modelValue: boolean
  scenes: ReportScene[]
  categories: ReportCategory[]
  customers: ReportCustomer[]
  /** 页面左侧当前选中的类型（一级展开到其下所有二级） */
  currentCategoryId: number | null
}>()

const emit = defineEmits<{
  'update:modelValue': [boolean]
  done: []
}>()

const STORE_KEY = 'report_random_opts'

const opts = reactive<RandomOptions>({
  scope: 'all',
  fields: ['customers', 'inputType', 'notify'],
  minCount: 4,
  maxCount: 5,
  mustInclude: [],
})

try {
  Object.assign(opts, JSON.parse(localStorage.getItem(STORE_KEY) || '{}'))
} catch {
  // 忽略坏数据
}
// 没存过必含客户时，带上多订单页上次用的来源机构（批量模拟的订单都是它）
if (!localStorage.getItem(STORE_KEY)) {
  try {
    const org = JSON.parse(localStorage.getItem('multiOrderCond') || '{}').caseFromOrgId
    if (org) opts.mustInclude = [Number(org)]
  } catch {
    // 忽略
  }
}

const running = ref(false)

const currentIds = computed<number[]>(() => {
  const cat = props.categories.find((c) => c.id === props.currentCategoryId)
  if (!cat) return []
  return cat.parentId ? [cat.id] : props.categories.filter((c) => c.parentId === cat.id).map((c) => c.id)
})
const currentLabel = computed(() => props.categories.find((c) => c.id === props.currentCategoryId)?.name ?? '')
const currentScenes = computed(() => props.scenes.filter((s) => currentIds.value.includes(s.categoryId)))
const targets = computed(() => (opts.scope === 'current' ? currentScenes.value : props.scenes))

// ── 随机（规划逻辑在 utils/reportRandom）─────────────────────

const plan = ref<RandomChange[]>([])

function reroll() {
  plan.value = planRandomRules(
    targets.value,
    props.customers.map((c) => Number(c.companyId)),
    {
      fields: opts.fields,
      minCount: opts.minCount,
      maxCount: opts.maxCount,
      mustInclude: opts.mustInclude.map(Number).filter((v) => !Number.isNaN(v)),
    },
  )
}

const stats = computed(() => {
  const input: Record<string, number> = {}
  const notify = { yes: 0, no: 0 }
  const cs = { yes: 0, no: 0 }
  const used = new Set<number>()
  let minPer = Infinity
  let maxPer = 0
  for (const c of plan.value) {
    if (c.inputType) input[c.inputType] = (input[c.inputType] ?? 0) + 1
    if (c.notify !== undefined) c.notify ? notify.yes++ : notify.no++
    if (c.cs !== undefined) c.cs ? cs.yes++ : cs.no++
    if (c.orgIds) {
      c.orgIds.forEach((id) => used.add(id))
      minPer = Math.min(minPer, c.orgIds.length)
      maxPer = Math.max(maxPer, c.orgIds.length)
    }
  }
  return { input, notify, cs, distinct: used.size, minPer: minPer === Infinity ? 0 : minPer, maxPer }
})

const warnings = computed(() => {
  const w: string[] = []
  const n = targets.value.length
  if (opts.fields.includes('inputType') && n < INPUT_TYPES.length) {
    w.push(`场景只有 ${n} 个，少于 ${INPUT_TYPES.length} 种录入类型，覆盖不全`)
  }
  if (opts.fields.includes('notify') && (!stats.value.notify.yes || !stats.value.notify.no)) {
    w.push('报备客户「是 / 否」没能都覆盖到（范围内场景太少，或全是「报备客户」录入类型）')
  }
  if (opts.fields.includes('customers') && opts.mustInclude.length >= opts.maxCount) {
    w.push(`必含客户已有 ${opts.mustInclude.length} 家，不少于上限，每个场景就只有这几家`)
  }
  return w
})

watch(
  () => [props.modelValue, opts.scope, opts.fields.join(), opts.minCount, opts.maxCount, opts.mustInclude.join(),
    props.customers.length, props.scenes.length],
  () => {
    if (props.modelValue) reroll()
  },
  { immediate: true },
)

async function apply() {
  if (!plan.value.length) return
  localStorage.setItem(STORE_KEY, JSON.stringify(opts))
  running.value = true
  let ok = 0
  const failed: string[] = []
  try {
    for (const c of plan.value) {
      try {
        await reportApi.saveScene(applyChange(c))
        ok += 1
      } catch {
        failed.push(c.scene.name)
      }
    }
  } finally {
    running.value = false
  }
  if (failed.length) ElMessage.warning(`已更新 ${ok} 个场景，失败 ${failed.length} 个：${failed.join('、')}`)
  else ElMessage.success(`已随机更新 ${ok} 个场景`)
  emit('done')
  close(false)
}

function close(value: boolean) {
  emit('update:modelValue', value)
}
</script>

<style scoped>
.lr-sep { margin: 0 8px; color: var(--rc-text-3); }
.lr-tip { margin-left: 10px; font-size: 12px; color: var(--rc-text-3); }
.lr-tip--block { margin-left: 0; display: block; line-height: 1.7; }
.lr-tip--inline { margin-left: 0; }
.lr-preview {
  display: flex; flex-direction: column; gap: 8px;
  background: var(--rc-surface-2); border-radius: var(--rc-radius-sm); padding: 10px 12px;
}
.lr-preview-head { display: flex; align-items: center; justify-content: space-between; }
.lr-preview-title { font-weight: 700; font-size: 13px; color: var(--rc-text); }
.lr-row { display: flex; align-items: center; flex-wrap: wrap; gap: 6px; }
.lr-label { width: 64px; flex: none; font-size: 12px; color: var(--rc-text-2); }
.lr-warn-line { font-size: 12px; color: var(--rc-warning); }
</style>
