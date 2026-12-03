<template>
  <div class="mo">
    <!-- 页头 -->
    <div class="mo-head">
      <div>
        <span class="rc-eyebrow">SOS ORDER · {{ isPre ? '批量预派单' : '批量建单' }}</span>
        <h2 class="mo-title">{{ isPre ? '多任务预派单' : '多订单发起' }}</h2>
      </div>
      <div class="mo-head-right">
        <el-tag v-if="autoToken" type="success" size="small">{{ tokenManual ? 'ESB Token 手动填写' : 'ESB Token 已获取' }}</el-tag>
        <el-tag v-else-if="tokenLoading" type="info" size="small">Token 获取中…</el-tag>
        <el-tag v-else type="danger" size="small">Token 未获取</el-tag>
        <el-button size="small" :loading="tokenLoading" @click="fetchToken(true)">重新获取</el-button>
      </div>
    </div>

    <!-- 生成条件 -->
    <div class="rc-card mo-cond">
      <div class="mo-cond-head">
        <div class="rc-panel-title">
          生成条件 <span class="rc-sub">按地市随机撒点生成救援地址，再按里程反推目的地</span>
        </div>
        <el-button link size="small" @click="condCollapsed = !condCollapsed">
          {{ condCollapsed ? '展开条件' : '收起条件' }}
        </el-button>
      </div>

      <el-form :model="form" :rules="rules" ref="formRef" label-width="120px" size="default">
        <div v-show="!condCollapsed">
          <el-row :gutter="16">
            <el-col :span="8">
              <el-form-item label="地市" prop="cityPath">
                <el-cascader
                  v-model="form.cityPath"
                  :props="cityProps"
                  class="w-full"
                  placeholder="选择省 / 地市"
                  filterable
                />
              </el-form-item>
            </el-col>
            <el-col :span="8">
              <el-form-item label="条数" prop="count">
                <el-input-number v-model="form.count" :min="1" :max="200" controls-position="right" class="w-full" />
              </el-form-item>
            </el-col>
            <el-col :span="8">
              <el-form-item label="撒点半径(km)">
                <el-input-number v-model="form.spreadKm" :min="1" :max="80" :step="1" controls-position="right" class="w-full" />
              </el-form-item>
            </el-col>

            <el-col :span="8">
              <el-form-item label="里程(km)" prop="mileageKm">
                <el-input-number
                  v-model="form.mileageKm"
                  :min="0.5" :max="500" :step="1" :precision="1"
                  :disabled="!form.withDest"
                  controls-position="right" class="w-full"
                />
              </el-form-item>
            </el-col>
            <el-col :span="8">
              <el-form-item label="里程浮动(±%)">
                <el-input-number
                  v-model="form.mileageJitter"
                  :min="0" :max="50" :step="5"
                  :disabled="!form.withDest"
                  controls-position="right" class="w-full"
                />
              </el-form-item>
            </el-col>
            <el-col :span="8">
              <el-form-item label="生成目的地">
                <el-switch v-model="form.withDest" />
                <span class="mo-hint">{{ form.withDest ? '按驾车里程校正目的地' : '仅生成救援地址' }}</span>
              </el-form-item>
            </el-col>
          </el-row>

          <el-divider content-position="left">救援信息</el-divider>

          <el-row :gutter="16">
            <el-col :span="8">
              <el-form-item label="救援类型" prop="rescueType">
                <el-select v-model="form.rescueType" class="w-full">
                  <el-option v-for="t in RESCUE_TYPES" :key="t.value" :value="t.value" :label="t.label" />
                </el-select>
              </el-form-item>
            </el-col>
            <el-col :span="8">
              <el-form-item label="救援项目" prop="rescueCategory">
                <el-select v-model="form.rescueCategory" class="w-full" filterable>
                  <el-option v-for="c in RESCUE_CATEGORIES" :key="c.value" :value="c.value" :label="c.label" />
                </el-select>
              </el-form-item>
            </el-col>
            <el-col :span="8">
              <el-form-item label="故障描述">
                <el-input v-model="form.malfunctionDesc" placeholder="例：启动不了" />
              </el-form-item>
            </el-col>
            <el-col :span="8">
              <el-form-item label="备注">
                <el-input v-model="form.remark" placeholder="备注（选填）" />
              </el-form-item>
            </el-col>
          </el-row>

          <el-divider content-position="left">车主信息</el-divider>

          <el-row :gutter="16">
            <el-col :span="8">
              <el-form-item label="随机车主信息">
                <el-switch v-model="form.randomOwner" />
                <span class="mo-hint">{{ form.randomOwner ? '每单随机车牌 / 姓名 / 手机' : '所有订单使用固定值' }}</span>
              </el-form-item>
            </el-col>
            <template v-if="form.randomOwner">
              <el-col :span="8">
                <el-form-item label="车牌前缀">
                  <el-input v-model="form.platePrefix" placeholder="例：苏A（按地市自动带出）" />
                </el-form-item>
              </el-col>
            </template>
            <template v-else>
              <el-col :span="8">
                <el-form-item label="车牌号" prop="vehNo">
                  <el-input v-model="form.vehNo" placeholder="例：苏AB0065" />
                </el-form-item>
              </el-col>
              <el-col :span="8">
                <el-form-item label="用户姓名" prop="userName">
                  <el-input v-model="form.userName" placeholder="用户姓名" />
                </el-form-item>
              </el-col>
              <el-col :span="8">
                <el-form-item label="用户手机" prop="userPhone">
                  <el-input v-model="form.userPhone" placeholder="手机号" />
                </el-form-item>
              </el-col>
            </template>
            <el-col :span="8">
              <el-form-item label="车型代码">
                <el-input v-model="form.carKindCode" placeholder="例：A" />
              </el-form-item>
            </el-col>
            <el-col :span="8">
              <el-form-item label="座位数">
                <el-input-number v-model="form.seatCount" :min="1" :max="99" controls-position="right" class="w-full" />
              </el-form-item>
            </el-col>
          </el-row>

          <el-divider content-position="left">机构信息</el-divider>

          <el-row :gutter="16">
            <el-col :span="8">
              <el-form-item label="来源机构ID" prop="caseFromOrgId">
                <el-input-number v-model="form.caseFromOrgId" controls-position="right" class="w-full" placeholder="例：1069" />
              </el-form-item>
            </el-col>
            <el-col :span="8">
              <el-form-item label="自动分配机构ID">
                <el-input-number v-model="form.autoAssignToOrgId" controls-position="right" class="w-full" placeholder="例：1057" />
              </el-form-item>
            </el-col>
            <el-col :span="8">
              <el-form-item label="发单间隔(ms)">
                <el-input-number v-model="form.sendIntervalMs" :min="0" :max="10000" :step="200" controls-position="right" class="w-full" />
              </el-form-item>
            </el-col>
          </el-row>

        </div>

        <el-form-item>
          <el-button type="primary" :loading="generating" @click="generatePreview">生成预览</el-button>
          <el-button v-if="busy" type="danger" plain @click="aborted = true">停止</el-button>
          <el-button :disabled="busy" @click="resetAll">重置</el-button>
        </el-form-item>

        <el-progress
          v-if="busy"
          :percentage="progressPercent"
          :status="aborted ? 'exception' : undefined"
          :stroke-width="10"
        >
          <span class="rc-mono">{{ progress.done }} / {{ progress.total }}</span>
        </el-progress>
        <div v-if="queueHint" class="mo-queue-hint">
          <el-icon class="is-loading"><Loading /></el-icon>
          <span>{{ queueHint }}</span>
        </div>
      </el-form>
    </div>

    <!-- 预览 & 发单 -->
    <div ref="tableCardRef" class="rc-card mo-table-card">
      <div class="mo-table-head">
        <div class="rc-panel-title">待发列表</div>
        <div class="mo-table-actions">
          <el-input
            v-model="importCaseIds"
            size="small" clearable style="width: 260px"
            placeholder="已有订单号，多个用逗号分隔"
            :disabled="busy"
            @keyup.enter="importOrders"
          >
            <template #append>
              <el-button :loading="importing" :disabled="busy" @click="importOrders">添加</el-button>
            </template>
          </el-input>
          <span class="rc-badge rc-badge--idle"><span class="rc-dot"></span>待发 {{ stat.pending }}</span>
          <span class="rc-badge rc-badge--running"><span class="rc-dot"></span>成功 {{ stat.ok }}</span>
          <span class="rc-badge rc-badge--danger"><span class="rc-dot"></span>失败 {{ stat.fail }}</span>
          <span v-if="stat.simulating" class="rc-badge rc-badge--info"><span class="rc-dot"></span>模拟中 {{ stat.simulating }}</span>
          <el-button
            type="primary" size="small"
            :loading="submitting"
            :disabled="generating || simulating || !stat.sendable"
            @click="submitAll"
          >
            提交 {{ stat.sendable }} 单
          </el-button>
          <el-button
            v-if="isPre"
            type="success" size="small"
            :disabled="generating || submitting || !selectedRows.length"
            @click="openPreDialog"
          >
            预派单选中 {{ selectedRows.length }} 单
          </el-button>
          <el-button
            v-else
            type="success" size="small"
            :loading="simulating"
            :disabled="generating || submitting || !selectedRows.length"
            @click="openSimDialog"
          >
            模拟选中 {{ selectedRows.length }} 单
          </el-button>
          <el-button size="small" :disabled="!stat.ok" @click="copyCaseIds">复制订单号</el-button>
          <el-button v-if="stat.simulating" size="small" @click="router.push('/task')">去任务管理</el-button>
          <el-button size="small" :disabled="!rows.length || busy" @click="rows = []">清空</el-button>
        </div>
      </div>

      <el-table
        ref="tableRef"
        :data="rows" border stripe size="small" style="flex: 1" max-height="480"
        @selection-change="selectedRows = $event"
      >
        <el-table-column type="selection" width="46" :selectable="isPre ? canPreDispatch : canSimulate" />
        <el-table-column type="index" width="46" />
        <!-- F 型理论：左轴优先放核心决策列（订单号/状态 → 模拟/预派单进度） -->
        <el-table-column label="订单 / 发单" min-width="180" show-overflow-tooltip>
          <template #default="{ row }">
            <div class="mo-cell-row">
              <span class="rc-mono font-bold">{{ row.vehNo }}</span>
              <el-tag v-if="row.imported" size="small" type="info">已有订单</el-tag>
              <el-tag v-else size="small" :type="statusType(row.status)">{{ statusText(row.status) }}</el-tag>
            </div>
            <div v-if="row.caseId" class="mo-sub rc-mono">{{ row.caseId }}</div>
            <div v-if="row.message" class="mo-sub">{{ row.message }}</div>
          </template>
        </el-table-column>
        <el-table-column v-if="isPre" label="预派单" min-width="220">
          <template #default="{ row }">
            <template v-if="row.caseId && preResults[row.caseId]?.length">
              <div v-for="e in preResults[row.caseId]" :key="e.orgId" class="mo-sub">
                <el-tag size="small" effect="plain" :type="e.status === 'ok' ? 'success' : 'danger'">
                  {{ e.orgId }}
                </el-tag>
                <template v-if="e.status === 'ok'">{{ e.jisName }} · {{ e.vehNo }} · {{ e.minutes }}分钟</template>
                <span v-else :title="e.message">{{ e.message }}</span>
              </div>
            </template>
            <span v-else class="mo-sub">—</span>
          </template>
        </el-table-column>
        <!-- 渐进式披露：单元格只留主状态 + 4 节点 + 报备简标，详细回复/报错点「详情」抽屉看 -->
        <el-table-column v-else label="模拟进度" min-width="210">
          <template #default="{ row }">
            <template v-if="row.simStatus === 'none'">
              <span class="mo-sub">—</span>
            </template>
            <template v-else>
              <div class="mo-cell-row">
                <el-tag size="small" :type="simTagType(row.simStatus)">{{ simText(row.simStatus) }}</el-tag>
                <span v-if="row.taskState" class="mo-sub rc-mono">
                  {{ taskStateText(row.taskState) }} {{ row.taskProgress }}%
                </span>
                <el-tag
                  v-if="row.reportEnabled || row.reportMessage"
                  size="small" effect="plain"
                  :type="row.reportEnabled ? (row.reportDone ? 'success' : 'warning') : 'danger'"
                >{{ row.reportEnabled ? (row.reportDone ? '已报备' : '待报备') : '未报备' }}</el-tag>
                <el-tag
                  v-if="row.reportDone && row.reportPlatformResult && !row.reportPlatformResult.startsWith('已提交')"
                  size="small" type="danger" effect="plain"
                >平台失败</el-tag>
              </div>
              <div v-if="row.taskState" class="mo-flow">
                <span class="mo-step" :class="{ 'mo-step--on': row.flow.signed }">签收</span>
                <span class="mo-step" :class="{ 'mo-step--on': row.flow.arrived }">到达</span>
                <span class="mo-step" :class="{ 'mo-step--on': row.flow.started }">开始</span>
                <span class="mo-step" :class="{ 'mo-step--on': row.flow.completed }">完成</span>
                <span v-if="row.simTech" class="mo-sub ml-1">{{ row.simTech }}</span>
              </div>
              <div v-if="row.simMessage && !row.simTaskId" class="mo-sub mo-err-line" :title="row.simMessage">{{ row.simMessage }}</div>
            </template>
          </template>
        </el-table-column>
        <el-table-column label="车主" width="115" show-overflow-tooltip>
          <template #default="{ row }">
            <div>{{ row.userName }}</div>
            <div class="mo-sub rc-mono">{{ row.userPhone }}</div>
          </template>
        </el-table-column>
        <el-table-column label="救援地址" min-width="170" show-overflow-tooltip>
          <template #default="{ row }">
            <div>{{ row.rescueAddress }}</div>
            <div class="mo-sub rc-mono">{{ row.rescueCountyCode }} · {{ row.rescueLon }},{{ row.rescueLat }}</div>
          </template>
        </el-table-column>
        <el-table-column label="目的地" min-width="170" show-overflow-tooltip>
          <template #default="{ row }">
            <template v-if="row.expdestAddress">
              <div>
                <el-tag v-if="row.destSimulated" size="small" type="warning" effect="plain" class="mr-1">随机终点</el-tag>
                {{ row.expdestAddress }}
              </div>
              <div class="mo-sub rc-mono">{{ row.expdestCountyCode }} · {{ row.expdestLon }},{{ row.expdestLat }}</div>
            </template>
            <span v-else class="mo-sub">— 模拟时随机</span>
          </template>
        </el-table-column>
        <el-table-column label="里程" width="80" align="right">
          <template #default="{ row }">
            <span v-if="row.distanceKm" class="rc-mono">{{ row.distanceKm.toFixed(1) }} km</span>
            <span v-else class="mo-sub">—</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="160" fixed="right">
          <template #default="{ row, $index }">
            <el-button
              v-if="!isPre && row.simStatus !== 'none'"
              link size="small" type="info"
              @click="detailRow = row"
            >详情</el-button>
            <el-button
              v-if="!row.imported"
              link size="small" type="primary"
              :disabled="busy"
              @click="regenerateRow($index)"
            >重新生成</el-button>
            <el-button
              link size="small" type="danger"
              :disabled="busy"
              @click="rows.splice($index, 1)"
            >删除</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="先填生成条件点「生成预览」，或直接输入已有订单号添加" :image-size="60" />
        </template>
      </el-table>
    </div>

    <!-- 渐进式披露 L3：单行模拟 & 报备明细抽屉 -->
    <el-drawer v-model="detailDrawerOpen" title="模拟与报备明细" size="420px" append-to-body>
      <template v-if="detailRow">
        <dl class="mo-drawer-kv">
          <div class="rc-kv"><dt>订单号</dt><dd class="rc-mono">{{ detailRow.caseId || '—' }}</dd></div>
          <div class="rc-kv"><dt>任务号</dt><dd class="rc-mono">{{ detailRow.simTaskId || '—' }}</dd></div>
          <div class="rc-kv"><dt>车牌 / 车主</dt><dd>{{ detailRow.vehNo }} · {{ detailRow.userName }} {{ detailRow.userPhone }}</dd></div>
          <div class="rc-kv"><dt>执行技师</dt><dd>{{ detailRow.simTech || detailRow.dispatchedJisName || '—' }}</dd></div>
          <div class="rc-kv"><dt>进度状态</dt><dd>{{ detailRow.taskState ? `${taskStateText(detailRow.taskState)} (${detailRow.taskProgress}%)` : simText(detailRow.simStatus) }}</dd></div>
          <div class="rc-kv" v-if="detailRow.simMessage"><dt>启动说明</dt><dd>{{ detailRow.simMessage }}</dd></div>
          <div class="rc-kv" v-if="detailRow.uploadStatus !== 'none' || detailRow.uploadMessage">
            <dt>分步传照</dt><dd>{{ detailRow.uploadMessage || uploadText(detailRow.uploadStatus) }}</dd>
          </div>
          <div class="rc-kv" v-if="detailRow.reportEnabled || detailRow.reportMessage">
            <dt>模拟报备</dt>
            <dd>
              {{ detailRow.reportEnabled ? (detailRow.reportDone ? '已报备' : '待报备') : '未报备' }}
              <div v-if="detailRow.reportMessage" class="mo-sub mt-1">{{ detailRow.reportMessage }}</div>
            </dd>
          </div>
          <div class="rc-kv" v-if="detailRow.reportDone && detailRow.reportReply">
            <dt>系统回复</dt>
            <dd>
              <div>{{ detailRow.reportReply }}</div>
              <div class="mt-1 flex gap-1">
                <el-tag v-if="detailRow.reportCustomerNotified" size="small" type="success" effect="plain">已报备客户</el-tag>
                <el-tag v-if="detailRow.reportCsIntervene" size="small" type="danger" effect="plain">客服介入</el-tag>
              </div>
            </dd>
          </div>
          <div class="rc-kv" v-if="detailRow.reportDone">
            <dt>平台同步</dt>
            <dd>{{ detailRow.reportPlatformResult || (sim.reportSyncPlatform ? '平台提交中…' : '仅本地模拟（未开同步）') }}</dd>
          </div>
          <div class="rc-kv"><dt>救援地址</dt><dd>{{ detailRow.rescueAddress }}</dd></div>
          <div class="rc-kv"><dt>目的地</dt><dd>{{ detailRow.expdestAddress || '模拟时随机生成' }}</dd></div>
        </dl>
      </template>
    </el-drawer>

    <!-- 模拟参数（渐进式披露 3 分步 Tab + 蒙特卡洛波次耗时预演） -->
    <el-dialog v-model="simDialogVisible" title="批量任务模拟" width="660px" append-to-body>
      <!-- 蒙特卡洛波次预演摘要条（金字塔结论先行） -->
      <div class="mo-mc-box">
        <div class="mo-mc-head">
          <div class="mo-mc-title">
            <span class="rc-eyebrow">MONTE CARLO · {{ waveEstimate.trials }} 轮耗时预演</span>
            <span class="mo-mc-sub">选中 <b>{{ selectedRows.length }}</b> 单 · 分 <b>{{ waveEstimate.waves }}</b> 波次（并发 {{ waveEstimate.techCount }} 人）</span>
          </div>
          <el-button link size="small" type="primary" @click="mcSeed++">重跑抽样</el-button>
        </div>
        <div class="mo-mc-metrics">
          <div class="mo-mc-item">
            <span class="mo-mc-lbl">P50 中位总耗时</span>
            <span class="mo-mc-val rc-mono">{{ formatEstSec(waveEstimate.p50Sec) }}</span>
          </div>
          <div class="mo-mc-item">
            <span class="mo-mc-lbl">P95 尾部耗时</span>
            <span class="mo-mc-val rc-mono">{{ formatEstSec(waveEstimate.p95Sec) }}</span>
          </div>
          <div class="mo-mc-item">
            <span class="mo-mc-lbl">超 1 小时风险</span>
            <span class="mo-mc-val rc-mono" :class="{ 'is-danger': waveEstimate.exceedHourProb > 0.05 }">
              {{ Math.round(waveEstimate.exceedHourProb * 100) }}%
            </span>
          </div>
          <div class="mo-mc-item" v-if="waveEstimate.extraTechGainPct > 0">
            <span class="mo-mc-lbl">加 1 名技师可提速</span>
            <span class="mo-mc-val rc-mono is-ok">-{{ waveEstimate.extraTechGainPct }}%</span>
          </div>
        </div>
      </div>

      <el-alert
        v-if="sim.autoTechnicianFlow && !activeTechs.length"
        type="warning" :closable="false" show-icon class="mo-sim-alert"
        title="自动技师流程需要技师 App token"
        description="用坐席 token 签收会被外部平台拒绝（登录的技师编号与派发的技师编号不符），请把令牌来源选成技师或轮转。"
      />

      <el-form :model="sim" label-width="130px" size="default">
        <el-tabs v-model="simTab" class="mo-sim-tabs">
          <el-tab-pane label="① 调度与技师身份" name="dispatch">
            <el-row :gutter="16">
              <el-col :span="24">
                <el-form-item label="令牌来源">
                  <el-radio-group v-model="sim.tokenSource" @change="onTokenSourceChange">
                    <el-radio value="auto">坐席</el-radio>
                    <el-radio value="hu">胡伟技师</el-radio>
                    <el-radio value="chen">陈123456技师</el-radio>
                    <el-radio value="rotate">轮转（多技师）</el-radio>
                  </el-radio-group>
                  <el-tag v-if="techLoading" type="info" size="small" class="ml-2">获取中…</el-tag>
                  <template v-else-if="sim.tokenSource !== 'auto'">
                    <el-tag
                      v-for="t in activeTechs" :key="t.key"
                      type="success" size="small" class="ml-2"
                    >{{ t.jisName || t.label }} / {{ t.jisId }}</el-tag>
                    <el-tag v-if="!activeTechs.length" type="danger" size="small" class="ml-2">未获取</el-tag>
                  </template>
                  <div class="mo-hint" style="margin-left: 0">
                    派单/调度用坐席 token；技师签收、到达、开始、完成和 GPS 上报用这里选的 token。
                  </div>
                </el-form-item>
              </el-col>
              <el-col :span="12">
                <el-form-item label="救援机构ID" required>
                  <el-input v-model="sim.rescueOrgId" placeholder="未派单时用它派给救援公司" />
                </el-form-item>
              </el-col>
              <el-col :span="12">
                <el-form-item label="调度项目">
                  <el-select v-model="sim.dispatchCategory" class="w-full">
                    <el-option label="保持订单原项目" :value="''" />
                    <el-option
                      v-for="c in RESCUE_CATEGORIES" :key="c.value"
                      :label="c.label" :value="c.value"
                    />
                  </el-select>
                </el-form-item>
              </el-col>
              <el-col :span="12">
                <el-form-item label="技师ID" required>
                  <el-input
                    v-model="sim.jisId"
                    :disabled="sim.tokenSource !== 'auto'"
                    :placeholder="sim.tokenSource === 'rotate' ? '轮转模式下按单自动分配' : '调度技师用（jisId）'"
                  />
                </el-form-item>
              </el-col>
              <el-col :span="12">
                <el-form-item label="技师姓名">
                  <el-input
                    v-model="sim.jisName"
                    :disabled="sim.tokenSource !== 'auto'"
                    :placeholder="sim.tokenSource === 'rotate' ? '轮转模式下按单自动分配' : '选填'"
                  />
                </el-form-item>
              </el-col>
              <el-col :span="12">
                <el-form-item label="救援车辆ID">
                  <el-input v-model="sim.vehId" placeholder="选填" />
                </el-form-item>
              </el-col>
              <el-col :span="12">
                <el-form-item label="所属公司名称">
                  <el-input v-model="sim.companyName" placeholder="选填" />
                </el-form-item>
              </el-col>
              <el-col :span="12">
                <el-form-item label="预计到达(分钟)">
                  <el-input-number v-model="sim.estArrDur" :min="1" :max="600" controls-position="right" class="w-full" />
                </el-form-item>
              </el-col>
            </el-row>
          </el-tab-pane>

          <el-tab-pane label="② 轨迹与拍照" name="route">
            <el-row :gutter="16">
              <el-col :span="12">
                <el-form-item label="速度(km/h)">
                  <el-input-number v-model="sim.speed" :min="5" :max="200" :step="10" controls-position="right" class="w-full" />
                </el-form-item>
              </el-col>
              <el-col :span="12">
                <el-form-item label="上报间隔(秒)">
                  <el-input-number v-model="sim.interval" :min="5" :max="600" :step="5" controls-position="right" class="w-full" />
                </el-form-item>
              </el-col>
              <el-col :span="12">
                <el-form-item label="启动间隔(ms)">
                  <el-input-number v-model="sim.gapMs" :min="0" :max="10000" :step="500" controls-position="right" class="w-full" />
                </el-form-item>
              </el-col>
              <el-col :span="12">
                <el-form-item label="随机终点里程(km)">
                  <el-input-number
                    v-model="sim.randomDestKm"
                    :min="0.5" :max="100" :step="1" :precision="1"
                    controls-position="right" class="w-full"
                  />
                </el-form-item>
              </el-col>
              <el-col :span="24">
                <el-form-item label="自动技师流程">
                  <el-switch v-model="sim.autoTechnicianFlow" />
                  <span class="mo-hint">签收 / 到达 / 开始 / 完成按进度自动触发</span>
                </el-form-item>
              </el-col>
              <el-col :span="24">
                <el-form-item label="救援中上传照片">
                  <el-switch v-model="sim.uploadPhotos" :disabled="!sim.autoTechnicianFlow" />
                  <span class="mo-hint">
                    按技师 App 拍照步骤由后端分段上传（带 GPS 水印）；传完才点下一步。
                    <template v-if="!sim.autoTechnicianFlow">需先开自动技师流程</template>
                  </span>
                </el-form-item>
              </el-col>
            </el-row>
          </el-tab-pane>

          <el-tab-pane name="report">
            <template #label>
              <span>③ 模拟报备</span>
              <el-tag v-if="sim.reportEnabled" size="small" type="success" class="ml-1">已开</el-tag>
            </template>
            <el-row :gutter="16">
              <el-col :span="24">
                <el-form-item label="模拟报备">
                  <el-switch v-model="sim.reportEnabled" />
                  <span class="mo-hint">
                    供应商在救援过程中提交一次报备；结果记录在「报备场景配置 → 模拟记录」
                  </span>
                  <el-tag v-if="reportConfigLoading || platformTreeLoading" size="small" type="info" class="ml-2">配置加载中…</el-tag>
                </el-form-item>
              </el-col>
              <template v-if="sim.reportEnabled">
                <el-col :span="12">
                  <el-form-item label="报备类型">
                    <el-cascader
                      v-model="sim.reportCategoryPath"
                      :options="reportCategoryOptions"
                      :props="{ checkStrictly: true, expandTrigger: 'hover' }"
                      clearable class="w-full"
                      placeholder="全部类型（按来源/服务类型匹配）"
                      @change="sim.reportSceneId = ''"
                    />
                    <div class="mo-hint" style="margin-left: 0">
                      <template v-if="platformTreeError">{{ platformTreeError }}</template>
                      <template v-else>
                        平台树（客户 {{ reportOrgId }} ·
                        {{ RESCUE_TYPES.find((t) => t.value === reportRescueType)?.label ?? reportRescueType }}）
                      </template>
                      <el-button link type="primary" size="small" @click="loadPlatformReportTree(true)">刷新</el-button>
                    </div>
                  </el-form-item>
                </el-col>
                <el-col :span="12">
                  <el-form-item label="场景">
                    <el-select v-model="sim.reportSceneId" class="w-full" filterable>
                      <el-option label="自动匹配（按订单来源 / 服务类型）" :value="''" />
                      <el-option
                        v-for="(sc, i) in reportSceneOptions" :key="sc.id + '-' + i"
                        :label="sc.label" :value="sc.id" :disabled="sc.disabled"
                      />
                    </el-select>
                  </el-form-item>
                </el-col>
                <el-col :span="24">
                  <el-form-item label="触发时机">
                    <el-radio-group v-model="sim.reportTrigger">
                      <el-radio v-for="t in REPORT_TRIGGERS" :key="t.value" :value="t.value" :disabled="t.value !== 'start' && !sim.autoTechnicianFlow">
                        {{ t.label }}
                      </el-radio>
                    </el-radio-group>
                    <el-checkbox v-if="sim.reportSceneId === ''" v-model="sim.reportRandom" class="ml-3">多个场景都适用时随机挑</el-checkbox>
                  </el-form-item>
                </el-col>
                <template v-if="reportInputKind === 'text'">
                  <el-col :span="24">
                    <el-form-item label="报备内容">
                      <el-input
                        v-model="sim.reportRemark" type="textarea" :rows="3" maxlength="200" show-word-limit
                        placeholder="请输入报备内容（空则按场景自动生成）"
                      />
                    </el-form-item>
                  </el-col>
                </template>
                <template v-else-if="reportInputKind === 'book'">
                  <el-col :span="12">
                    <el-form-item label="预约时间">
                      <el-date-picker
                        v-model="sim.reportBookTime" type="datetime" class="w-full"
                        value-format="YYYY-MM-DD HH:mm:ss" format="YYYY-MM-DD HH:mm"
                        :disabled-date="(d: Date) => d.getTime() < Date.now() - 86400000"
                        placeholder="空则现在 +1~24h 随机"
                      />
                    </el-form-item>
                  </el-col>
                </template>
                <template v-else-if="reportInputKind === 'subsidy'">
                  <el-col :span="12">
                    <el-form-item label="预估里程(km)">
                      <el-input-number v-model="sim.reportMile" :min="0" :precision="2" :step="1" class="w-full" placeholder="空则随机" />
                    </el-form-item>
                  </el-col>
                  <el-col :span="12">
                    <el-form-item label="补贴子类型">
                      <el-select v-model="sim.reportSubType" class="w-full" clearable placeholder="随机">
                        <el-option v-for="t in platformSubTypes" :key="t.key" :label="t.value" :value="t.key" />
                      </el-select>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12">
                    <el-form-item label="补贴金额(元)">
                      <el-input-number v-model="sim.reportAmount" :min="0" :precision="2" :step="10" class="w-full" placeholder="空则 50~300 随机" />
                    </el-form-item>
                  </el-col>
                  <el-col :span="24">
                    <el-form-item label="描述">
                      <el-input v-model="sim.reportRemark" type="textarea" :rows="3" maxlength="200" show-word-limit placeholder="空则按场景自动生成" />
                    </el-form-item>
                  </el-col>
                </template>
                <el-col v-else :span="24">
                  <el-form-item label="说明文字">
                    <el-input v-model="sim.reportRemark" maxlength="200" placeholder="自动匹配时按各自录入类型随机；此处只填说明文字（空则自动生成）" />
                  </el-form-item>
                </el-col>
                <el-col :span="24">
                  <el-form-item label="同步到平台">
                    <el-switch v-model="sim.reportSyncPlatform" />
                    <span class="mo-hint">用供应商账号提交真实问题报备记录（problemReport/record/add）</span>
                    <el-alert
                      v-if="!sim.reportSyncPlatform" type="warning" show-icon :closable="false"
                      title="关着的话只在本系统内模拟，平台上不会有任何报备记录" class="mt-2"
                    />
                  </el-form-item>
                </el-col>
              </template>
            </el-row>
          </el-tab-pane>
        </el-tabs>
      </el-form>
      <template #footer>
        <el-button @click="simDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="simulating" :disabled="techLoading" @click="simulateSelected">开始模拟</el-button>
      </template>
    </el-dialog>

    <PreDispatchDialog
      v-if="isPre"
      v-model="preDialogVisible"
      :orders="preOrders"
      @result="onPreResult"
    />
  </div>
</template>

<script setup lang="ts">
import { ref, reactive, computed, watch, nextTick, onMounted, onUnmounted } from 'vue'
import { useRouter } from 'vue-router'
import type { CascaderProps, FormInstance, FormRules, TableInstance } from 'element-plus'
import { ElMessage } from 'element-plus'
import { taskApi } from '@/api/task'
import { onEsbTokenChanged } from '@/stores/externalToken'
import type { CreateOrderRequest, OrderDetail, TaskState } from '@/types/task'
import { RESCUE_TYPES, RESCUE_CATEGORIES, CATEGORIES_NEED_DEST } from '@/constants/rescue'
import { reportApi, REPORT_TRIGGERS, type ReportCategory, type ReportScene } from '@/api/report'
import { reportCfgApi, type PlatformCategoryNode } from '@/api/reportCfg'
import { platePrefixOf, randomPlate, randomName, randomPhone, randomAccidentNo } from '@/utils/mock'
import { estimateBatchWavesMonteCarlo } from '@/utils/monteCarlo'
import type { PreDispatchEntry } from '@/api/preDispatch'
import PreDispatchDialog from '@/components/order/PreDispatchDialog.vue'
import {
  fetchDistrict,
  regeoPoint,
  randomPointInCircle,
  planDrivingRoute,
  resampleRoute,
  pickDestination,
  type DistrictNode,
} from '@/utils/amap'

/** 高德 Web 服务有 QPS 限制，连续调用之间留个间隔 */
const AMAP_GAP_MS = 120

const sleep = (ms: number) => new Promise((r) => setTimeout(r, ms))

type RowStatus = 'pending' | 'sending' | 'ok' | 'fail'
/** 模拟状态：未开始 / 准备中（派单调度规划）/ 已启动 / 启动失败 */
type SimStatus = 'none' | 'preparing' | 'running' | 'failed'
/** 照片：none=不传，armed=已随任务挂上，到达 / 开始后由后端分段上传 */
type UploadStatus = 'none' | 'armed'

interface PreviewRow {
  vehNo: string
  userName: string
  userPhone: string
  rescueAddress: string
  rescueCountyCode: string
  rescueLon: string
  rescueLat: string
  expdestAddress: string
  expdestCountyCode: string
  expdestLon: string
  expdestLat: string
  distanceKm: number
  /** true = 这单本身没有目的地，终点是模拟时随机生成的，只用来跑轨迹 */
  destSimulated: boolean
  status: RowStatus
  caseId: string
  message: string
  simStatus: SimStatus
  simTaskId: string
  simMessage: string
  uploadStatus: UploadStatus
  uploadMessage: string
  simTech: string
  /** true = 由订单号导入的已有订单，不参与发单 */
  imported: boolean
  /** 平台上这单已经派给的技师；有值时模拟必须用这位，否则签收会被拒 */
  dispatchedJisId: string
  dispatchedJisName: string
  taskState: TaskState | ''
  taskProgress: number
  flow: { signed: boolean; arrived: boolean; started: boolean; completed: boolean }
  /** 模拟报备：任务上是否挂了场景、场景/未命中说明、是否已提交及结果 */
  reportEnabled: boolean
  reportMessage: string
  reportDone: boolean
  reportReply: string
  reportPlatformResult: string
  reportCustomerNotified: boolean
  reportCsIntervene: boolean
}

const COND_KEY = 'multiOrderCond'
const SIM_KEY = 'multiOrderSim'
/** 单任务模拟页存的配置，用来给批量模拟参数做默认值 */
const TASK_FORM_KEY = 'task_form_config'

const props = withDefaults(defineProps<{
  /** predispatch = 多任务预派单页（MultiPreDispatchView 以此复用本页）：建完单后走预派单而不是 GPS 模拟 */
  mode?: 'order' | 'predispatch'
}>(), { mode: 'order' })
const isPre = computed(() => props.mode === 'predispatch')

const router = useRouter()

const formRef = ref<FormInstance>()
const rows = ref<PreviewRow[]>([])
const tableCardRef = ref<HTMLElement>()
const condCollapsed = ref(false)
const generating = ref(false)
const submitting = ref(false)
const simulating = ref(false)
const aborted = ref(false)
const progress = reactive({ done: 0, total: 0 })
const busy = computed(() => generating.value || submitting.value || simulating.value)

const form = reactive({
  cityPath: [] as string[],
  count: 5,
  spreadKm: 10,
  withDest: true,
  mileageKm: 15,
  mileageJitter: 10,
  rescueType: 1,
  rescueCategory: 1,
  malfunctionDesc: '启动不了',
  remark: '',
  randomOwner: true,
  platePrefix: '',
  vehNo: '',
  userName: '',
  userPhone: '',
  carKindCode: 'A',
  seatCount: 5,
  caseFromOrgId: undefined as number | undefined,
  autoAssignToOrgId: undefined as number | undefined,
  sendIntervalMs: 800,
})

const rules: FormRules = {
  cityPath: [{ required: true, message: '请选择地市', trigger: 'change' }],
  count: [{ required: true, message: '请填写条数', trigger: 'blur' }],
  mileageKm: [{ required: true, message: '请填写里程', trigger: 'blur' }],
  caseFromOrgId: [{ required: true, message: '请输入来源机构ID', trigger: 'blur' }],
  vehNo: [{ required: true, message: '请输入车牌号', trigger: 'blur' }],
  userName: [{ required: true, message: '请输入用户姓名', trigger: 'blur' }],
  userPhone: [{ required: true, message: '请输入用户手机', trigger: 'blur' }],
}

// ── 地市级联（高德行政区，懒加载：省 → 地市） ──────────────────────

const districtCache = new Map<string, DistrictNode>()

const cityProps: CascaderProps = {
  lazy: true,
  async lazyLoad(node, resolve) {
    try {
      if (node.level === 0) {
        const china = await fetchDistrict('', 1)
        const provinces = (china?.children ?? []).filter((d) => d.adcode)
        provinces.forEach((p) => districtCache.set(p.adcode, p))
        resolve(provinces.map((p) => ({ value: p.adcode, label: p.name, leaf: false })))
        return
      }
      const province = districtCache.get(String(node.value))
      const detail = await fetchDistrict(province?.name || String(node.label), 1)
      // 直辖市下一级是市辖区，同样当作「地市」用
      const cities = (detail?.children ?? []).filter((d) => d.adcode && d.center.lon)
      cities.forEach((c) => districtCache.set(c.adcode, c))
      resolve(cities.map((c) => ({ value: c.adcode, label: c.name, leaf: true })))
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : '行政区加载失败')
      resolve([])
    }
  },
}

const selectedCity = computed(() =>
  form.cityPath.length === 2 ? districtCache.get(form.cityPath[1]) : undefined,
)
const selectedProvince = computed(() =>
  form.cityPath.length ? districtCache.get(form.cityPath[0]) : undefined,
)

// 选定地市后带出车牌前缀（可手动改写）
watch(
  () => form.cityPath.join('/'),
  () => {
    const prefix = platePrefixOf(selectedProvince.value?.name ?? '', selectedCity.value?.name ?? '')
    if (prefix) form.platePrefix = prefix
  },
)

// 换救援项目时按「是否拖吊类」自动切换目的地开关（恢复本地条件的那一次不算）
const condReady = ref(false)
watch(
  () => form.rescueCategory,
  (category) => {
    if (condReady.value) form.withDest = CATEGORIES_NEED_DEST.has(category)
  },
)

// ── ESB Token ────────────────────────────────────────────────────

const autoToken = ref('')
const tokenLoading = ref(false)
const tokenManual = ref(false)

// 顶栏「令牌」里换了坐席令牌：跟着换（清除时置空，下次用到时会重新获取）
const stopEsbSync = onEsbTokenChanged((token) => {
  autoToken.value = token
  tokenManual.value = !!token
})
onUnmounted(stopEsbSync)

async function fetchToken(force = false) {
  tokenLoading.value = true
  try {
    const res = force ? await taskApi.refreshToken() : await taskApi.autoLogin()
    autoToken.value = res.token
    tokenManual.value = !!res.manual
  } catch {
    autoToken.value = ''
    ElMessage.error('ESB Token 自动获取失败')
  } finally {
    tokenLoading.value = false
  }
}

// ── 生成 ─────────────────────────────────────────────────────────

function emptyRow(): PreviewRow {
  return {
    vehNo: '', userName: '', userPhone: '',
    rescueAddress: '', rescueCountyCode: '', rescueLon: '', rescueLat: '',
    expdestAddress: '', expdestCountyCode: '', expdestLon: '', expdestLat: '',
    distanceKm: 0, destSimulated: false, status: 'pending', caseId: '', message: '',
    simStatus: 'none', simTaskId: '', simMessage: '',
    uploadStatus: 'none', uploadMessage: '',
    simTech: '', imported: false, dispatchedJisId: '', dispatchedJisName: '',
    taskState: '', taskProgress: 0,
    flow: { signed: false, arrived: false, started: false, completed: false },
    reportEnabled: false, reportMessage: '', reportDone: false, reportReply: '', reportPlatformResult: '',
    reportCustomerNotified: false, reportCsIntervene: false,
  }
}

function ownerOf(): Pick<PreviewRow, 'vehNo' | 'userName' | 'userPhone'> {
  if (!form.randomOwner) {
    return { vehNo: form.vehNo, userName: form.userName, userPhone: form.userPhone }
  }
  return {
    vehNo: randomPlate(form.platePrefix),
    userName: randomName(),
    userPhone: randomPhone(),
  }
}

/** 在地市范围内随机撒点，逆地理编码拿到真实地址 + 县区代码 */
async function pickRescuePoint(city: DistrictNode) {
  for (let attempt = 0; attempt < 4; attempt++) {
    const point = randomPointInCircle(city.center, form.spreadKm * 1000)
    const geo = await regeoPoint(point.lon, point.lat)
    await sleep(AMAP_GAP_MS)
    if (geo?.address && geo.adcode) return { point, geo }
  }
  throw new Error('救援地址生成失败：该范围逆地理编码无结果，可调小撒点半径后重试')
}

// 目的地按目标里程反推（驾车路径校正）的 pickDestination 已抽到 utils/amap.ts，与 H5 模拟共用

async function buildRow(city: DistrictNode): Promise<PreviewRow> {
  const row = { ...emptyRow(), ...ownerOf() }

  const rescue = await pickRescuePoint(city)
  row.rescueAddress = rescue.geo.address
  row.rescueCountyCode = rescue.geo.adcode
  row.rescueLon = rescue.point.lon
  row.rescueLat = rescue.point.lat

  if (form.withDest) {
    const jitter = ((Math.random() * 2 - 1) * form.mileageJitter) / 100
    const targetKm = Math.max(0.5, form.mileageKm * (1 + jitter))
    const dest = await pickDestination(rescue.point, targetKm)
    row.expdestAddress = dest.geo.address
    row.expdestCountyCode = dest.geo.adcode
    row.expdestLon = dest.point.lon
    row.expdestLat = dest.point.lat
    row.distanceKm = dest.km
  }

  return row
}

async function generatePreview() {
  const valid = await formRef.value?.validate().catch(() => false)
  if (!valid) return

  const city = selectedCity.value
  if (!city?.center.lon) {
    ElMessage.warning('地市数据未就绪，请重新选择地市')
    return
  }

  generating.value = true
  aborted.value = false
  progress.done = 0
  progress.total = form.count
  rows.value = []
  saveCond()

  let failed = 0
  try {
    for (let i = 0; i < form.count; i++) {
      if (aborted.value) break
      try {
        rows.value.push(await buildRow(city))
      } catch (e) {
        failed++
        const row = { ...emptyRow(), ...ownerOf() }
        row.status = 'fail'
        row.message = e instanceof Error ? e.message : String(e)
        rows.value.push(row)
      }
      progress.done = i + 1
    }
  } finally {
    generating.value = false
  }

  if (rows.value.length) {
    condCollapsed.value = true
    await nextTick()
    tableCardRef.value?.scrollIntoView({ behavior: 'smooth', block: 'start' })
  }

  if (aborted.value) ElMessage.warning(`已停止，生成 ${rows.value.length} 条`)
  else if (failed) ElMessage.warning(`生成完成，其中 ${failed} 条失败，可逐行「重新生成」`)
  else ElMessage.success(`已生成 ${rows.value.length} 条待发订单`)
}

async function regenerateRow(index: number) {
  const city = selectedCity.value
  if (!city?.center.lon) {
    ElMessage.warning('请先选择地市')
    return
  }
  generating.value = true
  progress.done = 0
  progress.total = 1
  try {
    rows.value[index] = await buildRow(city)
    progress.done = 1
  } catch (e) {
    const row = rows.value[index]
    row.status = 'fail'
    row.message = e instanceof Error ? e.message : String(e)
  } finally {
    generating.value = false
  }
}

// ── 发单 ─────────────────────────────────────────────────────────

/** 从建单返回中提取生成的订单号（caseId），兼容对象/字符串等形态 */
function extractCaseId(data: unknown): string {
  if (data == null) return ''
  if (typeof data === 'string' || typeof data === 'number') return String(data)
  if (typeof data === 'object') {
    const o = data as Record<string, unknown>
    const v = o.caseId ?? o.caseNo ?? o.orderNo ?? o.orderId ?? o.id
    return v == null ? '' : String(v)
  }
  return ''
}

function bodyOf(row: PreviewRow): CreateOrderRequest {
  return {
    caseFromOrgId: form.caseFromOrgId!,
    additionalOrderFlag: 0,
    rescueType: form.rescueType,
    rescueCategory: form.rescueCategory,
    isDragFloor: 0,
    ...(form.rescueType === 0 && { accidentNo: randomAccidentNo() }),
    userName: row.userName,
    userPhone: Number(row.userPhone),
    callInPhone: Number(row.userPhone),
    userType: '0',
    userVehInfoFromFlag: 1,
    ...(form.malfunctionDesc && { malfunctionDesc: form.malfunctionDesc }),
    ...(form.remark && { remark: form.remark }),
    rescueCountyCode: row.rescueCountyCode,
    rescueAddress: row.rescueAddress,
    rescueLon: row.rescueLon,
    rescueLat: row.rescueLat,
    ...(row.expdestAddress && {
      expdestCountyCode: row.expdestCountyCode,
      expdestAddress: row.expdestAddress,
      expdestLon: row.expdestLon,
      expdestLat: row.expdestLat,
    }),
    vehNo: row.vehNo,
    ...(form.carKindCode && { carKindCode: form.carKindCode }),
    seatCount: form.seatCount,
    ...(form.autoAssignToOrgId && { autoAssignToOrgId: form.autoAssignToOrgId }),
  }
}

async function submitAll() {
  if (!form.caseFromOrgId) {
    ElMessage.warning('请先填写来源机构ID')
    return
  }
  if (!autoToken.value) {
    ElMessage.warning('ESB Token 未获取，请点击「重新获取」')
    return
  }
  const targets = rows.value.filter(sendable)
  if (!targets.length) {
    ElMessage.warning('没有可提交的订单')
    return
  }

  submitting.value = true
  aborted.value = false
  progress.done = 0
  progress.total = targets.length

  let ok = 0
  let fail = 0
  try {
    for (const row of targets) {
      if (aborted.value) break
      row.status = 'sending'
      row.message = ''
      try {
        const data = await taskApi.createOrder(bodyOf(row), autoToken.value)
        row.caseId = extractCaseId(data)
        row.status = 'ok'
        row.message = row.caseId ? '' : '已提交，但返回中没有订单号'
        ok++
      } catch (e) {
        row.status = 'fail'
        row.message = e instanceof Error ? e.message : String(e)
        fail++
      }
      progress.done++
      if (form.sendIntervalMs > 0) await sleep(form.sendIntervalMs)
    }
  } finally {
    submitting.value = false
  }

  const tail = aborted.value ? '（已中止）' : ''
  if (fail) ElMessage.warning(`发单完成${tail}：成功 ${ok} 单，失败 ${fail} 单`)
  else ElMessage.success(`发单完成${tail}：成功 ${ok} 单`)
}

async function copyCaseIds() {
  const ids = rows.value.filter((r) => r.caseId).map((r) => r.caseId)
  if (!ids.length) return
  try {
    await navigator.clipboard.writeText(ids.join('\n'))
    ElMessage.success(`已复制 ${ids.length} 个订单号`)
  } catch {
    ElMessage.error('复制失败，请手动选择复制')
  }
}

// ── 导入已有订单：直接按订单号拉回详情，加进待发列表参与模拟 ──────────

const importCaseIds = ref('')
const importing = ref(false)

function rowFromOrder(detail: OrderDetail, caseId: string): PreviewRow {
  const row = emptyRow()
  row.imported = true
  row.status = 'ok'
  row.caseId = String(detail.caseId || caseId)
  row.vehNo = detail.vehNo ?? ''
  row.userName = detail.userName ?? ''
  row.userPhone = detail.userPhone ?? ''
  row.rescueAddress = detail.rescueAddress ?? ''
  row.rescueLon = detail.rescueLon ?? ''
  row.rescueLat = detail.rescueLat ?? ''
  row.expdestAddress = detail.destAddress ?? ''
  row.expdestLon = detail.destLon ?? ''
  row.expdestLat = detail.destLat ?? ''
  // 没有救援坐标就真的没法规划路线；只缺目的地的单模拟时会就近随机一个终点
  const note = !row.rescueLon || !row.rescueLat
    ? '（无救援坐标，不能模拟）'
    : detail.destAddress
      ? ''
      : '（无目的地，模拟时随机终点）'
  row.message = `${detail.caseStatusName ?? ''}${note}`.trim()
  return row
}

/** 读这单在平台上已派的技师（未派或查不到就留空） */
async function fetchDispatchedTech(caseId: string): Promise<{ jisId: string; jisName: string }> {
  try {
    const res = await taskApi.queryTaskListByCaseId(caseId, autoToken.value || undefined)
    const raw = res as Record<string, unknown>
    const list = Array.isArray(res) ? res : (raw?.list ?? raw?.records ?? raw?.data ?? [])
    const first = Array.isArray(list) && list.length ? (list[0] as Record<string, unknown>) : null
    return {
      jisId: first?.dispatchJisId == null ? '' : String(first.dispatchJisId),
      jisName: first?.dispatchJisName == null ? '' : String(first.dispatchJisName),
    }
  } catch {
    return { jisId: '', jisName: '' }
  }
}

async function importOrders() {
  const ids = Array.from(
    new Set(importCaseIds.value.split(/[\s,，;；]+/).map((v) => v.trim()).filter(Boolean)),
  )
  if (!ids.length) {
    ElMessage.warning('请输入订单号')
    return
  }

  importing.value = true
  const added: string[] = []
  const skipped: string[] = []
  const failed: string[] = []
  try {
    for (const caseId of ids) {
      if (rows.value.some((r) => r.caseId === caseId)) {
        skipped.push(caseId)
        continue
      }
      try {
        const row = rowFromOrder(await taskApi.queryOrder(caseId), caseId)
        const dispatched = await fetchDispatchedTech(caseId)
        row.dispatchedJisId = dispatched.jisId
        row.dispatchedJisName = dispatched.jisName
        if (dispatched.jisId) {
          row.message = `${row.message}｜已派技师：${dispatched.jisName || dispatched.jisId}`
        }
        rows.value.push(row)
        added.push(caseId)
      } catch {
        failed.push(caseId)
      }
    }
  } finally {
    importing.value = false
  }

  if (added.length) importCaseIds.value = failed.join(',')
  const parts = [`已添加 ${added.length} 单`]
  if (skipped.length) parts.push(`${skipped.length} 单已在列表中`)
  if (failed.length) parts.push(`${failed.length} 单查询失败：${failed.join('、')}`)
  const text = parts.join('，')
  if (failed.length) ElMessage.warning(text)
  else ElMessage.success(text)
}

// ── 任务模拟（勾选若干单，依次跑完派单→调度→启动 GPS 模拟） ─────────

const tableRef = ref<TableInstance>()
const selectedRows = ref<PreviewRow[]>([])
const simDialogVisible = ref(false)

function loadTaskFormConfig(): Record<string, unknown> {
  try {
    return JSON.parse(localStorage.getItem(TASK_FORM_KEY) || '{}')
  } catch {
    return {}
  }
}
const taskCfg = loadTaskFormConfig()

/** 调用身份：坐席 token、某位技师的 App token，或多技师轮转 */
type TokenSource = 'auto' | 'hu' | 'chen' | 'rotate'
type TechKey = 'hu' | 'chen'

interface Tech {
  key: TechKey
  label: string
  token: string
  jisId: string
  jisName: string
}

const TECH_OPTIONS: Array<{ key: TechKey; label: string }> = [
  { key: 'hu', label: '胡伟技师' },
  { key: 'chen', label: '陈123456技师' },
]

const techs = reactive<Record<string, Tech>>({})
const techLoading = ref(false)
/** 每次切换令牌来源 +1；登录是异步的，只采用最后一次切换的结果，避免旧请求覆盖新选择 */
let techSeq = 0

/** 当前可用于跑技师流程的身份；外部平台限制一位技师同时只能有一个执行中任务 */
const activeTechs = computed<Tech[]>(() => {
  if (sim.tokenSource === 'auto') return []
  if (sim.tokenSource === 'rotate') {
    return TECH_OPTIONS.map((t) => techs[t.key]).filter(Boolean)
  }
  return techs[sim.tokenSource] ? [techs[sim.tokenSource]] : []
})

const sim = reactive({
  tokenSource: 'auto' as TokenSource,
  rescueOrgId: String(taskCfg.rescueOrgId ?? ''),
  /** 调度时报给平台的实际救援项目：'' = 用订单自己的，不改动 */
  dispatchCategory: '' as number | '',
  jisId: String(taskCfg.jisId ?? ''),
  jisName: String(taskCfg.jisName ?? ''),
  vehId: String(taskCfg.vehId ?? ''),
  companyName: String(taskCfg.companyName ?? ''),
  estArrDur: Number(taskCfg.estArrDur ?? 20),
  speed: 60,
  interval: 30,
  randomDestKm: 5,
  gapMs: 1000,
  autoTechnicianFlow: true,
  uploadPhotos: true,
  /** 模拟报备：类型路径（[一级] 或 [一级, 二级]，空 = 全部）、指定场景（'' = 自动匹配）、触发阶段等 */
  reportEnabled: false,
  reportCategoryPath: [] as number[],
  reportSceneId: '' as number | '',
  reportRandom: false,
  reportTrigger: 'signed',
  reportRemark: '',
  /** 预约时间类：yyyy-MM-dd HH:mm:ss，空 = 随机 */
  reportBookTime: '',
  /** 补贴类：预估里程 / 补贴子类型 / 金额，空 = 随机 */
  reportMile: undefined as number | undefined,
  reportSubType: '' as number | '',
  reportAmount: undefined as number | undefined,
  reportSyncPlatform: true,
})

// ── 报备场景配置（给对话框的类型 / 场景下拉） ────────────────────

const reportCategories = ref<ReportCategory[]>([])
const reportScenes = ref<ReportScene[]>([])
const reportConfigLoading = ref(false)

async function loadReportConfig() {
  if (reportCategories.value.length) return
  reportConfigLoading.value = true
  try {
    const cfg = await reportApi.config()
    reportCategories.value = cfg.categories
    reportScenes.value = cfg.scenes
  } catch {
    // 配置拉不到时对话框里只是没得选，开关仍可关
  } finally {
    reportConfigLoading.value = false
  }
}

/**
 * 报备类型 / 场景的候选**以平台为准**：拉 listCategoryByCompanyIdForApp（平台按客户 + 服务类型
 * 算好哪些配置对这批单生效），再按名字映射回本地场景——本地那条才是模拟报备真正跑的规则，
 * 所以平台上有、本地没有同名的只列出来置灰，不给选。
 */
const platformTree = ref<PlatformCategoryNode[]>([])
const platformTreeLoading = ref(false)
const platformTreeKey = ref('')
const platformTreeError = ref('')
/** 补贴子类型候选，随分类树一起回传（AllowanceSubType） */
const platformSubTypes = ref<Array<{ key: number; value: string }>>([])

/** 取哪个客户 / 服务类型的配置：用页面上的生成条件 */
const reportOrgId = computed(() => form.caseFromOrgId)
const reportRescueType = computed(() => form.rescueType)

async function loadPlatformReportTree(force = false) {
  const companyId = reportOrgId.value
  if (!companyId) {
    platformTree.value = []
    platformTreeKey.value = ''
    platformTreeError.value = '先填「来源机构ID」，平台按它算哪些报备配置适用'
    return
  }
  const key = companyId + ':' + reportRescueType.value
  if (!force && platformTreeKey.value === key) return
  platformTreeLoading.value = true
  platformTreeError.value = ''
  try {
    const res = await reportCfgApi.appCategories(companyId, reportRescueType.value)
    platformTree.value = res.list ?? []
    platformSubTypes.value = res.AllowanceSubType ?? []
    platformTreeKey.value = key
    if (!platformTree.value.length) platformTreeError.value = '平台上没有适用于该客户 / 服务类型的报备配置'
  } catch {
    platformTree.value = []
    platformTreeKey.value = ''
    platformTreeError.value = '平台报备配置拉取失败'
  } finally {
    platformTreeLoading.value = false
  }
}

/** 平台分类 = 本地一级（平台没有二级这层） */
function localL1(name: string) {
  return reportCategories.value.find((c) => !c.parentId && c.name === name)
}
/** 平台场景 → 本地场景：先在同名一级下面（跨它的各个二级）找，再退回只按场景名对 */
function localSceneOf(catName: string, sceneName: string) {
  const l1 = localL1(catName)
  const l2Ids = new Set(reportCategories.value.filter((c) => l1 && c.parentId === l1.id).map((c) => c.id))
  return (
    reportScenes.value.find((s) => s.name === sceneName && l2Ids.has(s.categoryId)) ??
    reportScenes.value.find((s) => s.name === sceneName)
  )
}

/** 报备类型（平台分类）：值是**本地**一级编号，本地没有同名的置灰 */
const reportCategoryOptions = computed(() =>
  platformTree.value.map((cat) => {
    const mine = localL1(cat.categoryName)
    return {
      value: mine?.id ?? -1,
      label: cat.categoryName + (mine ? '' : '（本地无同名类型）'),
      disabled: !mine,
    }
  }),
)

interface ReportSceneOption {
  id: number
  label: string
  disabled: boolean
  /** 平台分支的录入类型 typeInCategory：-1 文本说明 / 0 预约时间 / >0 补贴类 */
  inputType: number
}

/** 选中类型范围内的平台场景；没选类型 = 全部。标签上带平台的录入类型 */
const reportSceneOptions = computed<ReportSceneOption[]>(() => {
  const path = sim.reportCategoryPath
  const out: ReportSceneOption[] = []
  for (const cat of platformTree.value) {
    if (path.length >= 1 && localL1(cat.categoryName)?.id !== path[0]) continue
    for (const scene of cat.children ?? []) {
      const mine = localSceneOf(cat.categoryName, scene.categoryName)
      const branch = (scene.detailList ?? [])[0]
      const kind = branch?.typeInCategoryDesc ? '（' + branch.typeInCategoryDesc + '）' : ''
      out.push({
        id: mine?.id ?? -1,
        label: scene.categoryName + kind + (mine && mine.enabled ? '' : mine ? '（本地已停用）' : '（本地无同名场景）'),
        disabled: !mine || !mine.enabled,
        inputType: Number(branch?.typeInCategory ?? -1),
      })
    }
  }
  return out
})

/**
 * 选中场景的录入类型（以平台分支的 typeInCategory 为准，提交平台时也按它组装入参）；
 * 自动匹配时每单命中的场景不同，返回 null，只给一个说明文字框
 */
const reportInputKind = computed<'text' | 'book' | 'subsidy' | null>(() => {
  if (sim.reportSceneId === '') return null
  const opt = reportSceneOptions.value.find((o) => o.id === sim.reportSceneId)
  if (!opt) return null
  if (opt.inputType === 0) return 'book'
  return opt.inputType > 0 ? 'subsidy' : 'text'
})

/** 按录入类型取录入值：预约时间 / 补贴金额进 reportInputValue，补贴另带子类型和里程 */
function reportInputParamsOf() {
  switch (reportInputKind.value) {
    case 'book':
      return { reportInputValue: sim.reportBookTime || undefined }
    case 'subsidy':
      return {
        reportInputValue: sim.reportAmount ? String(sim.reportAmount) : undefined,
        reportSubType: sim.reportSubType === '' ? undefined : sim.reportSubType,
        reportMile: sim.reportMile || undefined,
      }
    default:
      return {}
  }
}

/** 传给后端的报备参数；没开就一个都不带 */
function reportParamsOf() {
  if (!sim.reportEnabled) return {}
  const path = sim.reportCategoryPath
  return {
    ...reportInputParamsOf(),
    reportEnabled: true,
    reportSceneId: sim.reportSceneId === '' ? undefined : sim.reportSceneId,
    reportCategoryId: sim.reportSceneId === '' && path.length ? path[path.length - 1] : undefined,
    reportRandom: sim.reportRandom,
    reportTrigger: sim.autoTechnicianFlow ? sim.reportTrigger : 'start',
    reportRemark: sim.reportRemark || undefined,
    reportSyncPlatform: sim.reportSyncPlatform,
  }
}

function saveSim() {
  localStorage.setItem(SIM_KEY, JSON.stringify(sim))
}

function loadSim() {
  try {
    const raw = localStorage.getItem(SIM_KEY)
    if (!raw) return
    const saved = JSON.parse(raw) as Record<string, unknown>
    // 同步到平台是「真往平台写记录」的开关，不沿用上次的选择：
    // 上次关掉后每次打开都是关的，很容易以为在报备、其实平台上什么都没有
    delete saved.reportSyncPlatform
    // 上次选的预约时间多半已经过去了，过去的就不沿用
    if (typeof saved.reportBookTime === 'string' && new Date(saved.reportBookTime.replace(' ', 'T')).getTime() < Date.now()) {
      delete saved.reportBookTime
    }
    Object.assign(sim, saved)
  } catch {}
}

/**
 * 只有发单成功、带救援坐标（路线起点）、尚未启动模拟的行可以勾选。
 * 没有目的地不再拦着——模拟时 ensureDestination 会就近随机一个终点。
 */
function canSimulate(row: PreviewRow): boolean {
  return (
    row.status === 'ok' &&
    !!row.caseId &&
    !!row.rescueLon &&
    !!row.rescueLat &&
    row.simStatus !== 'running'
  )
}

// ── 多任务预派单（勾选已建好的单，交给 PreDispatchDialog 录各公司的调度时间 / 技师） ──

const preDialogVisible = ref(false)
const preOrders = ref<Array<{ caseId: string; vehNo: string }>>([])
/** caseId → 各公司最近一次的预派单结果 */
const preResults = reactive<Record<string, PreDispatchEntry[]>>({})

function canPreDispatch(row: PreviewRow): boolean {
  return row.status === 'ok' && !!row.caseId
}

function openPreDialog() {
  const targets = selectedRows.value.filter(canPreDispatch)
  if (!targets.length) {
    ElMessage.warning('请先勾选已发单成功的订单')
    return
  }
  preOrders.value = targets.map((r) => ({ caseId: r.caseId, vehNo: r.vehNo }))
  preDialogVisible.value = true
}

function onPreResult(entry: PreDispatchEntry) {
  const list = (preResults[entry.caseId] ||= [])
  const i = list.findIndex((e) => e.orgId === entry.orgId)
  if (i >= 0) list.splice(i, 1, entry)
  else list.push(entry)
}

function openSimDialog() {
  if (!selectedRows.value.filter(canSimulate).length) {
    ElMessage.warning('请先勾选已发单成功的订单')
    return
  }
  simDialogVisible.value = true
  loadReportConfig().then(() => loadPlatformReportTree())
  if (sim.tokenSource !== 'auto' && !activeTechs.value.length) onTokenSourceChange()
}

async function loginTech(key: TechKey): Promise<Tech> {
  const res = await taskApi.appLogin(key)
  const user = res.user as Record<string, unknown> | undefined
  return {
    key,
    label: TECH_OPTIONS.find((t) => t.key === key)?.label ?? key,
    token: res.token,
    jisId: String(user?.acctId ?? ''),
    jisName: String(user?.realName ?? ''),
  }
}

/**
 * 切换令牌来源。选技师时取其 App token，并用登录返回的 acctId/realName 覆盖技师ID与姓名——
 * 外部平台要求签收人与派单技师一致，两者必须同源。轮转模式下每单各自带一位技师。
 */
async function onTokenSourceChange() {
  const seq = ++techSeq
  const source = sim.tokenSource
  Object.keys(techs).forEach((k) => delete techs[k])
  if (source === 'auto') {
    techLoading.value = false
    return
  }

  const keys: TechKey[] =
    source === 'rotate' ? TECH_OPTIONS.map((t) => t.key) : [source]

  techLoading.value = true
  try {
    const fetched: Tech[] = []
    for (const key of keys) fetched.push(await loginTech(key))
    if (seq !== techSeq) return // 期间又切换过，丢弃这次结果
    fetched.forEach((t) => { techs[t.key] = t })
    if (source !== 'rotate') {
      const tech = techs[source]
      if (tech.jisId) sim.jisId = tech.jisId
      if (tech.jisName) sim.jisName = tech.jisName
      ElMessage.success(`技师 Token 已获取，技师ID/姓名已同步为 ${tech.jisName || tech.jisId}`)
    } else {
      ElMessage.success(`已获取 ${activeTechs.value.length} 位技师的 Token，将按单轮流分配`)
    }
  } catch {
    if (seq !== techSeq) return
    Object.keys(techs).forEach((k) => delete techs[k])
    ElMessage.error('技师 Token 获取失败')
  } finally {
    if (seq === techSeq) techLoading.value = false
  }
}

/** 按订单号查任务列表，取外部任务号（workId） */
async function fetchWorkId(caseId: string, token?: string): Promise<string> {
  const res = await taskApi.queryTaskListByCaseId(caseId, token)
  const raw = res as Record<string, unknown>
  const list = Array.isArray(res) ? res : (raw?.list ?? raw?.records ?? raw?.data ?? [])
  const first = Array.isArray(list) && list.length ? (list[0] as Record<string, unknown>) : null
  if (!first) return ''
  const workId = first.rescueTaskId ?? first.taskId ?? first.workId ?? first.id
  return workId == null ? '' : String(workId)
}

/** 建单后外部平台可能还没落库，查订单失败时重试一次 */
async function queryOrderWithRetry(caseId: string) {
  try {
    return await taskApi.queryOrder(caseId)
  } catch {
    await sleep(2000)
    return await taskApi.queryOrder(caseId)
  }
}

/**
 * 保证这一行有个能规划路线的终点。搭电、换胎等非拖吊项目的单在平台上就没有目的地，
 * 这里按「随机终点里程」从救援点随机一个（同样走驾车路径规划校正），只用来产出 GPS
 * 轨迹——不回传平台，那单在平台上依旧是无目的地的。
 */
async function ensureDestination(row: PreviewRow, origin: { lon: string; lat: string }) {
  if (row.expdestLon && row.expdestLat) return
  try {
    const dest = await pickDestination(origin, Math.max(0.5, sim.randomDestKm))
    row.expdestAddress = dest.geo.address
    row.expdestCountyCode = dest.geo.adcode
    row.expdestLon = dest.point.lon
    row.expdestLat = dest.point.lat
    row.distanceKm = dest.km
    row.destSimulated = true
  } catch (e) {
    throw new Error(`该单无目的地，随机终点生成失败：${e instanceof Error ? e.message : String(e)}`)
  }
}

/**
 * 调度带的「实际救援项目」。平台按这个值覆盖订单的救援项目，所以默认回填这单自己的
 * （不能拿页面的生成条件——导入单、改过条件的单都会对不上）；只有在对话框里显式选了
 * 某个项目时才按那个报，也就是有意改单。
 */
function dispatchCategoryOf(detail: OrderDetail): number {
  if (sim.dispatchCategory !== '') return sim.dispatchCategory
  return detail.rescueCategory ?? form.rescueCategory
}

async function simulateRow(row: PreviewRow, tech: Tech | null) {
  row.simStatus = 'preparing'
  row.simMessage = ''
  row.simTech = tech ? tech.jisName || tech.jisId : '坐席'
  // 派单、调度是坐席动作，用坐席 token；任务里存的 token 供技师流程和 GPS 上报用
  const token = autoToken.value || undefined
  // 一位技师同时只能有一个执行中任务，所以派给谁、用谁的身份签收，都取本单分到的这位
  const jisId = tech?.jisId || sim.jisId
  const jisName = tech?.jisName || sim.jisName
  const taskToken = tech?.token || autoToken.value

  // 没有目的地的单先就近随机一个终点。放在派单/调度之前：生成不出来就整单失败，
  // 不会把订单留在「已调度」上进退不得
  const origin = { lon: row.rescueLon, lat: row.rescueLat }
  await ensureDestination(row, origin)

  // 1. 查订单拿当前状态
  const detail = await queryOrderWithRetry(row.caseId)
  const status = Number(detail.caseStatus)

  // 2. 按状态补齐流程：<10 未派单先派给救援公司；10 已派单、20 供应商已签收都还要调度技师
  //    （<22 供应商已调度）。只认 <=10 时，停在 20 的单会跳过调度，之后 jis* 全报「错误的操作流程」
  if (!Number.isNaN(status) && status < 10) {
    if (!sim.rescueOrgId) throw new Error('订单未派单，但没有填救援机构ID')
    await taskApi.agentAssign(row.caseId, Number(sim.rescueOrgId), token)
  }
  if (!Number.isNaN(status) && status < 22) {
    await taskApi.dispatch(row.caseId, {
      rescueJsId: jisId,
      rescueVehId: sim.vehId ? Number(sim.vehId) : undefined,
      realRescueCategory: String(dispatchCategoryOf(detail)),
      dataTransMethod: 0,
      projectUnit: '',
      estArrDur: sim.estArrDur,
      carOwnerObjection: 0,
    }, token)
  }

  // 3. 取外部任务号（自动技师流程依赖它）
  let workId = ''
  try {
    workId = await fetchWorkId(row.caseId, token)
  } catch {
    // 拿不到任务号不阻塞启动，只是自动技师流程会跳过
  }

  // 4. 规划路线并按速度/间隔重采样
  const destination = { lon: row.expdestLon, lat: row.expdestLat }
  const route = await planDrivingRoute(origin, destination)
  const points = resampleRoute(route.points, (sim.speed / 3.6) * sim.interval)
  if (!points.length) throw new Error('路线采样点为空，请调低速度或间隔')

  // 5. 启动 GPS 模拟
  const autoFlow = sim.autoTechnicianFlow && !!workId
  const photosArmed = sim.uploadPhotos && autoFlow
  const result = await taskApi.start({
    caseId: row.caseId,
    origin: { address: row.rescueAddress, ...origin },
    destination: { address: row.expdestAddress, ...destination },
    speed: sim.speed,
    interval: sim.interval,
    routePoints: points,
    workId: workId || undefined,
    jisId: jisId || undefined,
    jisName: jisName || undefined,
    vehId: sim.vehId || undefined,
    vehNo: row.vehNo || undefined,
    companyName: sim.companyName || undefined,
    companyId: detail.caseFromOrgId ?? form.caseFromOrgId,
    esbToken: taskToken || undefined,
    autoTechnicianFlow: autoFlow,
    // 照片挂在技师到达 / 开始上，没有自动技师流程（或没取到任务号）就不会传
    uploadPhotos: photosArmed,
    rescueType: detail.rescueType,
    rescueCategoryName: detail.rescueCategoryName,
    ...reportParamsOf(),
  })

  row.simTaskId = result.taskId
  row.simStatus = 'running'
  // 报备场景在启动时就定下来了，轮询第一拍前先把状态拉一次，好让行上立刻显示命中的场景
  row.reportEnabled = false
  row.reportMessage = ''
  row.reportDone = false
  row.reportReply = ''
  row.reportPlatformResult = ''
  row.reportCustomerNotified = false
  row.reportCsIntervene = false

  // 照片由后端在到达 / 开始后分段上传，这里只标记该单挂了这个开关
  row.uploadStatus = photosArmed ? 'armed' : 'none'
  row.uploadMessage = ''
}

async function simulateSelected() {
  const targets = selectedRows.value.filter(canSimulate)
  if (!targets.length) {
    ElMessage.warning('没有可模拟的订单')
    return
  }
  // 选了技师（含轮转）时技师ID由登录返回带出，只有走坐席身份才需要手填
  if (!activeTechs.value.length && !sim.jisId) {
    ElMessage.warning('请填写技师ID，或把「令牌来源」选成技师 / 轮转')
    return
  }
  if (!autoToken.value) {
    ElMessage.warning('ESB Token 未获取，请点击「重新获取」')
    return
  }
  if (sim.reportEnabled && reportInputKind.value === 'book' && sim.reportBookTime
      && new Date(sim.reportBookTime.replace(' ', 'T')).getTime() < Date.now()) {
    ElMessage.warning('预约时间已经过去了，请重新选择（或清空让它随机）')
    return
  }
  const techList = activeTechs.value
  if (sim.autoTechnicianFlow) {
    if (!techList.length) {
      ElMessage.warning('自动技师流程需要技师 App token，请把「令牌来源」选成技师或轮转')
      return
    }
    // 已经派过技师的单（导入的已有订单）只能用那位技师签收，取不到 token 就别开跑
    const unmatched = targets.filter(
      (r) => r.dispatchedJisId && !techList.some((t) => t.jisId === r.dispatchedJisId),
    )
    if (unmatched.length) {
      const detail = unmatched
        .map((r) => `${r.caseId} 已派给 ${r.dispatchedJisName || r.dispatchedJisId}`)
        .join('；')
      ElMessage.warning(`${detail}，请把「令牌来源」切到这位技师（或选轮转把他包含进来）`)
      return
    }
  } else if (sim.tokenSource !== 'auto' && !techList.length) {
    ElMessage.warning('技师 Token 未获取，请重新选择令牌来源')
    return
  }

  saveSim()
  simDialogVisible.value = false
  simulating.value = true
  aborted.value = false
  progress.done = 0
  progress.total = targets.length

  const waves = planWaves(targets, techList)

  let ok = 0
  let fail = 0
  try {
    for (const [waveIndex, wave] of waves.entries()) {
      if (aborted.value) break

      for (const { row, tech } of wave) {
        if (aborted.value) break
        try {
          await simulateRow(row, tech)
          ok++
        } catch (e) {
          row.simStatus = 'failed'
          row.simMessage = e instanceof Error ? e.message : String(e)
          fail++
        }
        progress.done++
        if (sim.gapMs > 0) await sleep(sim.gapMs)
      }

      startSimPolling()
      // 还有后续批次时，等这一批跑完（技师才会空出来）
      if (waveIndex < waves.length - 1 && !aborted.value) {
        const remaining = waves.slice(waveIndex + 1).reduce((n, w) => n + w.length, 0)
        await waitForWave(wave.map((item) => item.row), remaining)
      }
    }
  } finally {
    queueHint.value = ''
    simulating.value = false
    tableRef.value?.clearSelection()
  }

  if (ok) startSimPolling()

  const tail = aborted.value ? '（已中止）' : ''
  if (fail) ElMessage.warning(`模拟启动完成${tail}：成功 ${ok} 单，失败 ${fail} 单`)
  else ElMessage.success(`已启动 ${ok} 个模拟任务${tail}，可在「任务管理」查看进度`)
}

interface WaveItem {
  row: PreviewRow
  tech: Tech | null
}

/**
 * 把待模拟的单排成批：一位技师同时只能有一个执行中的任务，所以同一批里一位技师最多一单；
 * 已经派过技师的单（导入的已有订单）必须用那位技师，其余按轮转顺序补位。
 */
function planWaves(targets: PreviewRow[], techList: Tech[]): WaveItem[][] {
  if (!sim.autoTechnicianFlow || !techList.length) {
    return [targets.map((row) => ({ row, tech: techList[0] ?? null }))]
  }

  const waves: WaveItem[][] = []
  const pending = [...targets]

  while (pending.length) {
    const used = new Set<string>()
    const wave: WaveItem[] = []

    for (let i = 0; i < pending.length && used.size < techList.length; ) {
      const row = pending[i]
      const tech = row.dispatchedJisId
        ? techList.find((t) => t.jisId === row.dispatchedJisId)
        : techList.find((t) => !used.has(t.jisId))
      if (!tech || used.has(tech.jisId)) {
        i++ // 这位技师本批已占用，留到下一批
        continue
      }
      used.add(tech.jisId)
      wave.push({ row, tech })
      pending.splice(i, 1)
    }

    if (!wave.length) break // 兜底，避免排不下时死循环
    waves.push(wave)
  }
  return waves
}

/** 排队等待时给用户的进度提示 */
const queueHint = ref('')

/** 一批最长等多久（兜底，避免某单卡死后永远排下去） */
const WAVE_TIMEOUT_MS = 60 * 60 * 1000

/** 等这一批的任务都不再运行——任务跑完 100% 时技师流程也走完了，技师随之空出来 */
async function waitForWave(wave: PreviewRow[], remaining: number) {
  const deadline = Date.now() + WAVE_TIMEOUT_MS
  while (Date.now() < deadline) {
    if (aborted.value) return
    const pending = wave.filter(
      (r) =>
        r.simStatus === 'running' &&
        (r.taskState === '' || r.taskState === 'running' || r.taskState === 'paused'),
    )
    if (!pending.length) {
      queueHint.value = ''
      return
    }
    const progressText = pending.map((r) => `${r.caseId} ${r.taskProgress}%`).join('、')
    queueHint.value = `等待 ${progressText} 跑完，还有 ${remaining} 单排队中…`
    await sleep(5000)
  }
  queueHint.value = ''
  ElMessage.warning('等待上一批超时，继续启动后续订单')
}

// ── 轮询已启动任务的进度与技师流程节点 ────────────────────────────
// 技师流程是后端按路线进度异步触发的，失败只写日志；这里轮询回来显示，免得要翻日志才知道哪单没走通。

let simPollTimer: number | undefined

function stopSimPolling() {
  if (simPollTimer !== undefined) {
    window.clearInterval(simPollTimer)
    simPollTimer = undefined
  }
}

function startSimPolling() {
  if (simPollTimer === undefined) {
    simPollTimer = window.setInterval(pollSimStatus, 5000)
    pollSimStatus()
  }
}

async function pollSimStatus() {
  const tracked = rows.value.filter((r) => r.simTaskId)
  if (!tracked.length) {
    stopSimPolling()
    return
  }
  try {
    const all = await taskApi.getAllStatus()
    const byCase = new Map(all.map((t) => [t.caseId, t]))
    let stillRunning = false
    for (const row of tracked) {
      const status = byCase.get(row.caseId)
      if (!status) continue
      row.taskState = status.state
      row.taskProgress = status.progress
      row.flow = {
        signed: !!status.signed,
        arrived: !!status.arrived,
        started: !!status.started,
        completed: !!status.completed,
      }
      if (status.photoMessage) row.uploadMessage = status.photoMessage
      row.reportEnabled = !!status.reportEnabled
      row.reportMessage = status.reportMessage ?? ''
      row.reportDone = !!status.reportDone
      row.reportReply = status.reportReply ?? ''
      row.reportPlatformResult = status.reportPlatformResult ?? ''
      row.reportCustomerNotified = !!status.reportCustomerNotified
      row.reportCsIntervene = !!status.reportCsIntervene
      if (status.state === 'running' || status.state === 'paused') stillRunning = true
    }
    if (!stillRunning) stopSimPolling()
  } catch {
    // 轮询失败不打扰，下一拍再试
  }
}

function simTagType(status: SimStatus) {
  if (status === 'running') return 'success'
  if (status === 'failed') return 'danger'
  if (status === 'preparing') return 'warning'
  return 'info'
}

function taskStateText(state: TaskState | '') {
  return { idle: '待运行', running: '运行中', paused: '已暂停', stopped: '已停止', completed: '已跑完', '': '' }[state]
}

function uploadText(status: UploadStatus) {
  return status === 'armed' ? '过程中传照片' : ''
}

function simText(status: SimStatus) {
  return { none: '未模拟', preparing: '准备中', running: '模拟中', failed: '启动失败' }[status]
}

// ── 统计 / 杂项 ──────────────────────────────────────────────────

/** 可提交：已生成出地址、且尚未提交成功（失败的可重发） */
function sendable(row: PreviewRow): boolean {
  return !!row.rescueAddress && (row.status === 'pending' || row.status === 'fail')
}

const stat = computed(() => {
  const list = rows.value
  return {
    pending: list.filter((r) => r.status === 'pending').length,
    ok: list.filter((r) => r.status === 'ok').length,
    fail: list.filter((r) => r.status === 'fail').length,
    sendable: list.filter(sendable).length,
    simulating: list.filter((r) => r.simStatus === 'running' || r.simStatus === 'preparing').length,
  }
})

const progressPercent = computed(() =>
  progress.total ? Math.round((progress.done / progress.total) * 100) : 0,
)

const simTab = ref<'dispatch' | 'route' | 'report'>('dispatch')
const detailRow = ref<PreviewRow | null>(null)
const detailDrawerOpen = computed({
  get: () => !!detailRow.value,
  set: (v: boolean) => { if (!v) detailRow.value = null },
})
const mcSeed = ref(0)
const waveEstimate = computed(() => {
  void mcSeed.value
  const distancesKm = selectedRows.value.map((r) => (r.distanceKm > 0 ? r.distanceKm : sim.randomDestKm || 5))
  const techCount = sim.autoTechnicianFlow ? Math.max(1, activeTechs.value.length || 1) : Math.max(1, selectedRows.value.length)
  return estimateBatchWavesMonteCarlo({
    distancesKm,
    techCount,
    speedKmh: sim.speed || 60,
    intervalSec: sim.interval || 30,
    gapMs: sim.gapMs || 0,
    autoTechnicianFlow: sim.autoTechnicianFlow,
    uploadPhotos: sim.uploadPhotos,
    trials: 1000,
  })
})

function formatEstSec(sec: number): string {
  if (sec <= 0) return '0秒'
  if (sec < 60) return `${sec}秒`
  const h = Math.floor(sec / 3600)
  const m = Math.floor((sec % 3600) / 60)
  const s = sec % 60
  if (h > 0) return m > 0 ? `${h}时${m}分` : `${h}小时`
  return s > 0 ? `${m}分${s}秒` : `${m}分`
}

function statusType(status: RowStatus) {
  if (status === 'ok') return 'success'
  if (status === 'fail') return 'danger'
  if (status === 'sending') return 'warning'
  return 'info'
}

function statusText(status: RowStatus) {
  return { pending: '待发', sending: '发送中', ok: '成功', fail: '失败' }[status]
}

function resetAll() {
  rows.value = []
  progress.done = 0
  progress.total = 0
  ElMessage.success('已清空预览，条件保留')
}

function saveCond() {
  localStorage.setItem(COND_KEY, JSON.stringify(form))
}

function loadCond() {
  try {
    const raw = localStorage.getItem(COND_KEY)
    if (!raw) return
    const saved = JSON.parse(raw) as Partial<typeof form>
    // 地市依赖懒加载出来的行政区缓存，刷新后无法直接还原，需重新选择
    delete saved.cityPath
    Object.assign(form, saved)
  } catch {}
}

onUnmounted(stopSimPolling)

onMounted(async () => {
  loadCond()
  loadSim()
  await nextTick()
  condReady.value = true
  if (!autoToken.value) fetchToken()
})
</script>

<style scoped>
.mo { display: flex; flex-direction: column; gap: 16px; height: 100%; overflow: auto; }
.mo-head { display: flex; align-items: flex-end; justify-content: space-between; gap: 12px; }
.mo-title { font-size: 20px; font-weight: 800; color: var(--rc-text); margin-top: 4px; }
.mo-head-right { display: flex; align-items: center; gap: 8px; }

.mo-cond { padding: 18px 20px; }
.mo-cond-head { display: flex; align-items: center; justify-content: space-between; margin-bottom: 14px; }
.mo-cond :deep(.el-form-item) { margin-bottom: 14px; }
.mo-hint { margin-left: 10px; font-size: 12px; color: var(--rc-text-3); }

.mo-table-card { flex: 1; min-height: 0; display: flex; flex-direction: column; overflow: hidden; }
.mo-table-head {
  display: flex; align-items: center; justify-content: space-between; gap: 12px;
  padding: 14px 18px; border-bottom: 1px solid var(--rc-border);
}
.mo-table-actions { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.mo-table-card :deep(.el-table) { flex: 1; }
.mo-sub { font-size: 11px; color: var(--rc-text-3); }
.mo-flow { display: flex; gap: 2px; margin-top: 3px; }
.mo-step {
  font-size: 10px; line-height: 1.7; padding: 0 3px; border-radius: 3px;
  white-space: nowrap;
  color: var(--rc-text-3); background: var(--rc-surface-3); border: 1px solid var(--rc-border);
}
.mo-step--on {
  color: var(--rc-success); background: var(--rc-success-soft); border-color: var(--rc-success);
}
.mo-sim-alert { margin-bottom: 12px; }
.mo-report { display: flex; align-items: center; gap: 4px; margin-top: 3px; }
.mo-report .mo-sub { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; max-width: 220px; }
.mo-queue-hint {
  display: flex; align-items: center; gap: 6px; margin-top: 8px;
  font-size: 12px; color: var(--rc-text-2);
}
.mo-sim-tip {
  font-size: 13px; line-height: 1.7; color: var(--rc-text-2);
  background: var(--rc-surface-2); border: 1px solid var(--rc-border);
  border-radius: var(--rc-radius-sm); padding: 10px 12px; margin-bottom: 16px;
}
.mo-cell-row { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }
.mo-err-line { color: var(--rc-danger); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; max-width: 220px; }
.mo-drawer-kv { margin: 0; }
.mo-mc-box {
  background: var(--rc-surface-2);
  border: 1px solid color-mix(in srgb, var(--rc-cyan, var(--rc-primary)) 32%, var(--rc-border));
  border-radius: var(--rc-radius-sm);
  padding: 12px 14px;
  margin-bottom: 14px;
}
.mo-mc-head { display: flex; align-items: center; justify-content: space-between; gap: 8px; flex-wrap: wrap; margin-bottom: 10px; }
.mo-mc-title { display: flex; flex-direction: column; gap: 2px; }
.mo-mc-sub { font-size: 12px; color: var(--rc-text-2); }
.mo-mc-metrics { display: grid; grid-template-columns: repeat(auto-fit, minmax(120px, 1fr)); gap: 10px; }
.mo-mc-item {
  display: flex; flex-direction: column; gap: 2px;
  padding: 7px 10px; border-radius: 8px;
  background: var(--rc-surface); border: 1px solid var(--rc-border);
}
.mo-mc-lbl { font-size: 11px; color: var(--rc-text-3); }
.mo-mc-val { font-size: 15px; font-weight: 700; color: var(--rc-text); }
.mo-mc-val.is-danger { color: var(--rc-danger); }
.mo-mc-val.is-ok { color: var(--rc-success); }
.mo-sim-tabs :deep(.el-tabs__content) { padding-top: 8px; }
</style>
