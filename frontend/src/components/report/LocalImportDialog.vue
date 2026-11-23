<template>
  <el-dialog
    :model-value="modelValue" title="导入到平台" width="780px" top="4vh"
    destroy-on-close append-to-body @update:model-value="close"
  >
    <div class="li-head">
      <span class="rc-sub">
        勾选本地场景，本地一级 → 平台分类、场景直接挂在分类下（平台没有二级这层，本地二级只用来分组）；
        同名场景平台只建一个，但同名的每条本地场景各推一条客户分支（如「适用客户」+「全部客户」），不会建出重复场景。
      </span>
    </div>

    <div class="li-body">
      <div class="li-tree">
        <div class="li-tree-head">
          <el-input v-model="keyword" size="small" clearable placeholder="按名称筛选" style="width: 200px" />
          <div>
            <el-button link size="small" @click="checkAll(true)">全选</el-button>
            <el-button link size="small" @click="checkAll(false)">清空</el-button>
          </div>
        </div>
        <el-tree
          ref="treeRef"
          :data="treeData"
          node-key="key"
          show-checkbox
          default-expand-all
          :expand-on-click-node="false"
          :filter-node-method="filterNode"
          @check="onCheck"
        >
          <template #default="{ data }">
            <span class="li-node" :class="`li-node--${data.kind}`">
              {{ data.label }}
              <el-tag v-if="data.kind === 'scene' && data.needCustomer" size="small" type="success" effect="plain">报备客户</el-tag>
              <el-tag v-if="data.kind === 'scene' && data.cs" size="small" type="danger" effect="plain">客服介入</el-tag>
            </span>
          </template>
        </el-tree>
      </div>

      <div class="li-side">
        <el-form label-position="top" size="default">
          <el-form-item label="客户分支">
            <el-switch v-model="withBranch" active-text="连同规则一起建" inactive-text="只建场景" />
            <div class="li-tip">
              场景下没有客户分支，适用客户 / 录入类型 / 系统回复这些规则在平台上不会生效
            </div>
          </el-form-item>
          <el-form-item label="同名客户分支">
            <el-switch v-model="overwriteBranch" active-text="覆盖规则" inactive-text="跳过" />
            <div class="li-tip">平台上已有同名分支时，用本地配置改写它，还是原样留着</div>
          </el-form-item>
        </el-form>

        <div class="li-note">
          <div class="li-note-title">两处对不上的地方</div>
          <div class="li-note-body">
            本地的「排除客户」平台没有这个语义，按全部客户建并把原文写进分支说明；
            录入类型按 预约时间/补贴/吊车报价/困境议价 映射，平台字典里没有的码回落成「文本说明」。
          </div>
        </div>

        <div class="li-warn">
          <el-icon><WarningFilled /></el-icon>
          <span>会真实写入平台配置，导入后可在「平台配置」页逐个删除。</span>
        </div>
      </div>
    </div>

    <div v-if="rows.length" class="li-log">
      <el-table :data="rows" size="small" border max-height="220">
        <el-table-column label="路径" min-width="260" show-overflow-tooltip prop="path" />
        <el-table-column label="结果" width="110">
          <template #default="{ row }">
            <el-tag size="small" :type="tagType(row.status)" effect="plain">{{ statusLabel(row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="说明" min-width="180" show-overflow-tooltip prop="note" />
      </el-table>
    </div>

    <template #footer>
      <span class="li-count">已选 {{ picked.scenes }} 个场景 / {{ picked.l1 }} 个分类</span>
      <el-button @click="close(false)">{{ rows.length ? '关闭' : '取消' }}</el-button>
      <el-button type="primary" :loading="running" :disabled="!picked.total" @click="run">
        导入到平台
      </el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { WarningFilled } from '@element-plus/icons-vue'
import { reportCfgApi, type PlatformBranch, type PlatformCategoryNode, type PlatformScene } from '@/api/reportCfg'
import { INPUT_TYPE_DICT } from '@/api/reportCfg'
import type { ReportCategory as LocalCategory, ReportScene as LocalScene } from '@/api/report'
import { IMPORT_BRANCH_NAMES, branchNameOfLocal, toPlatformBranch } from '@/utils/reportMapper'

const props = defineProps<{
  modelValue: boolean
  /** 本地两级类型 */
  categories: LocalCategory[]
  /** 本地场景 */
  scenes: LocalScene[]
}>()

const emit = defineEmits<{
  'update:modelValue': [boolean]
  done: []
}>()

type Status = 'created' | 'reused' | 'updated' | 'skipped' | 'failed'

const STATUS_LABEL: Record<Status, string> = {
  created: '新建', reused: '已存在', updated: '已覆盖', skipped: '跳过', failed: '失败',
}
const TAG_TYPE: Record<Status, 'success' | 'info' | 'warning' | 'danger'> = {
  created: 'success', reused: 'info', updated: 'warning', skipped: 'info', failed: 'danger',
}

interface LogRow { path: string; status: Status; note?: string }

function statusLabel(status: Status): string {
  return STATUS_LABEL[status] ?? status
}
function tagType(status: Status) {
  return TAG_TYPE[status] ?? 'info'
}

interface TreeNode {
  key: string
  label: string
  kind: 'l1' | 'l2' | 'scene'
  id: number
  children?: TreeNode[]
  needCustomer?: boolean
  cs?: boolean
}

const treeRef = ref()
const keyword = ref('')
const withBranch = ref(true)
const overwriteBranch = ref(true)
const running = ref(false)
const rows = ref<LogRow[]>([])
const checkedKeys = ref<string[]>([])

const treeData = computed<TreeNode[]>(() =>
  props.categories
    .filter((c) => !c.parentId)
    .map((l1) => ({
      key: `l1-${l1.id}`, label: l1.name, kind: 'l1' as const, id: l1.id,
      children: props.categories
        .filter((c) => c.parentId === l1.id)
        .map((l2) => ({
          key: `l2-${l2.id}`, label: l2.name, kind: 'l2' as const, id: l2.id,
          children: props.scenes
            .filter((sc) => sc.categoryId === l2.id)
            .map((sc) => ({
              key: `sc-${sc.id}`, label: sc.name, kind: 'scene' as const, id: sc.id!,
              needCustomer: sc.notifyCustomer, cs: sc.csIntervene,
            })),
        })),
    })),
)

watch(keyword, (v) => treeRef.value?.filter(v))
watch(() => props.modelValue, (open) => {
  if (open) rows.value = []
})

function filterNode(value: string, data: TreeNode) {
  return !value || data.label.includes(value)
}

function onCheck() {
  const checked: string[] = treeRef.value?.getCheckedKeys() ?? []
  const half: string[] = treeRef.value?.getHalfCheckedKeys() ?? []
  checkedKeys.value = [...checked, ...half]
}

function checkAll(on: boolean) {
  treeRef.value?.setCheckedKeys(on ? allKeys(treeData.value) : [])
  onCheck()
}

function allKeys(nodes: TreeNode[]): string[] {
  return nodes.flatMap((n) => [n.key, ...allKeys(n.children ?? [])])
}

const picked = computed(() => {
  const keys = new Set(checkedKeys.value)
  const scenes = [...keys].filter((k) => k.startsWith('sc-')).length
  // 只勾了空的一级时也算数（建出分类就行）；二级平台上不建，不单独计数
  const l1 = treeData.value.filter((n) => keys.has(n.key)).length
  return { scenes, l1, total: scenes + l1 }
})

// ── 导入 ──────────────────────────────────────────────────────

/** 平台分类列表，导入过程中按名字找、建完重拉 */
const platformTree = ref<PlatformCategoryNode[]>([])

function findCat(name: string) {
  return platformTree.value.find((c) => c.categoryName === name) ?? null
}

/** 按名字找分类，没有就建出来再重拉一次把编号捞回来 */
async function ensureCategory(name: string): Promise<{ node: PlatformCategoryNode | null; status: Status }> {
  const exist = findCat(name)
  if (exist) return { node: exist, status: 'reused' }
  await reportCfgApi.addCategory({ categoryName: name })
  platformTree.value = await reportCfgApi.categoryTree()
  const found = findCat(name)
  return { node: found, status: found ? 'created' : 'failed' }
}

async function run() {
  running.value = true
  rows.value = []
  const log = (path: string, status: Status, note?: string) => rows.value.push({ path, status, note })
  try {
    const [tree, dict] = await Promise.all([reportCfgApi.categoryTree(), reportCfgApi.dict(INPUT_TYPE_DICT)])
    platformTree.value = tree
    const dictCodes = dict.map((d) => d.value)
    const keys = new Set(checkedKeys.value)

    for (const l1 of treeData.value) {
      if (!keys.has(l1.key)) continue
      let cat: PlatformCategoryNode | null = null
      try {
        const r = await ensureCategory(l1.label)
        cat = r.node
        log(l1.label, r.status)
      } catch (e) {
        log(l1.label, 'failed', msgOf(e))
        continue
      }
      if (!cat) continue

      // 本地二级在平台上没有对应层：把一级下勾中的场景收拢到一起（不去重——
      // 同名场景平台只建一个，但每条本地场景各推一条客户分支，如「适用客户」+「全部客户」）
      const picked: TreeNode[] = []
      for (const l2 of l1.children ?? []) {
        for (const sc of l2.children ?? []) {
          if (keys.has(sc.key)) picked.push(sc)
        }
      }
      if (picked.length) await importScenes(l1.label, cat.categoryId, picked, dictCodes, log)
    }
    emit('done')
    const failed = rows.value.filter((r) => r.status === 'failed').length
    if (failed) ElMessage.warning(`导入完成，${failed} 项失败，见下方明细`)
    else ElMessage.success('导入完成')
  } catch (e) {
    ElMessage.error('导入中断：' + msgOf(e))
  } finally {
    running.value = false
  }
}

/**
 * 一个分类下的场景：**同名场景平台只建一个**，但同名的每条本地场景**各推一条客户分支**
 * （例如「修改项目」的 适用客户(限定) + 全部客户(其他) 两条，都挂在同一个平台场景下）。
 */
async function importScenes(
  catName: string, catId: string, picked: TreeNode[],
  dictCodes: number[], log: (p: string, s: Status, n?: string) => void,
) {
  let list: PlatformScene[] = []
  try {
    list = await reportCfgApi.sceneTree(catId)
  } catch (e) {
    picked.forEach((sc) => log(`${catName} / ${sc.label}`, 'failed', msgOf(e)))
    return
  }

  // 1) 建场景：同名只建一个
  const names = [...new Set(picked.map((sc) => sc.label))]
  let dirty = false
  for (const name of names) {
    const path = `${catName} / ${name}`
    if (list.some((x) => x.categoryName === name)) {
      log(path, 'reused')
      continue
    }
    try {
      await reportCfgApi.addCategory({ parentCategoryId: catId, categoryName: name })
      dirty = true
      log(path, 'created')
    } catch (e) {
      log(path, 'failed', msgOf(e))
    }
  }
  // 平台新增不回传编号，建过就重拉一次把场景编号捞回来
  if (dirty) list = await reportCfgApi.sceneTree(catId)
  if (!withBranch.value) return

  // 2) 分支：按场景名分组，组内每条本地场景各推一条分支
  const items: PlatformBranch[] = []
  const labels: string[] = []
  const byName = new Map<string, TreeNode[]>()
  for (const sc of picked) {
    const arr = byName.get(sc.label) ?? []
    arr.push(sc)
    byName.set(sc.label, arr)
  }

  for (const [name, group] of byName) {
    const scene = list.find((x) => x.categoryName === name)
    if (!scene) continue // 建场景失败的已记日志
    const branches = scene.customerBranchList ?? []
    const consumed = new Set<string>() // 本场景内已占用的平台分支 detailId

    // 本批会产生的分支名——同一场景内两条本地同适用方式时挂 -2/-3，避免平台按名互相覆盖
    const nameCount = new Map<string, number>()
    const locals = group.map((sc) => props.scenes.find((x) => x.id === sc.id))
    const branchNames = locals.map((local) => {
      let bn = branchNameOfLocal(local)
      const c = (nameCount.get(bn) ?? 0) + 1
      nameCount.set(bn, c)
      return c > 1 ? `${bn}-${c}` : bn
    })
    const targetNames = new Set(branchNames)

    for (let i = 0; i < group.length; i++) {
      const local = locals[i]
      const branchName = branchNames[i]
      const path = `${catName} / ${name} · ${branchName}`
      // 先认同名且未被本批占用的；再认之前导入留下、且不会被本批精确认领的分支
      // （本地适用方式变过时名字对不上，按 IMPORT_BRANCH_NAMES 找回原地更新）。手工建的其它名字分支不碰
      const exist =
        branches.find((b) => b.branchName === branchName && !consumed.has(b.detailId ?? '')) ??
        branches.find(
          (b) =>
            IMPORT_BRANCH_NAMES.includes(b.branchName.trim()) &&
            !targetNames.has(b.branchName.trim()) &&
            !consumed.has(b.detailId ?? ''),
        )
      if (exist?.detailId) consumed.add(exist.detailId)
      if (exist && !overwriteBranch.value) {
        log(path, 'skipped', `平台已有分支「${exist.branchName}」`)
        continue
      }
      items.push(toPlatformBranch({
        sceneId: scene.categoryId,
        branchName,
        local,
        dictCodes,
        detailId: exist?.detailId,
      }))
      labels.push(path)
      const renamed = exist && exist.branchName !== branchName
      log(path, exist ? 'updated' : 'created', renamed ? `客户分支（原「${exist!.branchName}」改名）` : '客户分支')
    }
  }
  if (!items.length) return
  try {
    await reportCfgApi.saveBranches(items)
  } catch (e) {
    // 整批失败时把刚才那几条改判为失败，别让日志显示成功
    const note = msgOf(e)
    labels.forEach((path) => {
      const row = rows.value.find((r) => r.path === path)
      if (row) {
        row.status = 'failed'
        row.note = note
      }
    })
  }
}

function msgOf(e: unknown): string {
  return e instanceof Error ? e.message : String(e)
}

function close(value: boolean) {
  emit('update:modelValue', value)
}
</script>

<style scoped>
.li-head { margin-bottom: 10px; }
.li-body { display: grid; grid-template-columns: 1fr 300px; gap: 16px; align-items: start; }
@media (max-width: 900px) { .li-body { grid-template-columns: 1fr; } }

.li-tree { border: 1px solid var(--rc-border); border-radius: var(--rc-radius-sm); padding: 8px 10px; max-height: 380px; overflow: auto; }
.li-tree-head { display: flex; align-items: center; justify-content: space-between; gap: 8px; margin-bottom: 6px; }
.li-node { display: inline-flex; align-items: center; gap: 6px; }
.li-node--l1 { font-weight: 700; }
.li-node--scene { color: var(--rc-text-2); }

.li-side { display: flex; flex-direction: column; gap: 10px; }
.li-tip { font-size: 12px; line-height: 1.7; color: var(--rc-text-3); }
.li-note { font-size: 12px; line-height: 1.7; background: var(--rc-surface-2); border-radius: var(--rc-radius-sm); padding: 10px 12px; }
.li-note-title { font-weight: 700; color: var(--rc-text); margin-bottom: 4px; }
.li-note-body { color: var(--rc-text-3); }
.li-warn {
  display: flex; gap: 8px; align-items: flex-start;
  font-size: 12px; line-height: 1.7; color: var(--rc-warning);
  background: var(--rc-warning-soft); border-radius: var(--rc-radius-sm); padding: 10px 12px;
}
.li-log { margin-top: 14px; }
.li-count { float: left; font-size: 12px; color: var(--rc-text-3); line-height: 32px; }
</style>
