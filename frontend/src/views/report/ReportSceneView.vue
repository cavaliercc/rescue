<template>
  <div class="rs">
    <div class="rs-head">
      <div>
        <span class="rc-eyebrow">REPORT SCENE · 报备场景</span>
        <h2 class="rs-title">报备场景配置</h2>
      </div>
      <div class="rs-head-right">
        <span v-if="pendingCs" class="rc-badge rc-badge--danger"><span class="rc-dot"></span>待客服处理 {{ pendingCs }}</span>
        <el-button v-if="tab === 'config'" size="small" :loading="loading" @click="loadConfig">刷新</el-button>
        <el-button v-if="tab === 'config'" size="small" @click="openRandomize">
          <el-icon class="mr-1"><MagicStick /></el-icon>随机规则
        </el-button>
        <el-button v-if="tab === 'config'" size="small" type="success" plain @click="openAudit">
          <el-icon class="mr-1"><DataAnalysis /></el-icon>蒙特卡洛体检
        </el-button>
        <el-button v-if="tab === 'config'" size="small" type="primary" plain :icon="Upload" @click="importVisible = true">
          导入到平台
        </el-button>
        <el-button v-if="tab === 'config'" size="small" type="danger" plain @click="resetDefaults">恢复默认（报备.xlsx）</el-button>
      </div>
    </div>

    <el-tabs v-model="tab" class="rs-tabs">
      <!-- ── 平台配置（直连 sos.jsecode.com）── -->
      <el-tab-pane label="平台配置" name="platform">
        <PlatformCfgPanel />
      </el-tab-pane>

      <!-- ── 本地场景配置（模拟报备用）── -->
      <el-tab-pane label="本地场景（模拟用）" name="config">
        <div class="rs-config">
          <div class="rc-card rs-tree-card">
            <div class="rs-card-head">
              <div class="rc-panel-title">报备类型 <span class="rc-sub">两级，可增删改</span></div>
              <el-button size="small" type="primary" plain :icon="Plus" @click="openCategory(null)">一级类型</el-button>
            </div>
            <el-tree
              :data="tree"
              node-key="id"
              highlight-current
              default-expand-all
              :expand-on-click-node="false"
              :current-node-key="currentCategoryId ?? undefined"
              @node-click="onTreeClick"
            >
              <template #default="{ node, data }">
                <div class="rs-node">
                  <span class="rs-node-name" :class="{ 'rs-node-name--l1': !data.parentId }">{{ node.label }}</span>
                  <span class="rs-node-count">{{ sceneCountOf(data) }}</span>
                  <span class="rs-node-ops">
                    <el-button v-if="!data.parentId" link size="small" type="primary" @click.stop="openCategory(data.id)">加二级</el-button>
                    <el-button link size="small" @click.stop="openCategory(data.parentId ?? null, data)">改名</el-button>
                    <el-button link size="small" type="danger" @click.stop="removeCategory(data)">删除</el-button>
                  </span>
                </div>
              </template>
            </el-tree>
            <el-empty v-if="!tree.length && !loading" description="还没有报备类型，点「恢复默认」灌入 报备.xlsx 的配置" :image-size="60" />
          </div>

          <div class="rc-card rs-scene-card">
            <div class="rs-card-head">
              <div class="rc-panel-title">
                场景
                <span class="rc-sub">{{ currentCategory ? categoryPath(currentCategory.id) : '选择左侧类型查看其下场景' }}</span>
              </div>
              <div class="rs-card-actions">
                <el-input v-model="sceneKeyword" size="small" clearable placeholder="按场景名 / 回复筛选" style="width: 200px" />
                <el-button
                  size="small" type="primary" :icon="Plus"
                  :disabled="!currentCategory || !currentCategory.parentId"
                  @click="openScene()"
                >新增场景</el-button>
              </div>
            </div>
            <el-table :data="visibleScenes" border stripe size="small" max-height="640">
              <el-table-column label="场景" min-width="180" show-overflow-tooltip>
                <template #default="{ row }">
                  <div>{{ row.name }}</div>
                  <div v-if="!currentCategory?.parentId" class="rs-sub">{{ categoryName(row.categoryId) }}</div>
                </template>
              </el-table-column>
              <el-table-column label="救援来源" min-width="150" show-overflow-tooltip>
                <template #default="{ row }">
                  <el-tag size="small" :type="row.sourceMode === 'all' ? 'info' : row.sourceMode === 'include' ? 'success' : 'warning'" effect="plain">
                    {{ sourceModeLabel(row.sourceMode) }}
                  </el-tag>
                  <div v-if="row.sourceMode !== 'all'" class="rs-sub">{{ orgNames(row.sourceOrgIdsJson) }}</div>
                </template>
              </el-table-column>
              <el-table-column label="服务类型" width="120">
                <template #default="{ row }">{{ serviceTypeText(row.serviceTypesJson) }}</template>
              </el-table-column>
              <el-table-column label="录入类型" width="90">
                <template #default="{ row }">{{ inputTypeLabel(row.inputType) }}</template>
              </el-table-column>
              <el-table-column label="系统回复" min-width="200" show-overflow-tooltip prop="systemReply" />
              <el-table-column label="报备客户" width="80" align="center">
                <template #default="{ row }">
                  <el-tag v-if="row.notifyCustomer" size="small" type="success">是</el-tag>
                  <span v-else class="rs-sub">否</span>
                </template>
              </el-table-column>
              <el-table-column label="客服介入" width="80" align="center">
                <template #default="{ row }">
                  <el-tag v-if="row.csIntervene" size="small" type="danger">介入</el-tag>
                  <span v-else class="rs-sub">无需</span>
                </template>
              </el-table-column>
              <el-table-column label="启用" width="70" align="center">
                <template #default="{ row }">
                  <el-switch :model-value="row.enabled" size="small" @change="toggleScene(row, $event as boolean)" />
                </template>
              </el-table-column>
              <el-table-column label="操作" width="110" fixed="right">
                <template #default="{ row }">
                  <el-button link size="small" type="primary" @click="openScene(row)">编辑</el-button>
                  <el-button link size="small" type="danger" @click="removeScene(row)">删除</el-button>
                </template>
              </el-table-column>
              <template #empty>
                <el-empty :description="currentCategory ? '该类型下还没有场景' : '先在左侧选一个类型'" :image-size="60" />
              </template>
            </el-table>
          </div>
        </div>
      </el-tab-pane>

      <!-- ── 模拟记录 ── -->
      <el-tab-pane label="模拟记录" name="records">
        <div class="rc-card rs-records-card">
          <div class="rs-card-head">
            <div class="rc-panel-title">模拟报备记录 <span class="rc-sub">供应商提交 → 系统回复 → 报备客户 / 客服介入</span></div>
            <div class="rs-card-actions">
              <el-input v-model="recordQuery.caseId" size="small" clearable placeholder="订单号" style="width: 180px" @keyup.enter="loadRecords(1)" />
              <el-select v-model="recordQuery.status" size="small" clearable placeholder="状态" style="width: 130px" @change="loadRecords(1)">
                <el-option label="已记录" value="recorded" />
                <el-option label="待客服处理" value="cs_pending" />
                <el-option label="客服已处理" value="cs_handled" />
              </el-select>
              <el-select v-model="recordQuery.customer" size="small" clearable placeholder="报备客户" style="width: 130px" @change="loadRecords(1)">
                <el-option label="触发报备客户" value="yes" />
                <el-option label="未触发" value="no" />
              </el-select>
              <el-button size="small" :loading="recordsLoading" @click="loadRecords(1)">查询</el-button>
              <el-button size="small" type="primary" @click="openManual">手动模拟报备</el-button>
            </div>
          </div>
          <el-table :data="records" border stripe size="small" max-height="640" row-key="id">
            <el-table-column type="expand">
              <template #default="{ row }">
                <div class="rs-expand">
                  <div><b>供应商提交：</b>{{ row.remark }}</div>
                  <div><b>系统回复：</b>{{ row.systemReply }}</div>
                  <div v-if="row.customerMessage"><b>本地报备客户信息：</b><pre class="rs-pre">{{ row.customerMessage }}</pre></div>
                  <div v-if="row.csAbnormal"><b>客服沟通异常：</b>{{ row.csAbnormal }}</div>
                  <div v-if="row.platformSync"><b>同步平台：</b>{{ row.platformResult }}</div>
                  <div v-if="row.customerRecordId">
                    <b>平台反馈客户记录：</b>{{ row.customerRecordId }} · {{ row.customerSendStatus || '—' }}
                    <pre v-if="row.customerSendMsg" class="rs-pre">{{ row.customerSendMsg }}</pre>
                  </div>
                  <div class="rs-sub">
                    任务 {{ row.taskId || '—' }} · 工单 {{ row.workId || '—' }} · 技师 {{ row.jisName || '—' }}
                    · 来源机构 {{ row.caseFromOrgId ?? '—' }} · 服务类型 {{ serviceTypeName(row.rescueType) }}
                  </div>
                </div>
              </template>
            </el-table-column>
            <el-table-column label="时间" width="150">
              <template #default="{ row }"><span class="rc-mono">{{ fmtTime(row.createdAt) }}</span></template>
            </el-table-column>
            <el-table-column label="订单" width="150">
              <template #default="{ row }">
                <div class="rc-mono">{{ row.caseId }}</div>
                <div class="rs-sub">{{ row.vehNo }} {{ row.rescueCategoryName }}</div>
              </template>
            </el-table-column>
            <el-table-column label="场景" min-width="220" show-overflow-tooltip>
              <template #default="{ row }">
                <div class="rs-ellipsis">{{ row.scenePath }}</div>
                <el-tag v-if="row.branchName" size="small" :type="row.branchName === '本地无适用分支' ? 'danger' : 'info'" effect="plain">{{ row.branchName }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="触发" width="100">
              <template #default="{ row }">{{ triggerLabel(row.triggerStage) }}</template>
            </el-table-column>
            <el-table-column label="录入" width="150" show-overflow-tooltip>
              <template #default="{ row }">
                <span v-if="row.inputType && row.inputType !== 'none' && row.inputType !== 'customer'">
                  {{ inputTypeLabel(row.inputType) }}：{{ row.inputValue }}
                </span>
                <span v-else class="rs-sub">{{ inputTypeLabel(row.inputType) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="系统回复" min-width="180" show-overflow-tooltip prop="systemReply" />
            <el-table-column label="报备客户" min-width="230">
              <template #default="{ row }">
                <div class="rs-cust">
                  <el-tag size="small" :type="row.notifyCustomer ? 'success' : 'info'" effect="plain">本地：{{ row.notifyCustomer ? '触发' : '不触发' }}</el-tag>
                  <el-tag v-if="!row.platformSync" size="small" type="info" effect="plain">平台：未同步</el-tag>
                  <el-tag v-else-if="!row.platformResult?.startsWith('已')" size="small" type="warning" effect="plain">平台：提交失败</el-tag>
                  <el-tag v-else size="small" :type="row.customerRecordId ? 'success' : 'info'" effect="plain">
                    平台：{{ row.customerRecordId ? `触发（${row.customerSendStatus || '已生成'}）` : '不触发' }}
                  </el-tag>
                  <el-tag v-if="customerMismatch(row)" size="small" type="danger">不一致</el-tag>
                </div>
                <el-tooltip v-if="row.customerSendMsg || row.customerMessage" placement="top" :content="row.customerSendMsg || row.customerMessage" popper-class="rs-pre-tip">
                  <div class="rs-sub rs-ellipsis">{{ (row.customerSendMsg || row.customerMessage).replace(/\n/g, ' ') }}</div>
                </el-tooltip>
              </template>
            </el-table-column>
            <el-table-column label="处理" width="190">
              <template #default="{ row }">
                <el-tag v-if="row.status === 'cs_pending'" size="small" type="danger">客服待处理</el-tag>
                <el-tag v-else-if="row.status === 'cs_handled'" size="small" type="info">客服已处理</el-tag>
                <el-tag v-else size="small" type="info" effect="plain">已记录</el-tag>
                <el-tag v-if="row.platformSync" size="small" :type="row.platformResult?.startsWith('已') ? 'success' : 'warning'" effect="plain" class="ml-1">平台</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="130" fixed="right">
              <template #default="{ row }">
                <el-button v-if="row.status === 'cs_pending'" link size="small" type="primary" @click="handleRecord(row)">客服处理</el-button>
                <el-button link size="small" type="danger" @click="removeRecord(row)">删除</el-button>
              </template>
            </el-table-column>
            <template #empty><el-empty description="还没有模拟报备记录" :image-size="60" /></template>
          </el-table>
          <div class="rs-pager">
            <el-pagination
              v-model:current-page="recordQuery.page"
              :page-size="recordQuery.limit"
              :total="recordTotal"
              layout="total, prev, pager, next"
              size="small"
              @current-change="loadRecords"
            />
          </div>
        </div>
      </el-tab-pane>
    </el-tabs>

    <!-- 类型弹窗 -->
    <el-dialog v-model="categoryDialog.visible" :title="categoryDialog.title" width="420px" append-to-body>
      <el-form label-width="90px">
        <el-form-item label="上级类型">
          <span>{{ categoryDialog.parentId ? categoryName(categoryDialog.parentId) : '（一级）' }}</span>
        </el-form-item>
        <el-form-item label="名称" required>
          <el-input v-model="categoryDialog.name" placeholder="如：派单类 / 取消订单" @keyup.enter="saveCategory" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="categoryDialog.visible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="saveCategory">保存</el-button>
      </template>
    </el-dialog>

    <!-- 场景弹窗 -->
    <el-dialog v-model="sceneDialog.visible" :title="sceneDialog.form.id ? '编辑场景' : '新增场景'" width="760px" top="4vh" append-to-body>
      <el-form :model="sceneDialog.form" label-width="120px">
        <el-form-item label="所属类型">
          <el-cascader
            v-model="sceneDialog.categoryPath"
            :options="categoryCascader"
            :props="{ expandTrigger: 'hover' }"
            class="w-full"
            placeholder="一级 / 二级"
          />
        </el-form-item>
        <el-form-item label="场景名称" required>
          <el-input v-model="sceneDialog.form.name" placeholder="如：车主等不及同意取消" />
        </el-form-item>
        <el-form-item label="适用方式">
          <el-radio-group v-model="sceneDialog.form.sourceMode">
            <el-radio v-for="m in SOURCE_MODES" :key="m.value" :value="m.value">{{ m.label }}</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item v-if="sceneDialog.form.sourceMode !== 'all'" :label="sceneDialog.form.sourceMode === 'include' ? '适用客户' : '排除客户'">
          <el-select
            v-model="sceneDialog.orgIds"
            multiple filterable allow-create default-first-option
            :loading="customersLoading"
            placeholder="从平台客户名录中选，也可直接输入机构ID"
            class="w-full"
          >
            <el-option v-for="c in customers" :key="c.companyId" :value="c.companyId" :label="`${c.shortName || c.companyName} (${c.companyId})`" />
          </el-select>
          <span class="rs-hint">匹配订单的来源机构 caseFromOrgId</span>
        </el-form-item>
        <el-form-item label="适用类型">
          <el-checkbox-group v-model="sceneDialog.serviceTypes">
            <el-checkbox v-for="t in SERVICE_TYPES" :key="t.value" :value="t.value">{{ t.label }}</el-checkbox>
          </el-checkbox-group>
          <span class="rs-hint">不勾 = 全部服务类型</span>
        </el-form-item>
        <el-form-item label="录入类型">
          <el-select v-model="sceneDialog.form.inputType" class="w-full">
            <el-option v-for="t in INPUT_TYPES" :key="t.value" :value="t.value" :label="t.label" />
          </el-select>
          <span class="rs-hint">{{ INPUT_TYPES.find((t) => t.value === sceneDialog.form.inputType)?.hint }}</span>
        </el-form-item>
        <el-form-item label="系统回复">
          <el-input v-model="sceneDialog.form.systemReply" type="textarea" :rows="2" placeholder="供应商提交报备后系统自动回复的沟通内容，如：收到，请调度退回订单" />
        </el-form-item>
        <el-form-item label="是否报备客户">
          <el-switch v-model="sceneDialog.form.notifyCustomer" />
          <span class="rs-hint">是：该场景按下面的模板自动生成报备客户信息</span>
        </el-form-item>
        <el-form-item v-if="sceneDialog.form.notifyCustomer" label="报备客户模板">
          <el-input v-model="sceneDialog.form.customerTemplate" type="textarea" :rows="4" />
          <div class="rs-tokens">
            <el-button v-for="t in TEMPLATE_TOKENS" :key="t.token" size="small" plain round @click="appendToken(t.token)">{{ t.label }}</el-button>
          </div>
        </el-form-item>
        <el-form-item label="客服是否介入">
          <el-switch v-model="sceneDialog.form.csIntervene" />
          <span class="rs-hint">介入：提交后生成客服沟通异常，记录里标为「客服待处理」</span>
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="sceneDialog.form.note" type="textarea" :rows="2" placeholder="机构控制说明、客服相关操作等" />
        </el-form-item>
        <el-form-item label="启用">
          <el-switch v-model="sceneDialog.form.enabled" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="sceneDialog.visible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="saveScene">保存</el-button>
      </template>
    </el-dialog>

    <!-- 导入到平台 -->
    <LocalImportDialog v-model="importVisible" :categories="categories" :scenes="scenes" />

    <!-- 随机规则 -->
    <LocalRandomizeDialog
      v-model="randomizeVisible"
      :scenes="scenes"
      :categories="categories"
      :customers="customers"
      :current-category-id="currentCategoryId"
      @done="loadConfig"
    />

    <!-- 手动模拟 -->
    <el-dialog v-model="manual.visible" title="手动模拟报备" width="560px" append-to-body>
      <el-form label-width="110px">
        <el-form-item label="订单号" required>
          <el-input v-model="manual.caseId" placeholder="caseId" />
        </el-form-item>
        <el-form-item label="报备场景" required>
          <el-cascader v-model="manual.scenePath" :options="sceneCascader" class="w-full" filterable placeholder="一级 / 二级 / 场景" />
        </el-form-item>
        <el-form-item v-if="manualInputType && manualInputType !== 'none' && manualInputType !== 'customer'" :label="inputTypeLabel(manualInputType)">
          <el-input v-model="manual.inputValue" :placeholder="manualInputType === 'book_time' ? '2026-09-15 10:00（空则随机）' : '金额（空则随机）'" />
        </el-form-item>
        <el-form-item label="说明文字">
          <el-input v-model="manual.remark" type="textarea" :rows="2" placeholder="供应商录入的说明（空则自动生成）" />
        </el-form-item>
        <el-form-item label="同步到平台">
          <el-switch v-model="manual.syncPlatform" />
          <span class="rs-hint">
            真的往平台提交一条问题报备记录（problemReport/record/add，用坐席 token）；
            该场景要先「导入到平台」才匹配得上
          </span>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="manual.visible = false">取消</el-button>
        <el-button type="primary" :loading="manual.running" @click="runManual">提交报备</el-button>
      </template>
    </el-dialog>

    <!-- 蒙特卡洛规则体检弹窗（1000 轮随机抽样覆盖率与冲突检测） -->
    <el-dialog v-model="auditVisible" title="报备规则蒙特卡洛体检" width="700px" append-to-body>
      <template v-if="auditResult">
        <div class="rs-audit-top">
          <div class="rs-audit-kpi">
            <span class="rs-audit-lbl">随机抽样命中率</span>
            <span class="rs-audit-val rc-mono" :class="{ 'is-warn': auditResult.hitRatePct < 60 }">{{ auditResult.hitRatePct }}%</span>
            <span class="rs-sub">{{ auditResult.trials }} 轮（{{ auditResult.customerPoolSize }} 客户 × {{ auditResult.uniqueGroups }} 场景组）</span>
          </div>
          <div class="rs-audit-kpi">
            <span class="rs-audit-lbl">客户覆盖率</span>
            <span class="rs-audit-val rc-mono">{{ auditResult.coveredCustomerPct }}%</span>
            <span class="rs-sub">至少命中 1 个场景的客户</span>
          </div>
          <div class="rs-audit-kpi">
            <span class="rs-audit-lbl">触发报备客户</span>
            <span class="rs-audit-val rc-mono">{{ auditResult.notifyCustomerPct }}%</span>
            <span class="rs-sub">客服介入 {{ auditResult.csIntervenePct }}%</span>
          </div>
          <div class="rs-audit-kpi">
            <span class="rs-audit-lbl">疑似被遮蔽分支</span>
            <span class="rs-audit-val rc-mono" :class="{ 'is-danger': auditResult.shadowedRules.length > 0 }">
              {{ auditResult.shadowedRules.length }}
            </span>
            <span class="rs-sub">同组低优先级死规则</span>
          </div>
        </div>

        <div class="rs-audit-sec">
          <div class="rs-audit-sec-title">录入类型命中分布</div>
          <div class="rs-audit-tags">
            <el-tag v-for="d in auditResult.inputTypeDist" :key="d.inputType" size="small" effect="plain">
              {{ inputTypeLabel(d.inputType) }}：{{ d.count }} 次 ({{ d.pct }}%)
            </el-tag>
          </div>
        </div>

        <div v-if="auditResult.shadowedRules.length" class="rs-audit-sec">
          <div class="rs-audit-sec-title">被遮蔽的客户分支（高优先级已吞没）</div>
          <el-table :data="auditResult.shadowedRules" size="small" border max-height="180">
            <el-table-column prop="scenePath" label="场景路径" min-width="240" show-overflow-tooltip />
            <el-table-column prop="branchSummary" label="被遮蔽分支" width="150" />
            <el-table-column prop="shadowedBy" label="遮蔽源" width="150" />
          </el-table>
        </div>

        <div v-if="auditResult.coldOrgs.length" class="rs-audit-sec">
          <div class="rs-audit-sec-title">命中率最低的客户（盲区提示）</div>
          <div class="rs-audit-tags">
            <el-tag v-for="o in auditResult.coldOrgs" :key="o.orgId" size="small" :type="o.hitRatePct === 0 ? 'danger' : 'warning'" effect="plain">
              {{ orgNameById(o.orgId) }} ({{ o.orgId }})：{{ o.hitRatePct }}%
            </el-tag>
          </div>
        </div>
      </template>
      <template #footer>
        <el-button @click="runAudit">重跑 1000 轮</el-button>
        <el-button type="primary" @click="auditVisible = false">关闭</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { DataAnalysis, MagicStick, Plus, Upload } from '@element-plus/icons-vue'
import PlatformCfgPanel from '@/components/report/PlatformCfgPanel.vue'
import LocalImportDialog from '@/components/report/LocalImportDialog.vue'
import LocalRandomizeDialog from '@/components/report/LocalRandomizeDialog.vue'
import { auditReportRulesMonteCarlo, type ReportRuleAuditResult } from '@/utils/monteCarlo'
import { taskApi } from '@/api/task'
import {
  reportApi, SERVICE_TYPES, INPUT_TYPES, SOURCE_MODES,
  inputTypeLabel, triggerLabel, parseIntList,
  type ReportCategory, type ReportScene, type ReportRecord, type ReportCustomer, type InputType,
} from '@/api/report'

const TEMPLATE_TOKENS = [
  { label: '工单号', token: '{workId}' },
  { label: '订单号', token: '{caseId}' },
  { label: '车牌', token: '{vehNo}' },
  { label: '服务项目', token: '{category}' },
  { label: '报备内容', token: '{remark}' },
  { label: '场景', token: '{scene}' },
  { label: '预约时间', token: '{bookTime}' },
  { label: '金额', token: '{amount}' },
  { label: '技师', token: '{jisName}' },
]

const tab = ref<'platform' | 'config' | 'records'>('platform')
const importVisible = ref(false)
const randomizeVisible = ref(false)
const auditVisible = ref(false)
const auditResult = ref<ReportRuleAuditResult | null>(null)

function openRandomize() {
  randomizeVisible.value = true
  loadCustomers() // 适用客户要从系统客户名录里抽
}

async function openAudit() {
  if (!customers.value.length) await loadCustomers()
  runAudit()
  auditVisible.value = true
}

function runAudit() {
  auditResult.value = auditReportRulesMonteCarlo(
    scenes.value,
    categories.value,
    customers.value.map((c) => c.companyId),
    1000,
  )
}

function orgNameById(id: number) {
  const c = customers.value.find((x) => x.companyId === id)
  return c?.shortName || c?.companyName || `#${id}`
}
const loading = ref(false)
const saving = ref(false)
const categories = ref<ReportCategory[]>([])
const scenes = ref<ReportScene[]>([])
const customers = ref<ReportCustomer[]>([])
const customersLoading = ref(false)
const currentCategoryId = ref<number | null>(null)
const sceneKeyword = ref('')

interface TreeNode { id: number; label: string; parentId: number | null; children?: TreeNode[] }

const tree = computed<TreeNode[]>(() =>
  categories.value
    .filter((c) => !c.parentId)
    .map((c) => ({
      id: c.id, label: c.name, parentId: null,
      children: categories.value.filter((x) => x.parentId === c.id).map((x) => ({ id: x.id, label: x.name, parentId: c.id })),
    })),
)

const categoryCascader = computed(() =>
  tree.value.map((l1) => ({
    value: l1.id, label: l1.label,
    children: (l1.children ?? []).map((l2) => ({ value: l2.id, label: l2.label })),
  })),
)

const sceneCascader = computed(() =>
  tree.value.map((l1) => ({
    value: l1.id, label: l1.label,
    children: (l1.children ?? []).map((l2) => ({
      value: l2.id, label: l2.label,
      children: scenes.value.filter((s) => s.categoryId === l2.id && s.enabled).map((s) => ({ value: s.id!, label: s.name })),
    })),
  })),
)

const currentCategory = computed(() => categories.value.find((c) => c.id === currentCategoryId.value) ?? null)

const visibleScenes = computed(() => {
  const cat = currentCategory.value
  if (!cat) return []
  const ids = cat.parentId ? [cat.id] : categories.value.filter((c) => c.parentId === cat.id).map((c) => c.id)
  const kw = sceneKeyword.value.trim()
  return scenes.value.filter(
    (s) => ids.includes(s.categoryId) && (!kw || s.name.includes(kw) || (s.systemReply ?? '').includes(kw)),
  )
})

function categoryName(id?: number | null) {
  return categories.value.find((c) => c.id === id)?.name ?? ''
}
function categoryPath(id: number) {
  const c = categories.value.find((x) => x.id === id)
  if (!c) return ''
  return c.parentId ? `${categoryName(c.parentId)} / ${c.name}` : c.name
}
function sceneCountOf(node: TreeNode) {
  if (node.parentId) return scenes.value.filter((s) => s.categoryId === node.id).length
  const ids = (node.children ?? []).map((c) => c.id)
  return scenes.value.filter((s) => ids.includes(s.categoryId)).length
}
function sourceModeLabel(m: string) {
  return SOURCE_MODES.find((x) => x.value === m)?.label ?? m
}
function orgNames(json?: string) {
  return parseIntList(json)
    .map((id) => { const c = customers.value.find((x) => x.companyId === id); return c ? (c.shortName || c.companyName) : String(id) })
    .join('、')
}
function serviceTypeText(json?: string) {
  const list = parseIntList(json)
  if (!list.length) return '全部'
  return list.map((v) => SERVICE_TYPES.find((t) => t.value === v)?.label ?? v).join('/')
}
function serviceTypeName(v?: number) {
  return v == null ? '—' : (SERVICE_TYPES.find((t) => t.value === v)?.label ?? String(v))
}
function fmtTime(s?: string) {
  return s ? s.replace('T', ' ').slice(0, 19) : ''
}

function onTreeClick(data: TreeNode) {
  currentCategoryId.value = data.id
}

// ── 加载 ──────────────────────────────────────────────────────

async function loadConfig() {
  loading.value = true
  try {
    const cfg = await reportApi.config()
    categories.value = cfg.categories
    scenes.value = cfg.scenes
    if (currentCategoryId.value && !categories.value.some((c) => c.id === currentCategoryId.value)) {
      currentCategoryId.value = null
    }
    if (!currentCategoryId.value) {
      const firstL2 = categories.value.find((c) => c.parentId)
      currentCategoryId.value = firstL2?.id ?? categories.value[0]?.id ?? null
    }
  } finally {
    loading.value = false
  }
}

async function loadCustomers() {
  if (customers.value.length) return
  customersLoading.value = true
  try {
    customers.value = await reportApi.customers()
  } catch {
    // 拉不到名录也能手输机构ID
  } finally {
    customersLoading.value = false
  }
}

async function resetDefaults() {
  try {
    await ElMessageBox.confirm('会清空现有的类型和场景配置，重新灌入《报备.xlsx》的默认数据。模拟记录不受影响。', '恢复默认', { type: 'warning' })
  } catch {
    return
  }
  await reportApi.reset()
  currentCategoryId.value = null
  await loadConfig()
  ElMessage.success('已恢复默认配置')
}

// ── 类型增删改 ────────────────────────────────────────────────

const categoryDialog = reactive({ visible: false, title: '', id: null as number | null, parentId: null as number | null, name: '' })

function openCategory(parentId: number | null, existing?: TreeNode) {
  categoryDialog.id = existing?.id ?? null
  categoryDialog.parentId = existing ? existing.parentId : parentId
  categoryDialog.name = existing?.label ?? ''
  categoryDialog.title = existing ? '重命名类型' : parentId ? `新增二级类型（${categoryName(parentId)}）` : '新增一级类型'
  categoryDialog.visible = true
}

async function saveCategory() {
  if (!categoryDialog.name.trim()) {
    ElMessage.warning('请输入名称')
    return
  }
  saving.value = true
  try {
    const saved = await reportApi.saveCategory({
      id: categoryDialog.id ?? undefined,
      parentId: categoryDialog.parentId,
      name: categoryDialog.name.trim(),
    })
    categoryDialog.visible = false
    await loadConfig()
    currentCategoryId.value = saved.id
  } finally {
    saving.value = false
  }
}

async function removeCategory(node: TreeNode) {
  const n = sceneCountOf(node)
  const extra = node.parentId ? '' : '及其下所有二级类型'
  try {
    await ElMessageBox.confirm(`删除「${node.label}」${extra}，连带 ${n} 个场景？`, '删除类型', { type: 'warning' })
  } catch {
    return
  }
  await reportApi.deleteCategory(node.id)
  if (currentCategoryId.value === node.id) currentCategoryId.value = null
  await loadConfig()
}

// ── 场景增删改 ────────────────────────────────────────────────

function emptyScene(categoryId: number): ReportScene {
  return {
    categoryId,
    name: '',
    sourceMode: 'all',
    inputType: 'none',
    systemReply: '已记录',
    notifyCustomer: false,
    customerTemplate: '工单号：{workId}\n车牌号：{vehNo}\n服务项目：{category}\n报备内容：{remark}',
    csIntervene: false,
    platformRemarkType: null,
    note: '',
    enabled: true,
  }
}

const sceneDialog = reactive({
  visible: false,
  form: emptyScene(0),
  categoryPath: [] as number[],
  orgIds: [] as Array<number | string>,
  serviceTypes: [] as number[],
})

function openScene(existing?: ReportScene) {
  const cat = currentCategory.value
  const form = existing ? { ...existing } : emptyScene(cat?.parentId ? cat.id : 0)
  if (!form.customerTemplate) form.customerTemplate = emptyScene(0).customerTemplate
  sceneDialog.form = form
  const c = categories.value.find((x) => x.id === form.categoryId)
  sceneDialog.categoryPath = c?.parentId ? [c.parentId, c.id] : []
  sceneDialog.orgIds = parseIntList(form.sourceOrgIdsJson)
  sceneDialog.serviceTypes = parseIntList(form.serviceTypesJson)
  sceneDialog.visible = true
  loadCustomers()
}

function appendToken(token: string) {
  const cur = sceneDialog.form.customerTemplate ?? ''
  sceneDialog.form.customerTemplate = cur ? `${cur}\n${token}` : token
}

async function saveScene() {
  const f = sceneDialog.form
  if (sceneDialog.categoryPath.length !== 2) {
    ElMessage.warning('请选择所属的二级类型')
    return
  }
  if (!f.name.trim()) {
    ElMessage.warning('请输入场景名称')
    return
  }
  f.categoryId = sceneDialog.categoryPath[1]
  f.sourceOrgIdsJson = JSON.stringify(
    sceneDialog.orgIds.map((v) => Number(v)).filter((n) => !Number.isNaN(n)),
  )
  f.serviceTypesJson = JSON.stringify(sceneDialog.serviceTypes)
  saving.value = true
  try {
    await reportApi.saveScene(f)
    sceneDialog.visible = false
    await loadConfig()
    currentCategoryId.value = f.categoryId
    ElMessage.success('场景已保存')
  } finally {
    saving.value = false
  }
}

async function toggleScene(row: ReportScene, enabled: boolean) {
  await reportApi.saveScene({ ...row, enabled })
  row.enabled = enabled
}

async function removeScene(row: ReportScene) {
  try {
    await ElMessageBox.confirm(`删除场景「${row.name}」？`, '删除场景', { type: 'warning' })
  } catch {
    return
  }
  await reportApi.deleteScene(row.id!)
  await loadConfig()
}

// ── 记录 ──────────────────────────────────────────────────────

const records = ref<ReportRecord[]>([])
const recordTotal = ref(0)
const recordsLoading = ref(false)
const pendingCs = ref(0)
const recordQuery = reactive({ caseId: '', status: '', customer: '' as '' | 'yes' | 'no', page: 1, limit: 20 })

/** 本地规则和平台实际结果对不上：平台提交成功了才比较 */
function customerMismatch(row: ReportRecord) {
  if (!row.platformSync || !row.platformResult?.startsWith('已')) return false
  return !!row.notifyCustomer !== !!row.customerRecordId
}

/** 翻页传页码；改了条件从第一页开始 */
async function loadRecords(page = recordQuery.page) {
  recordQuery.page = page
  recordsLoading.value = true
  try {
    const res = await reportApi.records({
      caseId: recordQuery.caseId || undefined,
      status: recordQuery.status || undefined,
      customer: recordQuery.customer || undefined,
      page: recordQuery.page,
      limit: recordQuery.limit,
    })
    records.value = res.list
    recordTotal.value = res.total
    const pending = await reportApi.records({ status: 'cs_pending', page: 1, limit: 1 })
    pendingCs.value = pending.total
  } finally {
    recordsLoading.value = false
  }
}

async function handleRecord(row: ReportRecord) {
  await reportApi.handle(row.id)
  ElMessage.success('已标记客服处理完成')
  await loadRecords()
}

async function removeRecord(row: ReportRecord) {
  await reportApi.deleteRecord(row.id)
  await loadRecords()
}

const manual = reactive({
  visible: false, running: false,
  caseId: '', scenePath: [] as number[], remark: '', inputValue: '', syncPlatform: false,
})

const manualInputType = computed<InputType | undefined>(() => {
  const id = manual.scenePath[2]
  return scenes.value.find((s) => s.id === id)?.inputType
})

function openManual() {
  manual.visible = true
}

async function runManual() {
  if (!manual.caseId.trim()) {
    ElMessage.warning('请输入订单号')
    return
  }
  if (manual.scenePath.length !== 3) {
    ElMessage.warning('请选择报备场景')
    return
  }
  manual.running = true
  try {
    // 报备客户等规则挂在客户分支上，后端要按订单来源 / 服务类型挑分支，同步平台也要来源机构，所以先查单
    const order = await taskApi.queryOrder(manual.caseId.trim()).catch(() => null) as Record<string, any> | null
    const rec = await reportApi.simulate({
      caseId: manual.caseId.trim(),
      caseFromOrgId: order?.caseFromOrgId != null ? Number(order.caseFromOrgId) : undefined,
      rescueType: order?.rescueType != null ? Number(order.rescueType) : undefined,
      vehNo: order?.vehNo || undefined,
      rescueCategoryName: order?.rescueCategoryName || undefined,
      sceneId: manual.scenePath[2],
      remark: manual.remark || undefined,
      inputValue: manual.inputValue || undefined,
      syncPlatform: manual.syncPlatform,
    })
    manual.visible = false
    ElMessage.success(`${rec.branchName ? `【${rec.branchName}】` : ''}系统回复：${rec.systemReply}${rec.csIntervene ? '（已生成客服沟通异常）' : ''}`)
    await loadRecords()
  } finally {
    manual.running = false
  }
}

onMounted(async () => {
  // 哪个读不出来，http 都已经弹了原因，别的照样要读
  await Promise.allSettled([loadConfig(), loadRecords()])
  loadCustomers() // 表格里「适用/排除客户」要按 ID 显示名称
})
</script>

<style scoped>
.rs { display: flex; flex-direction: column; gap: 16px; height: 100%; overflow: auto; }
.rs-head { display: flex; align-items: flex-end; justify-content: space-between; gap: 12px; }
.rs-title { font-size: 20px; font-weight: 800; color: var(--rc-text); margin-top: 4px; }
.rs-head-right { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; justify-content: flex-end; }

.rs-config { display: grid; grid-template-columns: 320px 1fr; gap: 16px; align-items: start; }
@media (max-width: 1100px) { .rs-config { grid-template-columns: 1fr; } }

.rs-cust { display: flex; flex-wrap: wrap; gap: 4px; }
.rs-ellipsis { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; max-width: 100%; }
.rs-tree-card, .rs-scene-card, .rs-records-card { padding: 14px 16px; display: flex; flex-direction: column; gap: 12px; }
.rs-card-head { display: flex; align-items: center; justify-content: space-between; gap: 10px; flex-wrap: wrap; }
.rs-card-actions { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }

.rs-node { display: flex; align-items: center; gap: 6px; width: 100%; padding-right: 6px; }
.rs-node-name { flex: 1; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.rs-node-name--l1 { font-weight: 700; }
.rs-node-count { font-size: 12px; color: var(--rc-text-3); font-family: var(--rc-mono); }
.rs-node-ops { display: none; gap: 0; }
.rs-node:hover .rs-node-ops { display: inline-flex; }

.rs-sub { font-size: 12px; color: var(--rc-text-3); }
.rs-hint { margin-left: 10px; font-size: 12px; color: var(--rc-text-3); }
.rs-tokens { display: flex; flex-wrap: wrap; gap: 6px; margin-top: 8px; }
.rs-expand { display: flex; flex-direction: column; gap: 6px; padding: 6px 12px; font-size: 13px; color: var(--rc-text-2); }
.rs-pre { margin: 4px 0 0; white-space: pre-wrap; font-family: inherit; background: var(--rc-surface-2); border: 1px solid var(--rc-border); border-radius: var(--rc-radius-sm); padding: 8px 10px; }
.rs-pager { display: flex; justify-content: flex-end; }
.rs-audit-top { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 10px; margin-bottom: 14px; }
.rs-audit-kpi {
  display: flex; flex-direction: column; gap: 3px;
  padding: 10px 12px; border-radius: 10px;
  background: var(--rc-surface-2); border: 1px solid var(--rc-border);
}
.rs-audit-lbl { font-size: 12px; color: var(--rc-text-3); }
.rs-audit-val { font-size: 22px; font-weight: 800; color: var(--rc-text); line-height: 1.2; }
.rs-audit-val.is-warn { color: var(--rc-warning); }
.rs-audit-val.is-danger { color: var(--rc-danger); }
.rs-audit-sec { margin-top: 12px; }
.rs-audit-sec-title { font-size: 12px; font-weight: 700; color: var(--rc-text-2); margin-bottom: 6px; }
.rs-audit-tags { display: flex; flex-wrap: wrap; gap: 6px; }
@media (max-width: 640px) { .rs-audit-top { grid-template-columns: repeat(2, minmax(0, 1fr)); } }
</style>

<style>
.rs-pre-tip { white-space: pre-line; max-width: 360px; }
</style>
