<template>
  <div class="pc">
    <div class="pc-bar">
      <span class="rc-sub">
        直连平台 · 大类 → 二级分类 → 场景 → 客户分支，规则都挂在客户分支上；改动即时生效于平台
      </span>
      <div class="pc-bar-right">
        <el-button size="small" :loading="loadingTree" @click="reload">刷新</el-button>
        <el-button size="small" :loading="generating" @click="openGen">
          <el-icon class="mr-1"><MagicStick /></el-icon>一键生成
        </el-button>
        <el-button size="small" type="primary" plain :icon="Plus" @click="openAdd('l1')">新增大类</el-button>
      </div>
    </div>

    <div class="pc-body">
      <!-- 左：分类树 -->
      <div class="rc-card pc-tree-card" v-loading="loadingTree">
        <div class="pc-card-head">
          <div class="rc-panel-title">报备分类 <span class="rc-sub">点二级分类看场景</span></div>
        </div>
        <el-input v-model="keyword" size="small" clearable placeholder="按名称筛选" />
        <el-tree
          ref="treeRef"
          :data="treeData"
          node-key="categoryId"
          :props="{ label: 'categoryName' }"
          :filter-node-method="filterNode"
          :expand-on-click-node="false"
          default-expand-all
          highlight-current
        >
          <template #default="{ data }">
            <div class="pc-node" @click="onNodeClick(data)">
              <span class="pc-node-name" :class="{ 'pc-node-name--l1': data.categoryLevel === 0 }">
                {{ data.categoryName }}
              </span>
              <span class="pc-node-ops">
                <el-button v-if="data.categoryLevel === 0" link size="small" type="primary" @click.stop="openAdd('l2', data)">加二级</el-button>
                <el-button link size="small" @click.stop="openRename(data)">改名</el-button>
                <el-button link size="small" type="danger" @click.stop="removeCategory(data)">删除</el-button>
              </span>
            </div>
          </template>
        </el-tree>
        <el-empty v-if="!tree.length && !loadingTree" description="平台上还没有报备分类" :image-size="60" />
      </div>

      <!-- 右：场景 + 客户分支 -->
      <div class="rc-card pc-scene-card" v-loading="loadingScenes">
        <div class="pc-card-head">
          <div class="rc-panel-title">
            场景与客户分支
            <span class="rc-sub">{{ currentPath || '选择左侧的二级分类' }}</span>
          </div>
          <el-button
            size="small" type="primary" :icon="Plus"
            :disabled="!currentL2" @click="openAdd('scene')"
          >新增场景</el-button>
        </div>

        <el-empty v-if="!currentL2" description="先在左侧选一个二级分类（大类下面那层）" :image-size="60" />
        <el-empty v-else-if="!scenes.length && !loadingScenes" description="该二级分类下还没有场景" :image-size="60" />

        <div v-else class="pc-scenes">
          <div v-for="s in scenes" :key="s.categoryId" class="pc-scene">
            <div class="pc-scene-head">
              <div class="pc-scene-name">
                {{ s.categoryName }}
                <span class="rc-sub">{{ (s.customerBranchList ?? []).length }} 个客户分支</span>
                <el-tag v-if="s.recStatus === 0" size="small" type="info" effect="plain">已停用</el-tag>
              </div>
              <div class="pc-scene-ops">
                <el-button link size="small" type="primary" @click="openBranch(s)">新增客户分支</el-button>
                <el-button link size="small" @click="openRename(s)">改名</el-button>
                <el-button link size="small" type="danger" @click="removeCategory(s)">删除场景</el-button>
              </div>
            </div>

            <el-table :data="s.customerBranchList ?? []" border stripe size="small">
              <el-table-column label="客户分支" min-width="150" show-overflow-tooltip>
                <template #default="{ row }">
                  <div>{{ row.branchName }}</div>
                  <div v-if="row.branchRemark" class="pc-sub">{{ row.branchRemark }}</div>
                </template>
              </el-table-column>
              <el-table-column label="适用客户" min-width="150" show-overflow-tooltip>
                <template #default="{ row }">
                  <span v-if="!(row.applyCompanyIdList ?? []).length" class="pc-sub">全部客户</span>
                  <span v-else>{{ companyNames(row.applyCompanyIdList) }}</span>
                </template>
              </el-table-column>
              <el-table-column label="适用类型" width="90">
                <template #default="{ row }">{{ applyWayText(row.applyWayTypeList) }}</template>
              </el-table-column>
              <el-table-column label="录入类型" width="100">
                <template #default="{ row }">{{ inputTypeName(row.typeInCategory) }}</template>
              </el-table-column>
              <el-table-column label="系统回复" min-width="180" show-overflow-tooltip prop="systemReply" />
              <el-table-column label="报备客户" width="90" align="center">
                <template #default="{ row }">
                  <el-tooltip v-if="row.needReportCustomer === 1" :content="row.reportCustomerTemplate || '（模板为空）'" placement="top">
                    <el-tag size="small" type="success">是</el-tag>
                  </el-tooltip>
                  <span v-else class="pc-sub">否</span>
                </template>
              </el-table-column>
              <el-table-column label="客服介入" width="80" align="center">
                <template #default="{ row }">
                  <el-tag v-if="row.needCustomerServiceIntervene === 1" size="small" type="danger">介入</el-tag>
                  <span v-else class="pc-sub">无需</span>
                </template>
              </el-table-column>
              <el-table-column label="启用" width="70" align="center">
                <template #default="{ row }">
                  <el-switch
                    :model-value="row.recStatus !== 0" size="small"
                    @change="toggleBranch(row, $event as boolean)"
                  />
                </template>
              </el-table-column>
              <el-table-column label="操作" width="110" fixed="right">
                <template #default="{ row }">
                  <el-button link size="small" type="primary" @click="openBranch(s, row)">编辑</el-button>
                  <el-button link size="small" type="danger" @click="removeBranch(row)">删除</el-button>
                </template>
              </el-table-column>
              <template #empty>
                <span class="pc-sub">该场景下还没有客户分支，规则要挂在分支上才会生效</span>
              </template>
            </el-table>
          </div>
        </div>
      </div>
    </div>

    <!-- 分类 / 场景 名称弹窗 -->
    <el-dialog v-model="nameDialog.visible" :title="nameDialog.title" width="420px">
      <el-form label-width="90px">
        <el-form-item label="上级">
          <span>{{ nameDialog.parentLabel || '（大类，无上级）' }}</span>
        </el-form-item>
        <el-form-item label="名称" required>
          <el-input v-model="nameDialog.name" maxlength="50" show-word-limit @keyup.enter="submitName" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="nameDialog.visible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submitName">保存</el-button>
      </template>
    </el-dialog>

    <!-- 客户分支弹窗 -->
    <el-dialog v-model="branchDialog.visible" :title="branchForm.detailId ? '编辑客户分支' : '新增客户分支'" width="760px" top="4vh">
      <el-form :model="branchForm" label-width="120px">
        <el-form-item label="所属场景">
          <span>{{ currentPath }} / {{ branchForm.sceneName }}</span>
        </el-form-item>
        <el-form-item label="分支名称" required>
          <el-input v-model="branchForm.branchName" maxlength="30" show-word-limit placeholder="如：人保 / 非人保" />
        </el-form-item>
        <el-form-item label="分支说明">
          <el-input v-model="branchForm.branchRemark" maxlength="120" show-word-limit placeholder="机构控制说明等" />
        </el-form-item>
        <el-form-item label="适用客户">
          <el-select
            v-model="branchForm.companyIds"
            multiple filterable allow-create default-first-option
            :loading="customersLoading"
            placeholder="不选 = 全部客户；也可直接输入 companyId"
            class="w-full"
          >
            <el-option
              v-for="c in customers" :key="c.companyId" :value="c.companyId"
              :label="`${c.shortName || c.companyName} (${c.companyId})`"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="适用类型">
          <el-checkbox-group v-model="branchForm.wayTypes">
            <el-checkbox v-for="t in APPLY_WAY_TYPES" :key="t.value" :value="t.value">{{ t.label }}</el-checkbox>
          </el-checkbox-group>
          <span class="pc-hint">不勾 = 全部（提交 {{ APPLY_WAY_TYPES.map((t) => t.value).join('、') }}）</span>
        </el-form-item>
        <el-form-item label="录入类型">
          <el-select v-model="branchForm.typeInCategory" class="w-full" :loading="!inputTypes.length">
            <el-option v-for="t in inputTypes" :key="t.value" :value="t.value" :label="`${t.label} (${t.value})`" />
          </el-select>
          <span class="pc-hint">取平台字典 {{ INPUT_TYPE_DICT }}，供应商报备时按它决定要录入什么</span>
        </el-form-item>
        <el-form-item label="系统回复">
          <el-input v-model="branchForm.systemReply" type="textarea" :rows="2" maxlength="200" show-word-limit
                    placeholder="供应商提交报备后系统自动回复的内容" />
        </el-form-item>
        <el-form-item label="是否报备客户">
          <el-switch v-model="branchForm.needReportCustomer" />
        </el-form-item>
        <el-form-item v-if="branchForm.needReportCustomer" label="报备客户模板">
          <el-input v-model="branchForm.reportCustomerTemplate" type="textarea" :rows="4" maxlength="200" show-word-limit />
          <div class="pc-tokens">
            <el-button v-for="v in PLATFORM_TEMPLATE_VARS" :key="v.label" size="small" plain round @click="appendSnippet(v.snippet)">
              {{ v.label }}
            </el-button>
          </div>
          <span class="pc-hint">占位符由平台后台替换，与本系统模拟报备的模板不是同一套</span>
        </el-form-item>
        <el-form-item label="客服是否介入">
          <el-switch v-model="branchForm.needCustomerServiceIntervene" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="branchDialog.visible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submitBranch">保存</el-button>
      </template>
    </el-dialog>

    <ReportGenDialog
      v-model="genVisible"
      :l1-name="currentL1?.categoryName ?? ''"
      :l2-name="currentL2?.categoryName ?? ''"
      :scene-names="scenes.map((s) => s.categoryName)"
      :local-ready="localReady"
      :submitting="generating"
      @generate="onGenerate"
    />
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { MagicStick, Plus } from '@element-plus/icons-vue'
import {
  reportCfgApi, applyWayText, APPLY_WAY_TYPES, INPUT_TYPE_DICT, PLATFORM_TEMPLATE_VARS,
  type DictItem, type PlatformBranch, type PlatformCategoryNode, type PlatformScene,
} from '@/api/reportCfg'
import {
  reportApi, parseIntList,
  type ReportCustomer, type ReportCategory as LocalCategory, type ReportScene as LocalScene,
} from '@/api/report'
import ReportGenDialog, { type GenLevel, type ReportGenOptions } from '@/components/report/ReportGenDialog.vue'

const tree = ref<PlatformCategoryNode[]>([])
const scenes = ref<PlatformScene[]>([])
const inputTypes = ref<DictItem[]>([])
const customers = ref<ReportCustomer[]>([])
const customersLoading = ref(false)
const loadingTree = ref(false)
const loadingScenes = ref(false)
const saving = ref(false)
const keyword = ref('')
const treeRef = ref()

const currentL1 = ref<PlatformCategoryNode | null>(null)
const currentL2 = ref<PlatformCategoryNode | null>(null)

const treeData = computed(() => tree.value)
const currentPath = computed(() =>
  currentL2.value ? `${currentL1.value?.categoryName ?? ''} / ${currentL2.value.categoryName}` : '',
)

watch(keyword, (v) => treeRef.value?.filter(v))

function filterNode(value: string, data: PlatformCategoryNode) {
  return !value || data.categoryName.includes(value)
}

function inputTypeName(code?: number) {
  if (code == null) return ''
  return inputTypes.value.find((t) => t.value === code)?.label ?? String(code)
}

function companyNames(list?: Array<number | string>) {
  return (list ?? [])
    .map((id) => {
      const c = customers.value.find((x) => String(x.companyId) === String(id))
      return c ? (c.shortName || c.companyName) : String(id)
    })
    .join('、')
}

// ── 加载 ──────────────────────────────────────────────────────

async function loadTree() {
  loadingTree.value = true
  try {
    tree.value = await reportCfgApi.categoryTree()
    // 选中的节点可能已被别处删除 / 改名，按编号重新贴回去
    const l1 = tree.value.find((c) => c.categoryId === currentL1.value?.categoryId)
    const l2 = l1?.children?.find((c) => c.categoryId === currentL2.value?.categoryId)
    currentL1.value = l1 ?? null
    currentL2.value = l2 ?? null
    if (!currentL2.value) scenes.value = []
  } finally {
    loadingTree.value = false
  }
}

async function loadScenes() {
  if (!currentL2.value) {
    scenes.value = []
    return
  }
  const categoryId = currentL2.value.categoryId
  loadingScenes.value = true
  try {
    const list = await reportCfgApi.sceneTree(categoryId)
    // 请求在途时可能已经切走，丢弃过期响应
    if (currentL2.value?.categoryId === categoryId) scenes.value = list
  } finally {
    loadingScenes.value = false
  }
}

async function reload() {
  await loadTree()
  await loadScenes()
}

function onNodeClick(data: PlatformCategoryNode) {
  if (data.categoryLevel === 0) {
    currentL1.value = data
    return
  }
  currentL1.value = tree.value.find((c) => c.categoryId === data.parentCategoryId) ?? currentL1.value
  currentL2.value = data
  loadScenes()
}

// ── 分类 / 场景 ─────────────────────────────────────────────

const nameDialog = reactive({
  visible: false,
  title: '',
  mode: 'add' as 'add' | 'rename',
  parentId: '' as string,
  parentLabel: '',
  categoryId: '',
  name: '',
})

function openAdd(level: 'l1' | 'l2' | 'scene', node?: PlatformCategoryNode) {
  if (level === 'l2' && !node) return
  if (level === 'scene' && !currentL2.value) return
  nameDialog.mode = 'add'
  nameDialog.categoryId = ''
  nameDialog.name = ''
  if (level === 'l1') {
    nameDialog.title = '新增大类'
    nameDialog.parentId = ''
    nameDialog.parentLabel = ''
  } else if (level === 'l2') {
    nameDialog.title = '新增二级分类'
    nameDialog.parentId = node!.categoryId
    nameDialog.parentLabel = node!.categoryName
  } else {
    nameDialog.title = '新增场景'
    nameDialog.parentId = currentL2.value!.categoryId
    nameDialog.parentLabel = currentPath.value
  }
  nameDialog.visible = true
}

function openRename(node: PlatformCategoryNode | PlatformScene) {
  nameDialog.mode = 'rename'
  nameDialog.title = node.categoryLevel === 2 ? '场景改名' : node.categoryLevel === 1 ? '二级分类改名' : '大类改名'
  nameDialog.categoryId = node.categoryId
  nameDialog.parentId = node.parentCategoryId
  nameDialog.parentLabel = node.categoryLevel === 0 ? '' : nameOf(node.parentCategoryId)
  nameDialog.name = node.categoryName
  nameDialog.visible = true
}

function nameOf(categoryId: string): string {
  for (const l1 of tree.value) {
    if (l1.categoryId === categoryId) return l1.categoryName
    for (const l2 of l1.children ?? []) {
      if (l2.categoryId === categoryId) return `${l1.categoryName} / ${l2.categoryName}`
    }
  }
  return ''
}

async function submitName() {
  const name = nameDialog.name.trim()
  if (!name) {
    ElMessage.warning('请填写名称')
    return
  }
  saving.value = true
  try {
    if (nameDialog.mode === 'rename') {
      await reportCfgApi.renameCategory({ categoryId: nameDialog.categoryId, categoryName: name })
    } else {
      await reportCfgApi.addCategory(
        nameDialog.parentId ? { parentCategoryId: nameDialog.parentId, categoryName: name } : { categoryName: name },
      )
    }
    nameDialog.visible = false
    ElMessage.success('已保存到平台')
    // 平台新增不回传编号，只能重拉；场景改名也会改变右侧列表
    await reload()
  } finally {
    saving.value = false
  }
}

async function removeCategory(node: PlatformCategoryNode | PlatformScene) {
  const what = node.categoryLevel === 2 ? '场景' : node.categoryLevel === 1 ? '二级分类' : '大类'
  try {
    await ElMessageBox.confirm(
      `确定删除平台上的${what}「${node.categoryName}」？其下的子分类与客户分支会一并失效。`,
      `删除${what}`, { type: 'warning' },
    )
  } catch {
    return
  }
  await reportCfgApi.deleteCategory(node.categoryId)
  ElMessage.success('已删除')
  if (node.categoryId === currentL2.value?.categoryId) currentL2.value = null
  await reload()
}

// ── 客户分支 ────────────────────────────────────────────────

const branchDialog = reactive({ visible: false })
const branchForm = reactive({
  sceneId: '',
  sceneName: '',
  detailId: '',
  branchName: '',
  branchRemark: '',
  companyIds: [] as Array<number | string>,
  wayTypes: [] as number[],
  typeInCategory: -1,
  systemReply: '',
  needReportCustomer: false,
  reportCustomerTemplate: '',
  needCustomerServiceIntervene: false,
})

function openBranch(scene: PlatformScene, row?: PlatformBranch) {
  branchForm.sceneId = scene.categoryId
  branchForm.sceneName = scene.categoryName
  branchForm.detailId = row?.detailId ?? ''
  branchForm.branchName = row?.branchName ?? ''
  branchForm.branchRemark = row?.branchRemark ?? ''
  branchForm.companyIds = (row?.applyCompanyIdList ?? []).map((id) => Number(id))
  branchForm.wayTypes = [...(row?.applyWayTypeList ?? [])]
  branchForm.typeInCategory = row?.typeInCategory ?? (inputTypes.value[0]?.value ?? -1)
  branchForm.systemReply = row?.systemReply ?? ''
  branchForm.needReportCustomer = row?.needReportCustomer === 1
  branchForm.reportCustomerTemplate = row?.reportCustomerTemplate ?? ''
  branchForm.needCustomerServiceIntervene = row?.needCustomerServiceIntervene === 1
  branchDialog.visible = true
  loadCustomers()
}

function appendSnippet(snippet: string) {
  const cur = branchForm.reportCustomerTemplate
  branchForm.reportCustomerTemplate = cur ? `${cur}\n${snippet}` : snippet
}

async function submitBranch() {
  const name = branchForm.branchName.trim()
  if (!name) {
    ElMessage.warning('请填写分支名称')
    return
  }
  // 平台按「场景 + 分支名」建节点，同场景内重名会互相覆盖
  const siblings = scenes.value.find((s) => s.categoryId === branchForm.sceneId)?.customerBranchList ?? []
  if (siblings.some((b) => b.branchName.trim() === name && b.detailId !== branchForm.detailId)) {
    ElMessage.warning('该场景下已有同名客户分支')
    return
  }
  saving.value = true
  try {
    await reportCfgApi.saveBranches([{
      categoryId: branchForm.sceneId,
      ...(branchForm.detailId ? { detailId: branchForm.detailId } : {}),
      branchName: name,
      branchRemark: branchForm.branchRemark.trim(),
      applyCompanyIdList: branchForm.companyIds.map((id) => Number(id)).filter((id) => !Number.isNaN(id)),
      applyWayTypeList: branchForm.wayTypes.length ? [...branchForm.wayTypes] : APPLY_WAY_TYPES.map((t) => t.value),
      typeInCategory: branchForm.typeInCategory,
      systemReply: branchForm.systemReply,
      needReportCustomer: branchForm.needReportCustomer ? 1 : 0,
      reportCustomerTemplate: branchForm.needReportCustomer ? branchForm.reportCustomerTemplate : '',
      needCustomerServiceIntervene: branchForm.needCustomerServiceIntervene ? 1 : 0,
    }])
    branchDialog.visible = false
    ElMessage.success('已保存到平台')
    await loadScenes()
  } finally {
    saving.value = false
  }
}

async function toggleBranch(row: PlatformBranch, enabled: boolean) {
  if (!row.detailId) return
  if (enabled) await reportCfgApi.enableBranch(row.detailId)
  else await reportCfgApi.disableBranch(row.detailId)
  await loadScenes()
}

async function removeBranch(row: PlatformBranch) {
  if (!row.detailId) return
  try {
    await ElMessageBox.confirm(`确定删除客户分支「${row.branchName}」？`, '删除客户分支', { type: 'warning' })
  } catch {
    return
  }
  await reportCfgApi.deleteBranch(row.detailId)
  ElMessage.success('已删除')
  await loadScenes()
}

// ── 辅助数据 ────────────────────────────────────────────────

async function loadCustomers() {
  if (customers.value.length || customersLoading.value) return
  customersLoading.value = true
  try {
    customers.value = await reportApi.customers()
  } catch {
    // 拉不到名录也能手输 companyId
  } finally {
    customersLoading.value = false
  }
}

async function loadInputTypes() {
  try {
    inputTypes.value = await reportCfgApi.dict(INPUT_TYPE_DICT)
  } catch {
    // 字典拿不到时下拉为空，宁可填不了也不写死假编码
  }
}

// ── 一键生成 ────────────────────────────────────────────────

const genVisible = ref(false)
const generating = ref(false)
/** 本地《报备.xlsx》配置，按本地名称 / 规则生成时用 */
const localCfg = ref<{ categories: LocalCategory[]; scenes: LocalScene[] }>({ categories: [], scenes: [] })
const localReady = computed(() => localCfg.value.categories.length > 0)

const LEVEL_LABEL: Record<GenLevel, string> = { l1: '大类', l2: '二级分类', scene: '场景', branch: '客户分支' }

/** 本地录入类型 -> 平台 typeInCategory；平台字典里没有的码回落到 -1（文本说明） */
const LOCAL_INPUT_TO_PLATFORM: Record<string, number> = {
  none: -1, customer: -1, book_time: 0, subsidy: 1, crane_quote: 2, trap_bargain: 4,
}

async function loadLocalConfig() {
  try {
    localCfg.value = await reportApi.config()
  } catch {
    // 本地配置拉不到就只能按编号造名字
  }
}

function openGen() {
  genVisible.value = true
  loadLocalConfig()
}

/** 名字在同一层里不能重名（平台按名字建节点），重了就挂序号 */
function uniquify(name: string, taken: Set<string>): string {
  if (!taken.has(name)) {
    taken.add(name)
    return name
  }
  let i = 2
  while (taken.has(`${name}-${i}`)) i += 1
  const out = `${name}-${i}`
  taken.add(out)
  return out
}

/** 先从本地配置里挑还没推上平台的名字，不够再用「前缀+层级+序号」补 */
function pickNames(pool: string[], existing: string[], count: number, label: string,
                   opts: ReportGenOptions): string[] {
  const taken = new Set(existing)
  const out: string[] = []
  if (opts.source === 'local') {
    for (const n of pool) {
      if (out.length >= count) break
      if (!taken.has(n)) out.push(uniquify(n, taken))
    }
  }
  let i = 1
  while (out.length < count) {
    out.push(uniquify(`${opts.prefix || '造数'}${label}${String(i).padStart(2, '0')}`, taken))
    i += 1
  }
  return out
}

function localL1Names(): string[] {
  return localCfg.value.categories.filter((c) => !c.parentId).map((c) => c.name)
}

function localL2Names(l1Name: string): string[] {
  const l1 = localCfg.value.categories.find((c) => !c.parentId && c.name === l1Name)
  const pool = l1
    ? localCfg.value.categories.filter((c) => c.parentId === l1.id)
    : localCfg.value.categories.filter((c) => c.parentId)
  return pool.map((c) => c.name)
}

function localSceneNames(l2Name: string): string[] {
  const l2 = localCfg.value.categories.find((c) => c.parentId && c.name === l2Name)
  const pool = l2
    ? localCfg.value.scenes.filter((sc) => sc.categoryId === l2.id)
    : localCfg.value.scenes
  return pool.map((sc) => sc.name)
}

/**
 * 客户分支内容：本地来源时整条规则照搬本地场景
 * （本地的「排除客户」平台没有对应语义，按全部客户建，原样写进分支说明）
 */
function branchDraft(sceneId: string, sceneName: string, name: string, opts: ReportGenOptions): PlatformBranch {
  const local = opts.source === 'local'
    ? localCfg.value.scenes.find((sc) => sc.name === sceneName)
    : undefined
  const mapped = local ? (LOCAL_INPUT_TO_PLATFORM[local.inputType] ?? -1) : (inputTypes.value[0]?.value ?? -1)
  const ways = local
    ? parseIntList(local.serviceTypesJson).filter((v) => APPLY_WAY_TYPES.some((t) => t.value === v))
    : []
  const excluded = local?.sourceMode === 'exclude' ? parseIntList(local.sourceOrgIdsJson) : []
  const remark = [
    local?.note ?? '',
    excluded.length ? `本地为排除客户 ${excluded.join('、')}，平台无此语义，已按全部客户建` : '',
    local ? '' : '一键生成',
  ].filter(Boolean).join('；')
  return {
    categoryId: sceneId,
    branchName: name,
    branchRemark: remark.slice(0, 120),
    applyCompanyIdList: local?.sourceMode === 'include' ? parseIntList(local.sourceOrgIdsJson) : [],
    applyWayTypeList: ways.length ? ways : APPLY_WAY_TYPES.map((t) => t.value),
    typeInCategory: inputTypes.value.some((t) => t.value === mapped) ? mapped : -1,
    systemReply: local?.systemReply ?? '收到，已记录',
    needReportCustomer: local?.notifyCustomer ? 1 : 0,
    reportCustomerTemplate: local?.notifyCustomer ? (local.customerTemplate ?? '') : '',
    needCustomerServiceIntervene: local?.csIntervene ? 1 : 0,
  }
}

/** 分支名：本地来源按适用方式取名，否则「前缀+分支+序号」 */
function branchNamePool(sceneName: string, opts: ReportGenOptions): string[] {
  if (opts.source !== 'local') return []
  const local = localCfg.value.scenes.find((sc) => sc.name === sceneName)
  const byMode = { all: '全部客户', include: '适用客户', exclude: '排除客户' } as const
  return [local ? byMode[local.sourceMode] : '全部客户']
}

/** 新建分类后按名字把编号捞回来（平台新增不回传编号） */
async function addCategoryAndFind(parentId: string | null, name: string): Promise<PlatformCategoryNode | null> {
  await reportCfgApi.addCategory(parentId ? { parentCategoryId: parentId, categoryName: name } : { categoryName: name })
  tree.value = await reportCfgApi.categoryTree()
  if (!parentId) return tree.value.find((c) => c.categoryName === name) ?? null
  return tree.value.find((c) => c.categoryId === parentId)?.children?.find((c) => c.categoryName === name) ?? null
}

/**
 * 一键生成：选中哪一层就在哪一层下面生成，缺的上级**自动补建**——
 * 选中大类生成二级就直接建，没选中大类先建一个大类；生成场景同理（缺大类 / 二级都会补）。
 * 平台新增不回传编号，所以每建完一层都要重拉一次把编号捞回来。
 */
async function onGenerate(opts: ReportGenOptions) {
  generating.value = true
  const failed: string[] = []
  let created = 0
  try {
    // ① 大类：直接建 N 个，不需要上级
    if (opts.level === 'l1') {
      for (const n of pickNames(localL1Names(), tree.value.map((c) => c.categoryName), opts.count, '大类', opts)) {
        try {
          await reportCfgApi.addCategory({ categoryName: n })
          created += 1
        } catch {
          failed.push(n)
        }
      }
      await loadTree()
      return
    }

    // ② 其余层级都要有大类：选中的优先，没选中就补一个
    let l1 = currentL1.value
    if (!l1) {
      const name = pickNames(localL1Names(), tree.value.map((c) => c.categoryName), 1, '大类', opts)[0]
      l1 = await addCategoryAndFind(null, name)
      if (!l1) {
        ElMessage.error('自动新建大类失败')
        return
      }
      ElMessage.info(`已自动新建大类「${name}」`)
    }

    if (opts.level === 'l2') {
      const names = pickNames(localL2Names(l1.categoryName), (l1.children ?? []).map((c) => c.categoryName),
                              opts.count, '二级', opts)
      for (const n of names) {
        try {
          await reportCfgApi.addCategory({ parentCategoryId: l1.categoryId, categoryName: n })
          created += 1
        } catch {
          failed.push(n)
        }
      }
      currentL1.value = l1
      await loadTree()
      return
    }

    // ③ 场景 / 客户分支还要有二级分类
    let l2 = currentL2.value
    if (!l2 || l2.parentCategoryId !== l1.categoryId) {
      const name = pickNames(localL2Names(l1.categoryName), (l1.children ?? []).map((c) => c.categoryName), 1, '二级', opts)[0]
      l2 = await addCategoryAndFind(l1.categoryId, name)
      if (!l2) {
        ElMessage.error('自动新建二级分类失败')
        return
      }
      ElMessage.info(`已自动新建二级分类「${name}」`)
    }

    if (opts.level === 'scene') {
      const before = await reportCfgApi.sceneTree(l2.categoryId)
      const names = pickNames(localSceneNames(l2.categoryName), before.map((sc) => sc.categoryName),
                              opts.count, '场景', opts)
      for (const n of names) {
        try {
          await reportCfgApi.addCategory({ parentCategoryId: l2.categoryId, categoryName: n })
          created += 1
        } catch {
          failed.push(n)
        }
      }
      if (opts.withBranch) {
        // 建完一次性拉回拿场景编号，客户分支一把提交（保存接口本来就收数组）
        const after = await reportCfgApi.sceneTree(l2.categoryId)
        const items = names
          .map((n) => {
            const scene = after.find((sc) => sc.categoryName === n)
            if (!scene) return null
            const taken = new Set((scene.customerBranchList ?? []).map((b) => b.branchName))
            const name = pickNames(branchNamePool(n, opts), [...taken], 1, '分支', opts)[0]
            return branchDraft(scene.categoryId, n, name, opts)
          })
          .filter((b): b is PlatformBranch => b !== null)
        if (items.length) {
          try {
            await reportCfgApi.saveBranches(items)
          } catch {
            failed.push('客户分支')
          }
        }
      }
    }

    if (opts.level === 'branch') {
      let list = await reportCfgApi.sceneTree(l2.categoryId)
      if (!list.length) {
        const name = pickNames(localSceneNames(l2.categoryName), [], 1, '场景', opts)[0]
        await reportCfgApi.addCategory({ parentCategoryId: l2.categoryId, categoryName: name })
        list = await reportCfgApi.sceneTree(l2.categoryId)
        ElMessage.info(`已自动新建场景「${name}」`)
      }
      const scene = list[0]
      if (!scene) {
        ElMessage.error('自动新建场景失败')
        return
      }
      const taken = (scene.customerBranchList ?? []).map((b) => b.branchName)
      const names = pickNames(branchNamePool(scene.categoryName, opts), taken, opts.count, '分支', opts)
      const items = names.map((n) => branchDraft(scene.categoryId, scene.categoryName, n, opts))
      try {
        await reportCfgApi.saveBranches(items)
        created += items.length
      } catch {
        failed.push(...names)
      }
    }

    // 生成完把视图切到目标二级，直接能看到结果
    currentL1.value = l1
    currentL2.value = l2
    await loadTree()
    await loadScenes()
  } catch {
    // 单条失败已经记进 failed；走到这儿是补建上级 / 拉树这类整体失败，拦截器已经弹过错误
  } finally {
    generating.value = false
    genVisible.value = false
    if (failed.length) ElMessage.warning(`成功 ${created} 个，失败 ${failed.length} 个：${failed.join('、')}`)
    else if (created) ElMessage.success(`已在平台生成 ${created} 个${LEVEL_LABEL[opts.level]}`)
  }
}

onMounted(async () => {
  await Promise.all([loadTree(), loadInputTypes(), loadCustomers(), loadLocalConfig()])
  // 默认落到第一个二级分类，省得进来是空白
  const firstL1 = tree.value.find((c) => (c.children ?? []).length)
  const firstL2 = firstL1?.children?.[0]
  if (firstL2) {
    currentL1.value = firstL1!
    currentL2.value = firstL2
    await loadScenes()
  }
})
</script>

<style scoped>
.pc { display: flex; flex-direction: column; gap: 12px; }
.pc-bar { display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap; }
.pc-bar-right { display: flex; align-items: center; gap: 8px; }

.pc-body { display: grid; grid-template-columns: 320px 1fr; gap: 16px; align-items: start; }
@media (max-width: 1100px) { .pc-body { grid-template-columns: 1fr; } }

.pc-tree-card, .pc-scene-card { padding: 14px 16px; display: flex; flex-direction: column; gap: 12px; }
.pc-card-head { display: flex; align-items: center; justify-content: space-between; gap: 10px; flex-wrap: wrap; }

.pc-node { display: flex; align-items: center; gap: 6px; width: 100%; padding-right: 6px; }
.pc-node-name { flex: 1; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.pc-node-name--l1 { font-weight: 700; }
.pc-node-ops { display: none; }
.pc-node:hover .pc-node-ops { display: inline-flex; }

.pc-scenes { display: flex; flex-direction: column; gap: 14px; }
.pc-scene { border: 1px solid var(--rc-border); border-radius: var(--rc-radius-sm); overflow: hidden; }
.pc-scene-head {
  display: flex; align-items: center; justify-content: space-between; gap: 10px;
  padding: 8px 12px; background: var(--rc-surface-2); flex-wrap: wrap;
}
.pc-scene-name { display: flex; align-items: center; gap: 8px; font-weight: 600; color: var(--rc-text); }
.pc-scene-ops { display: flex; align-items: center; }

.pc-sub { font-size: 11px; color: var(--rc-text-3); }
.pc-hint { margin-left: 10px; font-size: 12px; color: var(--rc-text-3); }
.pc-tokens { display: flex; flex-wrap: wrap; gap: 6px; margin-top: 8px; }
</style>
