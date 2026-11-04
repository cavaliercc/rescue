<template>
  <el-dialog :model-value="modelValue" title="一键生成" width="560px" destroy-on-close append-to-body @update:model-value="close">
    <el-form :model="opts" label-width="110px" size="default">
      <el-form-item label="生成到">
        <el-radio-group v-model="opts.level">
          <el-radio-button value="cat">分类</el-radio-button>
          <el-radio-button value="scene">场景</el-radio-button>
          <el-radio-button value="branch">客户分支</el-radio-button>
        </el-radio-group>
      </el-form-item>

      <el-form-item label="生成位置">
        <div class="rg-plan">
          <div v-for="(line, i) in plan" :key="i" class="rg-plan-line">
            <el-icon class="rg-plan-icon" :class="{ 'rg-plan-icon--new': line.isNew }">
              <component :is="line.isNew ? Plus : Right" />
            </el-icon>
            <span>{{ line.text }}</span>
          </div>
        </div>
      </el-form-item>

      <el-form-item label="生成数量">
        <el-input-number v-model="opts.count" :min="1" :max="20" />
        <span class="rg-tip">一次最多 20 个，逐个提交</span>
      </el-form-item>

      <el-form-item label="名称来源">
        <el-radio-group v-model="opts.source">
          <el-radio value="local" :disabled="!localReady">本地《报备.xlsx》配置</el-radio>
          <el-radio value="mock">造数编号</el-radio>
        </el-radio-group>
        <span v-if="!localReady" class="rg-tip">本地还没有配置，先去「本地场景（模拟用）」恢复默认</span>
      </el-form-item>

      <el-form-item v-if="opts.source === 'mock'" label="名称前缀">
        <el-input v-model="opts.prefix" maxlength="12" show-word-limit class="rg-w" placeholder="造数" />
      </el-form-item>

      <el-form-item v-if="opts.level === 'scene'" label="配客户分支">
        <el-switch v-model="opts.withBranch" active-text="每个场景配 1 个" inactive-text="只建场景" />
        <div class="rg-tip rg-tip--block">场景下没有客户分支，规则不会生效（适用客户 / 录入类型 / 系统回复都挂在分支上）</div>
      </el-form-item>

      <div v-if="opts.source === 'local'" class="rg-note">
        <div class="rg-note-title">按本地配置生成</div>
        <div class="rg-note-body">
          名称取本地还没推上平台的那些（本地一级 → 平台分类，场景 → 场景；本地二级平台上没有对应层），客户分支的 适用客户 / 服务类型 / 录入类型 /
          系统回复 / 报备客户模板 / 客服介入 一并照搬。本地的「排除客户」平台没有对应语义，会按「全部客户」建并在分支说明里注明；
          模板占位符两边不是一套，平台只认 {workId} {SDAAServerNo} {vehNo} {category} {remark} {destAddress} {bookTime}。
        </div>
      </div>

      <div class="rg-warn">
        <el-icon><WarningFilled /></el-icon>
        <span>生成的内容会真实写入 SOS 平台的报备配置，建完可在本页逐个删除。</span>
      </div>
    </el-form>

    <template #footer>
      <el-button @click="close(false)">取消</el-button>
      <el-button type="primary" :loading="submitting" @click="submit">
        生成 {{ opts.count }} 个{{ levelLabel }}
      </el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, reactive } from 'vue'
import { Plus, Right, WarningFilled } from '@element-plus/icons-vue'

export type GenLevel = 'cat' | 'scene' | 'branch'

export interface ReportGenOptions {
  level: GenLevel
  count: number
  /** local = 照搬本地《报备.xlsx》配置；mock = 前缀 + 编号 */
  source: 'local' | 'mock'
  /** 生成场景时顺带建一个客户分支 */
  withBranch: boolean
  prefix: string
}

const props = defineProps<{
  modelValue: boolean
  /** 页面上当前选中的分类，空串表示没选中——没选中就先自动新建 */
  catName: string
  /** 当前分类下已有的场景名（客户分支挂在第一个场景上） */
  sceneNames: string[]
  /** 本地配置是否有数据，没有就不能按本地生成 */
  localReady: boolean
  submitting?: boolean
}>()

const emit = defineEmits<{
  'update:modelValue': [boolean]
  generate: [opts: ReportGenOptions]
}>()

const STORE_KEY = 'report_gen_opts'

const opts = reactive<ReportGenOptions>({
  level: 'scene',
  count: 3,
  source: 'local',
  withBranch: true,
  prefix: '造数',
})

try {
  Object.assign(opts, JSON.parse(localStorage.getItem(STORE_KEY) || '{}'))
} catch {
  // 忽略坏数据
}
if (!props.localReady) opts.source = 'mock'

const LEVEL_LABELS: Record<GenLevel, string> = { cat: '分类', scene: '场景', branch: '客户分支' }
// 旧版本存过 l1 / l2（平台还有大类 + 二级分类时），读回来不认就落到场景
if (!(opts.level in LEVEL_LABELS)) opts.level = 'scene'
const levelLabel = computed(() => LEVEL_LABELS[opts.level])

/**
 * 生成位置预览：选中哪一层就从哪一层往下补——
 * 选中分类直接在它下面生成，没选中就先自动新建一个
 */
const plan = computed<Array<{ text: string; isNew: boolean }>>(() => {
  const lines: Array<{ text: string; isNew: boolean }> = []
  const need = opts.level
  if (need !== 'cat') {
    lines.push(props.catName
      ? { text: `分类：${props.catName}`, isNew: false }
      : { text: '分类：没有选中，先自动新建一个', isNew: true })
  }
  if (need === 'branch') {
    lines.push(props.catName && props.sceneNames.length
      ? { text: `场景：${props.sceneNames[0]}`, isNew: false }
      : { text: '场景：该分类下还没有，先自动新建一个', isNew: true })
  }
  const where =
    need === 'cat' ? '新建 %n 个分类'
    : need === 'scene' ? `在上面的分类下新建 %n 个场景${opts.withBranch ? '，每个配 1 个客户分支' : ''}`
    : '在上面的场景下新建 %n 个客户分支'
  lines.push({ text: where.replace('%n', String(opts.count)), isNew: true })
  return lines
})

function submit() {
  if (opts.source === 'local' && !props.localReady) {
    opts.source = 'mock'
  }
  localStorage.setItem(STORE_KEY, JSON.stringify(opts))
  emit('generate', { ...opts })
}

function close(value: boolean) {
  emit('update:modelValue', value)
}
</script>

<style scoped>
.rg-w { width: 220px; }
.rg-tip { margin-left: 10px; font-size: 12px; color: var(--rc-text-3); }
.rg-tip--block { margin-left: 0; display: block; line-height: 1.7; }
.rg-plan {
  width: 100%; display: flex; flex-direction: column; gap: 4px;
  background: var(--rc-surface-2); border-radius: var(--rc-radius-sm); padding: 8px 12px;
  font-size: 12px; line-height: 1.8; color: var(--rc-text-2);
}
.rg-plan-line { display: flex; align-items: center; gap: 6px; }
.rg-plan-icon { color: var(--rc-text-3); font-size: 12px; }
.rg-plan-icon--new { color: var(--el-color-primary); }
.rg-note {
  font-size: 12px; line-height: 1.7; color: var(--rc-text-2);
  background: var(--rc-surface-2); border-radius: var(--rc-radius-sm); padding: 10px 12px; margin-bottom: 10px;
}
.rg-note-title { font-weight: 700; color: var(--rc-text); margin-bottom: 4px; }
.rg-note-body { color: var(--rc-text-3); }
.rg-warn {
  display: flex; gap: 8px; align-items: flex-start;
  font-size: 12px; line-height: 1.7; color: var(--rc-warning);
  background: var(--rc-warning-soft); border-radius: var(--rc-radius-sm); padding: 10px 12px;
}
</style>
