<template>
  <div class="task-view">
    <!-- 页头 -->
    <div class="tv-head">
      <div>
        <span class="rc-eyebrow">GPS SIMULATION · 单任务模拟</span>
        <h2 class="tv-head-title">单任务模拟</h2>
      </div>
      <span class="rc-badge" :class="badgeClass"><span class="rc-dot"></span>{{ stateLabel }}</span>
    </div>

    <!-- 渐进式披露 L1：身份与令牌紧凑摘要条，按需展开详情 -->
    <el-card shadow="never" body-style="padding: 12px 18px;">
      <div class="tv-token-bar">
        <div class="tv-token-summary">
          <span class="rc-panel-title" style="margin:0">身份与令牌</span>
          <el-tag v-if="esbToken" type="success" size="small" class="shrink-0">
            {{ esbManual ? 'ESB 手动令牌' : 'ESB 已获取' }}
          </el-tag>
          <el-tag v-else-if="tokenLoading" type="info" size="small" class="shrink-0">获取中…</el-tag>
          <el-tag v-else type="danger" size="small" class="shrink-0">未获取</el-tag>
          <el-radio-group v-model="tokenSource" size="small" @change="onTokenSourceChange">
            <el-radio-button value="auto">自动 ESB</el-radio-button>
            <el-radio-button value="hu">胡伟技师</el-radio-button>
            <el-radio-button value="chen">陈123456技师</el-radio-button>
          </el-radio-group>
        </div>
        <div class="tv-token-ops">
          <el-button size="small" :loading="tokenLoading" @click="fetchToken(true)">刷新 ESB</el-button>
          <el-button size="small" link type="primary" @click="tokenExpanded = !tokenExpanded">
            {{ tokenExpanded ? '收起令牌明细 ▲' : '展开令牌明细 ▼' }}
          </el-button>
        </div>
      </div>

      <div v-if="tokenExpanded" class="flex flex-col gap-3 mt-3 pt-3 border-t border-gray-200/30">
        <div class="flex items-center gap-3">
          <span class="text-sm text-gray-600 dark:text-gray-300 font-medium whitespace-nowrap w-24">ESB Token：</span>
          <div class="flex items-center gap-2 flex-1">
            <span class="text-xs text-gray-400 dark:text-gray-500 dark:text-gray-400 truncate flex-1">{{ tokenHint }}</span>
            <el-button size="small" :disabled="!esbToken" @click="copyAutoToken">复制</el-button>
            <el-button size="small" :loading="tokenLoading" @click="fetchToken(true)">重新获取</el-button>
          </div>
        </div>
        <div class="flex items-start gap-3">
          <span class="text-sm text-gray-600 dark:text-gray-300 font-medium whitespace-nowrap w-24 pt-1">技师 Token：</span>
          <div class="flex flex-col gap-2 flex-1">
            <div v-for="tech in TECHS" :key="tech.key" class="flex items-center gap-2 w-full">
              <el-tag v-if="techState[tech.key].token" type="success" class="shrink-0">
                <el-icon class="align-middle"><CircleCheck /></el-icon>
                已获取
              </el-tag>
              <el-tag v-else-if="techState[tech.key].loading" type="info" class="shrink-0">获取中…</el-tag>
              <el-tag v-else type="info" class="shrink-0">未获取</el-tag>
              <span class="text-xs text-gray-400 dark:text-gray-500 dark:text-gray-400 truncate flex-1">{{ techState[tech.key].hint }}</span>
              <el-button size="small" :disabled="!techState[tech.key].token" @click="copyTech(tech.key)">复制</el-button>
              <el-button size="small" :loading="techState[tech.key].loading" @click="fetchTech(tech.key)">{{ tech.button }}</el-button>
            </div>
          </div>
        </div>
      </div>
    </el-card>

    <!-- 历史路线 -->
    <el-card class="mb-4" shadow="never" body-style="padding: 12px 16px;">
      <div class="flex items-center gap-3">
        <span class="text-sm text-gray-600 dark:text-gray-300 font-medium whitespace-nowrap">历史路线：</span>
        <el-select
          v-model="selectedRouteId"
          placeholder="从历史路线选择（可跳过）"
          clearable
          class="w-72"
          :disabled="!isIdle"
          @change="applyHistoryRoute"
        >
          <el-option
            v-for="r in savedRoutes"
            :key="r.routeId"
            :label="r.name"
            :value="r.routeId"
          >
            <span>{{ r.name }}</span>
            <span class="text-xs text-gray-400 dark:text-gray-500 dark:text-gray-400 ml-2">使用 {{ r.usedCount }} 次</span>
          </el-option>
        </el-select>
        <el-button
          v-if="savedRoutes.length > 0 && selectedRouteId"
          type="danger"
          link
          size="small"
          @click="deleteHistoryRoute(selectedRouteId)"
        >删除</el-button>
        <span class="text-xs text-gray-400 dark:text-gray-500 dark:text-gray-400 ml-auto">共 {{ savedRoutes.length }} 条历史路线</span>
      </div>
    </el-card>

    <!-- 主内容区 -->
    <div class="tv-main flex gap-4 items-start">
      <!-- 左侧：配置表单 -->
      <el-card class="tv-config w-[380px] flex-shrink-0" shadow="never">
        <template #header>
          <span class="font-semibold text-gray-700 dark:text-gray-200">任务配置</span>
          <el-tag class="ml-2" :type="stateTagType" size="small">{{ stateLabel }}</el-tag>
        </template>

        <el-form
          ref="formRef"
          :model="form"
          :rules="rules"
          label-position="top"
          size="default"
        >
          <!-- 订单号（L1 核心项） -->
          <el-form-item label="订单号 (caseId)" prop="caseId">
            <el-input v-model="form.caseId" placeholder="如：2604102700015" clearable>
              <template #append>
                <el-button :loading="querying" @click="queryOrder">查询</el-button>
              </template>
            </el-input>
          </el-form-item>

          <!-- 订单摘要 -->
          <div v-if="orderSummary" class="flex flex-col gap-1 -mt-2 mb-3 p-2.5 bg-blue-50 dark:bg-slate-800 rounded text-xs text-gray-600 dark:text-gray-300">
            <div><span class="font-medium">车牌：</span>{{ orderSummary.vehNo }} <span v-if="form.taskId" class="ml-2 opacity-75">任务号 {{ form.taskId }}</span></div>
            <div><span class="font-medium">车主：</span>{{ orderSummary.userName }} {{ orderSummary.userPhone }}</div>
            <div><span class="font-medium">救援地址：</span>{{ orderSummary.rescueAddress }}</div>
            <div><span class="font-medium">类型：</span>{{ orderSummary.rescueCategoryName }} · {{ orderSummary.caseStatusName }}</div>
            <div v-if="orderSummary.rescueJsName"><span class="font-medium">技师：</span>{{ orderSummary.rescueJsName }}</div>
          </div>

          <!-- 起点 -->
          <div class="mb-1 font-medium text-sm text-gray-600 dark:text-gray-300">起点</div>
          <el-form-item prop="originAddress">
            <el-input
              v-model="form.originAddress"
              placeholder="输入地址（如：南京南站）或经纬度（118.77,31.97）"
              clearable
              :disabled="!isIdle"
              @blur="handleGeocode('origin')"
            >
              <template #append>
                <el-button
                  :loading="geocoding.origin"
                  :icon="Search"
                  :disabled="!isIdle"
                  @click="handleGeocode('origin')"
                />
              </template>
            </el-input>
          </el-form-item>
          <div v-if="form.originCoord" class="flex items-center gap-1 -mt-3 mb-3">
            <el-icon class="text-green-500"><CircleCheck /></el-icon>
            <span class="text-xs text-gray-500 dark:text-gray-400">
              {{ form.originCoord.lon }}, {{ form.originCoord.lat }}
            </span>
            <el-button link size="small" @click="clearCoord('origin')">清除</el-button>
          </div>

          <!-- 终点 -->
          <div class="mb-1 font-medium text-sm text-gray-600 dark:text-gray-300">终点</div>
          <el-form-item prop="destAddress">
            <el-input
              v-model="form.destAddress"
              placeholder="输入地址或经纬度"
              clearable
              :disabled="!isIdle"
              @blur="handleGeocode('dest')"
            >
              <template #append>
                <el-button
                  :loading="geocoding.dest"
                  :icon="Search"
                  :disabled="!isIdle"
                  @click="handleGeocode('dest')"
                />
              </template>
            </el-input>
          </el-form-item>
          <div v-if="form.destCoord" class="flex items-center gap-1 -mt-3 mb-3">
            <el-icon class="text-green-500"><CircleCheck /></el-icon>
            <span class="text-xs text-gray-500 dark:text-gray-400">
              {{ form.destCoord.lon }}, {{ form.destCoord.lat }}
            </span>
            <el-button link size="small" @click="clearCoord('dest')">清除</el-button>
          </div>

          <!-- 速度 -->
          <el-form-item label="行驶速度 (km/h)" prop="speed">
            <el-radio-group v-model="form.speedPreset" class="mb-2" :disabled="!isIdle" @change="onSpeedPresetChange">
              <el-radio-button label="40">40</el-radio-button>
              <el-radio-button label="60">60</el-radio-button>
              <el-radio-button label="80">80</el-radio-button>
              <el-radio-button label="custom">自定义</el-radio-button>
            </el-radio-group>
            <el-input-number
              v-if="form.speedPreset === 'custom'"
              v-model="form.speed"
              :min="10"
              :max="200"
              :step="10"
              :disabled="!isIdle"
              controls-position="right"
              style="width: 120px"
            />
          </el-form-item>

          <!-- 上报频率 -->
          <el-form-item label="上报频率" prop="interval">
            <el-radio-group v-model="form.interval" :disabled="!isIdle">
              <el-radio-button :label="10">10秒（默认）</el-radio-button>
              <el-radio-button :label="20">20秒</el-radio-button>
              <el-radio-button :label="30">30秒</el-radio-button>
            </el-radio-group>
          </el-form-item>

          <el-form-item label="自动执行技师流程">
            <el-switch
              v-model="form.autoTechnicianFlow"
              :disabled="!isIdle"
              active-text="开启"
              inactive-text="关闭"
            />
            <span class="text-xs text-gray-400 dark:text-gray-500 dark:text-gray-400 ml-3">随 GPS 进度自动触发签收/到达/开始/完成</span>
          </el-form-item>

          <el-form-item label="救援中上传照片">
            <el-switch
              v-model="form.uploadPhotos"
              :disabled="!isIdle || !form.autoTechnicianFlow"
              active-text="开启"
              inactive-text="关闭"
            />
            <span class="text-xs text-gray-400 dark:text-gray-500 dark:text-gray-400 ml-3">到达后传到场照、开始后传施救照，带 GPS 水印</span>
          </el-form-item>

          <!-- 渐进式披露 L2：低频参数与手动单步干预默认收起 -->
          <el-collapse v-model="advancedPanels" class="tv-collapse">
            <el-collapse-item name="params">
              <template #title>
                <div class="tv-collapse-head">
                  <span>高级参数（技师 / 车辆 / 派单）</span>
                  <span class="tv-collapse-sub">{{ form.jisName || '未填技师' }} · 机构 {{ form.rescueOrgId || '-' }}</span>
                </div>
              </template>
              <el-form-item label="任务号 (taskId)">
                <el-input v-model="form.taskId" placeholder="如：12345" clearable>
                  <template #append>
                    <el-button :loading="fetchingTaskId" @click="autoFetchTaskId">自动获取</el-button>
                  </template>
                </el-input>
              </el-form-item>
              <el-form-item label="救援机构ID">
                <el-input v-model="form.rescueOrgId" placeholder="如：1057" clearable />
              </el-form-item>
              <el-form-item label="预计到达时间(分)">
                <el-input-number v-model="form.estArrDur" :min="1" :max="120" controls-position="right" style="width: 120px" />
              </el-form-item>
              <el-form-item label="技师ID (jisId)">
                <el-input v-model="form.jisId" placeholder="如：18092009172999000001" clearable />
              </el-form-item>
              <el-form-item label="技师姓名 (jisName)">
                <el-input v-model="form.jisName" placeholder="如：赵万锋" clearable />
              </el-form-item>
              <el-form-item label="车辆ID (vehId)">
                <el-input v-model="form.vehId" placeholder="如：3717" clearable />
              </el-form-item>
              <el-form-item label="车牌号 (vehNo)">
                <el-input v-model="form.vehNo" placeholder="如：京AB1234" clearable />
              </el-form-item>
              <el-form-item label="公司名称 (companyName)">
                <el-input v-model="form.companyName" placeholder="如：南京三盟事故救援中心" clearable />
              </el-form-item>
              <el-form-item label="公司ID (companyId)">
                <el-input v-model="form.companyId" placeholder="如：1030" clearable />
              </el-form-item>
            </el-collapse-item>

            <el-collapse-item name="manual">
              <template #title>
                <div class="tv-collapse-head">
                  <span>手动干预（派单与 4 节点单步）</span>
                  <span class="tv-collapse-sub">调试用</span>
                </div>
              </template>
              <div class="grid grid-cols-2 gap-2 mb-2">
                <el-button
                  class="w-full"
                  :loading="rescueActioning === 'agentAssign'"
                  :disabled="!canRescueAction"
                  size="small"
                  @click="doAgentAssign"
                >派单给救援公司</el-button>
                <el-button
                  class="w-full"
                  :loading="rescueActioning === 'dispatch'"
                  :disabled="!canRescueAction"
                  size="small"
                  @click="doDispatch"
                >调度技师</el-button>
              </div>
              <div class="grid grid-cols-2 gap-2">
                <el-button
                  class="w-full"
                  :loading="rescueActioning === 'sign'"
                  :disabled="!canRescueAction"
                  size="small"
                  @click="technicianAction('sign')"
                >技师签收</el-button>
                <el-button
                  class="w-full"
                  :loading="rescueActioning === 'arrive'"
                  :disabled="!canRescueAction"
                  size="small"
                  @click="technicianAction('arrive')"
                >技师到达</el-button>
                <el-button
                  class="w-full"
                  :loading="rescueActioning === 'start'"
                  :disabled="!canRescueAction"
                  size="small"
                  @click="technicianAction('start')"
                >技师开始</el-button>
                <el-button
                  class="w-full"
                  type="success"
                  :loading="rescueActioning === 'complete'"
                  :disabled="!canRescueAction"
                  size="small"
                  @click="technicianAction('complete')"
                >完成</el-button>
              </div>
            </el-collapse-item>
          </el-collapse>
        </el-form>

        <!-- 路线信息 -->
        <div v-if="routeInfo" class="mt-3 p-3 bg-blue-50 dark:bg-slate-800 rounded-md text-sm">
          <div class="flex justify-between mb-1">
            <span class="text-gray-600 dark:text-gray-300">总里程</span>
            <span class="font-medium rc-mono">{{ (routeInfo.distance / 1000).toFixed(1) }} km</span>
          </div>
          <div class="flex justify-between mb-1">
            <span class="text-gray-600 dark:text-gray-300">预计时长</span>
            <span class="font-medium rc-mono">{{ formatDuration(routeInfo.duration) }}</span>
          </div>
          <div class="flex justify-between">
            <span class="text-gray-600 dark:text-gray-300">采样点数</span>
            <span class="font-medium rc-mono">{{ routePoints.length }} 个</span>
          </div>
        </div>

        <!-- F 型操作锚点：主动作吸底固定，无需翻滚找按钮 -->
        <div class="tv-sticky-ops">
          <el-button
            class="w-full"
            :loading="previewing"
            :disabled="!canPreview"
            @click="previewRoute"
          >
            <el-icon class="mr-1"><MapLocation /></el-icon>
            预览路线
          </el-button>

          <el-button
            v-if="isIdle"
            type="primary"
            class="w-full"
            :loading="starting"
            :disabled="!canStart"
            @click="startTask"
          >
            <el-icon class="mr-1"><VideoPlay /></el-icon>
            开始任务
          </el-button>

          <div v-if="taskState === 'running'" class="grid grid-cols-2 gap-2">
            <el-button type="warning" class="w-full" :loading="controlling" @click="pauseTask">
              <el-icon class="mr-1"><VideoPause /></el-icon>
              暂停
            </el-button>
            <el-button type="danger" class="w-full" :loading="controlling" @click="stopTask">
              <el-icon class="mr-1"><SwitchButton /></el-icon>
              停止
            </el-button>
          </div>

          <div v-if="taskState === 'paused'" class="grid grid-cols-2 gap-2">
            <el-button type="success" class="w-full" :loading="controlling" @click="resumeTask">
              <el-icon class="mr-1"><VideoPlay /></el-icon>
              继续
            </el-button>
            <el-button type="danger" class="w-full" :loading="controlling" @click="stopTask">
              <el-icon class="mr-1"><SwitchButton /></el-icon>
              停止
            </el-button>
          </div>

          <el-button
            v-if="['running', 'paused'].includes(taskState)"
            type="primary"
            class="w-full"
            plain
            :loading="uploading"
            @click="handleAutoUpload"
          >
            <el-icon class="mr-1"><Picture /></el-icon>
            自动上传照片
          </el-button>
        </div>
      </el-card>

      <!-- 右侧：地图 + 状态 + 日志 -->
      <div class="flex-1 min-w-0 flex flex-col gap-4">
        <!-- 地图 -->
        <el-card class="tv-map" shadow="never" body-style="padding: 0;">
          <MapPicker
            :origin="mapOrigin"
            :destination="mapDest"
            :route-points="routePoints"
            :current-position="taskStatus?.currentPosition ?? null"
            :reported-count="taskStatus?.reportedCount ?? 0"
            :interval-seconds="form.interval"
            :moving="taskState === 'running'"
          />
        </el-card>

        <!-- 后端连接异常横幅 -->
        <el-alert
          v-if="backendError"
          title="后端连接异常，请检查网络或后端服务"
          type="error"
          :closable="false"
          show-icon
        />

        <!-- 任务状态卡片 -->
        <el-card v-if="taskStatus && !isIdle" shadow="never">
          <template #header>
            <span class="font-semibold text-gray-700 dark:text-gray-200">任务进度</span>
            <span class="text-xs text-gray-400 dark:text-gray-500 dark:text-gray-400 ml-2">{{ taskStatus.taskId }}</span>
          </template>

          <CanvasProgress
            :percentage="taskStatus.progress"
            :status="taskState === 'paused' ? 'warning' : taskState === 'completed' ? 'success' : 'active'"
            class="mb-4"
          />

          <div class="grid grid-cols-2 gap-3 text-sm">
            <div class="stat-item">
              <span class="stat-label">已上报</span>
              <span class="stat-value">{{ taskStatus.reportedCount }} / {{ taskStatus.totalPoints }} 次</span>
            </div>
            <div class="stat-item">
              <span class="stat-label">剩余时间</span>
              <span class="stat-value">{{ formatDuration(taskStatus.remainingTime) }}</span>
            </div>
            <div class="stat-item">
              <span class="stat-label">当前位置</span>
              <span class="stat-value text-xs">
                {{ taskStatus.currentPosition?.lon }}, {{ taskStatus.currentPosition?.lat }}
              </span>
            </div>
            <div class="stat-item">
              <span class="stat-label">上次上报</span>
              <span class="stat-value">
                <el-icon v-if="taskStatus.lastReportSuccess" class="text-green-500"><SuccessFilled /></el-icon>
                <el-icon v-else class="text-red-500"><CircleCloseFilled /></el-icon>
                {{ taskStatus.lastReportTime?.slice(11) || '-' }}
              </span>
            </div>
          </div>

          <div v-if="taskStatus.autoTechnicianFlow" class="mt-4 pt-3 border-t border-gray-100 dark:border-slate-800">
            <div class="text-xs text-gray-500 dark:text-gray-400 mb-2">自动技师流程进度</div>
            <div class="flex gap-2">
              <el-tag :type="taskStatus.signed ? 'success' : 'info'" :effect="taskStatus.signed ? 'dark' : 'plain'" size="small">
                <el-icon v-if="taskStatus.signed" class="mr-1"><CircleCheck /></el-icon>
                签收
              </el-tag>
              <el-tag :type="taskStatus.arrived ? 'success' : 'info'" :effect="taskStatus.arrived ? 'dark' : 'plain'" size="small">
                <el-icon v-if="taskStatus.arrived" class="mr-1"><CircleCheck /></el-icon>
                到达
              </el-tag>
              <el-tag :type="taskStatus.started ? 'success' : 'info'" :effect="taskStatus.started ? 'dark' : 'plain'" size="small">
                <el-icon v-if="taskStatus.started" class="mr-1"><CircleCheck /></el-icon>
                开始
              </el-tag>
              <el-tag :type="taskStatus.completed ? 'success' : 'info'" :effect="taskStatus.completed ? 'dark' : 'plain'" size="small">
                <el-icon v-if="taskStatus.completed" class="mr-1"><CircleCheck /></el-icon>
                完成
              </el-tag>
            </div>
            <div v-if="taskStatus.uploadPhotos" class="text-xs text-gray-500 dark:text-gray-400 mt-2">
              照片：{{ taskStatus.photoMessage || '等待到达后上传' }}
            </div>
          </div>
          <div v-if="taskStatus.vehPositionNote" class="text-xs text-gray-500 dark:text-gray-400 mt-2">
            {{ taskStatus.vehPositionNote }}
          </div>
        </el-card>

        <!-- 上报日志 -->
        <el-card shadow="never">
          <template #header>
            <span class="font-semibold text-gray-700 dark:text-gray-200">上报日志</span>
            <span class="text-xs text-gray-400 dark:text-gray-500 dark:text-gray-400 ml-2">最新5条，共 {{ logTotal }} 次</span>
          </template>

          <el-table
            :data="logs"
            size="small"
            :row-class-name="logRowClass"
            empty-text="暂无日志"
          >
            <el-table-column label="时间" width="90">
              <template #default="{ row }">
                <span class="text-xs font-mono">{{ row.timestamp?.slice(11, 19) || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column label="经纬度" min-width="140">
              <template #default="{ row }">
                <span class="text-xs font-mono">{{ row.lon }}, {{ row.lat }}</span>
              </template>
            </el-table-column>
            <el-table-column label="状态" width="60" align="center">
              <template #default="{ row }">
                <el-tag :type="row.success ? 'success' : 'danger'" size="small">
                  {{ row.success ? '成功' : '失败' }}
                </el-tag>
              </template>
            </el-table-column>
          </el-table>
        </el-card>
      </div>
    </div>

    <!-- 保存路线对话框 -->
    <el-dialog v-model="saveRouteVisible" title="保存路线" width="400px" :close-on-click-modal="false" append-to-body>
      <el-form @submit.prevent>
        <el-form-item label="路线名称">
          <el-input
            v-model="saveRouteName"
            placeholder="如：南京南站-常州北站"
            maxlength="50"
            show-word-limit
            autofocus
          />
        </el-form-item>
        <div class="text-sm text-gray-500 dark:text-gray-400">
          <div>起点：{{ form.originAddress }}</div>
          <div>终点：{{ form.destAddress }}</div>
        </div>
      </el-form>
      <template #footer>
        <el-button @click="saveRouteVisible = false">跳过</el-button>
        <el-button type="primary" :loading="savingRoute" @click="saveRoute">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { ref, reactive, computed, watch, onMounted, onUnmounted } from 'vue'
import {
  ElMessage,
  ElMessageBox,
  type FormInstance,
  type FormRules,
} from 'element-plus'
import {
  Picture,
  Search,
  MapLocation,
  VideoPlay,
  VideoPause,
  SwitchButton,
  CircleCheck,
  SuccessFilled,
  CircleCloseFilled,
} from '@element-plus/icons-vue'
import MapPicker from '@/components/MapPicker.vue'
import CanvasProgress from '@/components/task/CanvasProgress.vue'
import { taskApi } from '@/api/task'
import { routesApi } from '@/api/routes'
import { useHandoffStore } from '@/stores/handoff'
import { onEsbTokenChanged } from '@/stores/externalToken'
import { geocodeAddress, planDrivingRoute, resampleRoute } from '@/utils/amap'
import type { TaskState, TaskStatus, ReportLog, SavedRoute, OrderDetail, TechnicianActionRequest } from '@/types/task'

const esbToken = ref(localStorage.getItem('esb_token') || '')
function saveEsbToken() { localStorage.setItem('esb_token', esbToken.value) }

const tokenLoading = ref(false)
const tokenHint = ref('页面加载时自动获取')
const esbManual = ref(false)
const tokenExpanded = ref(false)
const advancedPanels = ref<string[]>([])

// 顶栏「令牌」里换了坐席令牌：跟着换，不然下面的请求一直带着旧令牌
const stopEsbSync = onEsbTokenChanged((token) => {
  esbToken.value = token
  esbManual.value = !!token
  tokenHint.value = token ? '已换成顶栏「令牌」里手动填写的令牌' : '手动令牌已清除，点「重新获取」走自动登录'
})
onUnmounted(stopEsbSync)

async function fetchToken(force = false) {
  tokenLoading.value = true
  try {
    const res = force ? await taskApi.refreshToken() : await taskApi.autoLogin()
    esbToken.value = res.token
    esbManual.value = !!res.manual
    saveEsbToken()
    tokenHint.value = res.manual ? '使用顶栏「令牌」里手动填写的令牌' : force ? '已重新获取 token' : '自动登录成功'
  } catch (e: unknown) {
    tokenHint.value = e instanceof Error ? e.message : '自动获取失败'
    ElMessage.error('ESB Token 自动获取失败')
  } finally {
    tokenLoading.value = false
  }
}

async function copyAutoToken() {
  if (!esbToken.value) return
  try {
    await navigator.clipboard.writeText(esbToken.value)
    ElMessage.success('已复制 ESB Token')
  } catch {
    ElMessage.error('复制失败，请手动选择复制')
  }
}

const TECHS = [
  { key: 'hu' as const, label: '胡伟', button: '获取胡伟技师token', hint: '点击获取技师 token' },
  { key: 'chen' as const, label: '陈123456', button: '获取陈123456技师token', hint: '点击获取陈123456技师 token' },
]
type TechKey = (typeof TECHS)[number]['key']
const techState = reactive<Record<TechKey, { token: string; loading: boolean; hint: string }>>({
  hu: { token: '', loading: false, hint: TECHS[0].hint },
  chen: { token: '', loading: false, hint: TECHS[1].hint },
})

async function fetchTech(key: TechKey) {
  const spec = TECHS.find((item) => item.key === key)!
  const state = techState[key]
  state.loading = true
  try {
    const res = await taskApi.appLogin(key)
    state.token = res.token
    state.hint = `${spec.label}技师登录成功`
    const user = res.user as { acctId?: string | number; realName?: string } | undefined
    // 登录期间若已切到另一位技师，别用这位的ID/姓名覆盖——签收人必须与派单技师一致
    if (tokenSource.value === key || tokenSource.value === 'auto') {
      if (user?.acctId) form.jisId = String(user.acctId)
      if (user?.realName) form.jisName = String(user.realName)
      if (user?.acctId || user?.realName) ElMessage.success('已自动填入技师ID与姓名')
    }
  } catch (e: unknown) {
    state.token = ''
    state.hint = e instanceof Error ? e.message : '获取失败'
    ElMessage.error(`${spec.label}技师 Token 获取失败`)
  } finally {
    state.loading = false
  }
}

async function copyTech(key: TechKey) {
  const spec = TECHS.find((item) => item.key === key)!
  const token = techState[key].token
  if (!token) return
  try {
    await navigator.clipboard.writeText(token)
    ElMessage.success(`已复制${spec.label}技师 Token`)
  } catch {
    ElMessage.error('复制失败，请手动选择复制')
  }
}

// 调用身份切换：选择自动任务流程实际使用哪一个 token
type TokenSource = 'auto' | 'hu' | 'chen'
const tokenSource = ref<TokenSource>((localStorage.getItem('token_source') as TokenSource) || 'auto')
function saveTokenSource() { localStorage.setItem('token_source', tokenSource.value) }
/** 切到某位技师就立即登录取 token，并同步技师ID/姓名 */
function onTokenSourceChange() {
  saveTokenSource()
  const key = tokenSource.value
  if ((key === 'hu' || key === 'chen') && !techState[key].loading) fetchTech(key)
}
const activeToken = computed(() => {
  if (tokenSource.value === 'hu' || tokenSource.value === 'chen') return techState[tokenSource.value].token
  return esbToken.value
})

onMounted(() => {
  if (!esbToken.value) fetchToken()
  else tokenHint.value = '已从本地缓存恢复'
  // 上次选的是技师：刷新页面后技师 token 不在内存里，自动重新获取
  const key = tokenSource.value
  if (key === 'hu' || key === 'chen') fetchTech(key)
})

// ── Order query ───────────────────────────────────────────────────────────────

const querying = ref(false)
const orderSummary = ref<OrderDetail | null>(null)
const fetchingTaskId = ref(false)

/** 订单在平台上的任务号（workId）列表，第一个是当前的 */
async function lookupWorkIds(caseId: string): Promise<string[]> {
  const res = await taskApi.queryTaskListByCaseId(caseId, activeToken.value || undefined)
  const list = Array.isArray(res) ? res : (res as any)?.list ?? (res as any)?.records ?? (res as any)?.data ?? []
  return (Array.isArray(list) ? list : [])
    .map((t: any) => t?.rescueTaskId ?? t?.taskId ?? t?.workId ?? t?.id)
    .filter((id: unknown) => id != null && id !== '')
    .map(String)
}

/**
 * 启动前核对任务号是否属于这张订单。表单里的任务号会存进 localStorage，换了订单号却没重查时
 * 会带着上一单的任务号启动，平台对 jis* 一律回「任务状态已变更，请刷新列表」，整单卡死。
 * 对不上就换成这单自己的任务号；查询失败不拦启动，只提示。
 */
async function ensureWorkIdMatchesCase(caseId: string) {
  let ids: string[]
  try {
    ids = await lookupWorkIds(caseId)
  } catch (e) {
    ElMessage.warning(`未能核对任务号（${(e as Error).message}），按表单里的任务号启动`)
    return
  }
  if (!ids.length) return
  const current = form.taskId.trim()
  if (current && ids.includes(current)) return
  form.taskId = ids[0]
  ElMessage.warning(current
    ? `任务号 ${current} 不属于订单 ${caseId}，已改为 ${ids[0]}`
    : `已自动填入任务号 ${ids[0]}`)
}

// 任务号：按订单号查任务列表，自动填入任务号(workId)
async function autoFetchTaskId() {
  if (!form.caseId.trim()) { ElMessage.warning('请先输入订单号'); return }
  fetchingTaskId.value = true
  try {
    const res = await taskApi.queryTaskListByCaseId(form.caseId.trim(), activeToken.value || undefined)
    const list = Array.isArray(res) ? res : (res as any)?.list ?? (res as any)?.records ?? (res as any)?.data ?? []
    const first = Array.isArray(list) && list.length > 0 ? list[0] : (typeof res === 'object' && res !== null ? res : null)
    if (!first) { ElMessage.warning('未查询到任务记录'); return }
    const taskId = first.rescueTaskId ?? first.taskId ?? first.workId ?? first.id
    if (!taskId) { ElMessage.warning('返回数据中未找到任务号字段'); return }
    form.taskId = String(taskId)
    ElMessage.success(`已自动填入任务号: ${taskId}`)
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    fetchingTaskId.value = false
  }
}

async function queryOrder() {
  if (!form.caseId.trim()) { ElMessage.warning('请先输入订单号'); return }
  querying.value = true
  try {
    const detail = await taskApi.queryOrder(form.caseId.trim())
    orderSummary.value = detail
    form.originAddress = detail.rescueAddress
    if (detail.rescueLon && detail.rescueLat) {
      form.originCoord = { lon: detail.rescueLon, lat: detail.rescueLat }
    }
    if (detail.caseFromOrgId) form.companyId = String(detail.caseFromOrgId)
    if (detail.destAddress) form.destAddress = detail.destAddress
    if (detail.destLon && detail.destLat) {
      form.destCoord = { lon: detail.destLon, lat: detail.destLat }
    }
    ElMessage.success('订单信息已填入')

    // 起终点齐全且空闲时，自动预览路线
    if (isIdle.value && form.originCoord && form.destCoord) {
      await previewRoute()
    }

    // 按当前状态自动派单/调度：
    //   <10 未派单 → 派给救援公司，成功后紧接着自动调度技师
    //   10 已派单 / 20 供应商已签收 → 直接调度技师
    //   其余（≥22 供应商已调度）保持不变
    const status = Number(detail.caseStatus)
    if (Number.isNaN(status)) return
    if (status < 10) {
      ElMessage.info(`当前「${detail.caseStatusName ?? '未派单'}」，自动派给救援公司…`)
      const assigned = await doAgentAssign()
      if (assigned) {
        ElMessage.info('派单成功，继续自动调度技师…')
        if (await doDispatch()) await autoFetchTaskId()
      }
    } else if (status < 22) {
      ElMessage.info(`当前「${detail.caseStatusName ?? '已派单'}」，自动调度技师…`)
      if (await doDispatch()) await autoFetchTaskId()
    } else {
      ElMessage.info(`当前状态「${detail.caseStatusName ?? status}」，无需自动处理`)
    }
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    querying.value = false
  }
}

// ── Form ──────────────────────────────────────────────────────────────────────

const formRef = ref<FormInstance>()
const FORM_STORAGE_KEY = 'task_form_config'
function loadFormConfig() {
  try {
    const raw = localStorage.getItem(FORM_STORAGE_KEY)
    return raw ? JSON.parse(raw) : {}
  } catch { return {} }
}
const savedConfig = loadFormConfig()

const form = reactive({
  originAddress: '',
  destAddress: '',
  originCoord: null as { lon: string; lat: string } | null,
  destCoord: null as { lon: string; lat: string } | null,
  speedPreset: '60',
  speed: 60,
  interval: 10,
  caseId: savedConfig.caseId ?? '',
  taskId: savedConfig.taskId ?? '',
  jisId: savedConfig.jisId ?? '',
  jisName: savedConfig.jisName ?? '',
  vehId: savedConfig.vehId ?? '',
  vehNo: savedConfig.vehNo ?? '',
  companyName: savedConfig.companyName ?? '',
  companyId: savedConfig.companyId ?? '',
  rescueOrgId: savedConfig.rescueOrgId ?? '',
  estArrDur: savedConfig.estArrDur ?? 20,
  autoTechnicianFlow: true,
  uploadPhotos: savedConfig.uploadPhotos ?? true,
})

watch(
  () => ({
    caseId: form.caseId,
    taskId: form.taskId,
    jisId: form.jisId,
    jisName: form.jisName,
    vehId: form.vehId,
    vehNo: form.vehNo,
    companyName: form.companyName,
    companyId: form.companyId,
    rescueOrgId: form.rescueOrgId,
    estArrDur: form.estArrDur,
    uploadPhotos: form.uploadPhotos,
  }),
  (val) => localStorage.setItem(FORM_STORAGE_KEY, JSON.stringify(val)),
  { deep: true },
)

// 订单发起成功后带入订单号：首次进入读取，之后（本页 keep-alive 常驻）实时跟随
const handoff = useHandoffStore()
if (handoff.orderCaseId) form.caseId = handoff.orderCaseId
watch(
  () => handoff.orderCaseId,
  (id) => {
    if (id) form.caseId = id
  },
)

const rules: FormRules = {
  originAddress: [{ required: true, message: '请输入起点地址', trigger: 'blur' }],
  destAddress: [{ required: true, message: '请输入终点地址', trigger: 'blur' }],
  caseId: [
    { required: true, message: '请输入订单号', trigger: 'blur' },
    { max: 50, message: '长度不能超过 50 个字符', trigger: 'blur' },
  ],
}

// ── Geocoding ─────────────────────────────────────────────────────────────────

const geocoding = reactive({ origin: false, dest: false })

const LAT_LON_RE = /^(-?\d+\.?\d*),\s*(-?\d+\.?\d*)$/

async function handleGeocode(side: 'origin' | 'dest') {
  const address = side === 'origin' ? form.originAddress : form.destAddress
  if (!address.trim()) return

  const match = address.match(LAT_LON_RE)
  if (match) {
    const coord = { lon: match[1], lat: match[2] }
    if (side === 'origin') form.originCoord = coord
    else form.destCoord = coord
    return
  }

  geocoding[side] = true
  try {
    const result = await geocodeAddress(address)
    if (!result) {
      ElMessage.warning('地址未找到，请修改后重试')
      return
    }
    if (side === 'origin') form.originCoord = result
    else form.destCoord = result
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    geocoding[side] = false
  }
}

function clearCoord(side: 'origin' | 'dest') {
  if (side === 'origin') form.originCoord = null
  else form.destCoord = null
}

// ── Speed ─────────────────────────────────────────────────────────────────────

function onSpeedPresetChange(val: string) {
  if (val !== 'custom') form.speed = parseInt(val)
}

// ── Route preview ─────────────────────────────────────────────────────────────

interface RouteInfo {
  distance: number
  duration: number
}

const previewing = ref(false)
const routeInfo = ref<RouteInfo | null>(null)
const routePoints = ref<Array<{ lon: string; lat: string }>>([])

const canPreview = computed(
  () => !!form.originCoord && !!form.destCoord && isIdle.value,
)

async function previewRoute() {
  if (!form.originCoord || !form.destCoord) {
    ElMessage.warning('请先完成起终点地理编码')
    return
  }

  if (
    form.originCoord.lon === form.destCoord.lon &&
    form.originCoord.lat === form.destCoord.lat
  ) {
    ElMessage.warning('起终点不能相同')
    return
  }

  previewing.value = true
  try {
    const result = await planDrivingRoute(form.originCoord, form.destCoord)
    const stepMeters = (form.speed / 3.6) * form.interval
    routePoints.value = resampleRoute(result.points, stepMeters)
    routeInfo.value = { distance: result.distance, duration: result.duration }
    ElMessage.success(
      `路线规划成功，全程 ${(result.distance / 1000).toFixed(1)} km`,
    )
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    previewing.value = false
  }
}

// ── Task control ──────────────────────────────────────────────────────────────

const taskState = ref<TaskState>('idle')
const taskStatus = ref<TaskStatus | null>(null)
const starting = ref(false)
const controlling = ref(false)

const isIdle = computed(() => taskState.value === 'idle')

const canStart = computed(
  () =>
    !!form.originCoord &&
    !!form.destCoord &&
    !!form.caseId.trim() &&
    routePoints.value.length > 0,
)

async function startTask() {
  const valid = await formRef.value?.validate().catch(() => false)
  if (!valid) return
  if (!form.originCoord || !form.destCoord) {
    ElMessage.warning('请先完成起终点地理编码')
    return
  }
  form.caseId = form.caseId.trim()
  await ensureWorkIdMatchesCase(form.caseId)
  if (form.autoTechnicianFlow && !form.taskId.trim()) {
    ElMessage.warning('自动技师流程需要任务号，这张订单在平台上还没有任务（可能尚未调度技师）')
    return
  }
  if (routePoints.value.length === 0) {
    ElMessage.warning('请先点击「预览路线」')
    return
  }

  starting.value = true
  try {
    const result = await taskApi.start({
      caseId: form.caseId,
      origin: { address: form.originAddress, ...form.originCoord },
      destination: { address: form.destAddress, ...form.destCoord },
      speed: form.speed,
      interval: form.interval,
      routePoints: routePoints.value,
      workId: form.taskId || undefined,
      jisId: form.jisId || undefined,
      jisName: form.jisName || undefined,
      vehId: form.vehId || undefined,
      vehNo: form.vehNo || undefined,
      companyName: form.companyName || undefined,
      companyId: form.companyId ? parseInt(form.companyId) : undefined,
      esbToken: activeToken.value || undefined,
      autoTechnicianFlow: form.autoTechnicianFlow,
      uploadPhotos: form.autoTechnicianFlow && form.uploadPhotos,
    })
    // Initialize taskStatus with the returned taskId so polling queries the correct task
    taskStatus.value = { taskId: result.taskId } as any
    taskState.value = 'running'
    ElMessage.success(
      `任务已启动，共 ${result.totalPoints} 个采样点，预计 ${formatDuration(result.estimatedDuration)}`,
    )
    startPolling()
    fetchLogs()
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    starting.value = false
  }
}

async function pauseTask() {
  controlling.value = true
  try {
    await taskApi.pause(taskStatus.value?.taskId || '')
    taskState.value = 'paused'
    ElMessage.info('任务已暂停')
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    controlling.value = false
  }
}

async function resumeTask() {
  controlling.value = true
  try {
    await taskApi.resume(taskStatus.value?.taskId || '')
    taskState.value = 'running'
    ElMessage.success('任务已继续')
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    controlling.value = false
  }
}

const uploading = ref(false)

async function handleAutoUpload() {
  if (!form.caseId || !taskStatus.value?.taskId) {
    ElMessage.warning('请先加载任务信息')
    return
  }

  uploading.value = true
  try {
    let token = localStorage.getItem('token_source') === 'hu' ? localStorage.getItem('tech_token') :
                localStorage.getItem('token_source') === 'chen' ? localStorage.getItem('chen_token') :
                localStorage.getItem('esb_token');

    if (!token) {
      try {
        const res = await taskApi.autoLogin();
        token = res.token;
      } catch (e) {
        console.warn('Failed to auto-login', e);
      }
    }

    await taskApi.autoUpload(form.caseId, taskStatus.value.taskId, token || undefined);
    ElMessage.success('照片上传触发成功');
  } catch (e: any) {
    ElMessage.error(e.message || '照片上传失败');
  } finally {
    uploading.value = false
  }
}

async function stopTask() {
  await ElMessageBox.confirm('确定要停止当前任务吗？进度将清零。', '停止任务', {
    type: 'warning',
    confirmButtonText: '停止',
    cancelButtonText: '取消',
    confirmButtonClass: 'el-button--danger',
  }).catch(() => undefined)

  controlling.value = true
  try {
    await taskApi.stop(taskStatus.value?.taskId || '')
    stopPolling()
    taskState.value = 'idle'
    taskStatus.value = null
    ElMessage.info('任务已停止')
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    controlling.value = false
  }
}

function resetTaskState() {
  taskState.value = 'idle'
  taskStatus.value = null
  logs.value = []
  logTotal.value = 0
  orderSummary.value = null
}

// ── Status polling ─────────────────────────────────────────────────────────────

let pollTimer: ReturnType<typeof setInterval> | null = null
const backendErrorCount = ref(0)
const backendError = computed(() => backendErrorCount.value >= 3)

function startPolling() {
  stopPolling()
  pollTimer = setInterval(pollStatus, 5000)
}

function stopPolling() {
  if (pollTimer) {
    clearInterval(pollTimer)
    pollTimer = null
  }
}

async function pollStatus() {
  try {
    const status = await taskApi.getStatus(taskStatus.value?.taskId || form.taskId || '')
    taskStatus.value = status
    taskState.value = status.state
    backendErrorCount.value = 0
    fetchLogs()

    if (status.state === 'completed') {
      stopPolling()
      saveRouteVisible.value = true
      ElMessage.success('任务已完成，页面已重置')
      setTimeout(resetTaskState, 1500)
    }
    if (status.state === 'stopped') {
      stopPolling()
    }
  } catch {
    backendErrorCount.value++
  }
}

// ── Logs ──────────────────────────────────────────────────────────────────────

const logs = ref<ReportLog[]>([])
const logTotal = ref(0)
const logsPage = ref(1)
const logsPageSize = 5

async function fetchLogs() {
  try {
    const result = await taskApi.getLogs(taskStatus.value?.taskId || '', logsPage.value, logsPageSize)
    logs.value = result.logs
    logTotal.value = result.total
  } catch {
    // non-critical
  }
}

function logRowClass({ row }: { row: ReportLog }) {
  return row.success ? '' : 'log-row-error'
}

// ── History routes ─────────────────────────────────────────────────────────────

const savedRoutes = ref<SavedRoute[]>([])
const selectedRouteId = ref('')

async function loadSavedRoutes() {
  try {
    savedRoutes.value = await routesApi.list()
  } catch {
    // non-critical
  }
}

function applyHistoryRoute(routeId: string) {
  const route = savedRoutes.value.find((r) => r.routeId === routeId)
  if (!route) return
  form.originAddress = route.origin.address
  form.destAddress = route.destination.address
  form.originCoord = { lon: route.origin.lon, lat: route.origin.lat }
  form.destCoord = { lon: route.destination.lon, lat: route.destination.lat }
  ElMessage.success(`已加载路线：${route.name}`)
}

async function deleteHistoryRoute(routeId: string) {
  await ElMessageBox.confirm('确定删除该历史路线？', '删除', {
    type: 'warning',
  }).catch(() => { throw new Error('cancelled') })

  try {
    await routesApi.delete(routeId)
    selectedRouteId.value = ''
    await loadSavedRoutes()
    ElMessage.success('已删除')
  } catch (e) {
    if ((e as Error).message !== 'cancelled') ElMessage.error((e as Error).message)
  }
}

// ── Save route dialog ─────────────────────────────────────────────────────────

const saveRouteVisible = ref(false)
const saveRouteName = ref('')
const savingRoute = ref(false)

async function saveRoute() {
  if (!saveRouteName.value.trim()) {
    ElMessage.warning('请输入路线名称')
    return
  }
  if (!form.originCoord || !form.destCoord) return

  savingRoute.value = true
  try {
    await routesApi.save({
      name: saveRouteName.value.trim(),
      origin: { address: form.originAddress, ...form.originCoord },
      destination: { address: form.destAddress, ...form.destCoord },
    })
    ElMessage.success('路线已保存')
    saveRouteVisible.value = false
    saveRouteName.value = ''
    await loadSavedRoutes()
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    savingRoute.value = false
  }
}

// ── Map computed props ────────────────────────────────────────────────────────

const mapOrigin = computed(() =>
  form.originCoord
    ? { ...form.originCoord, address: form.originAddress }
    : null,
)

const mapDest = computed(() =>
  form.destCoord
    ? { ...form.destCoord, address: form.destAddress }
    : null,
)

// ── Status display helpers ────────────────────────────────────────────────────

const STATE_LABEL: Record<TaskState, string> = {
  idle: '待机',
  running: '运行中',
  paused: '已暂停',
  stopped: '已停止',
  completed: '已完成',
}

const STATE_TAG_TYPE: Record<TaskState, '' | 'success' | 'warning' | 'danger' | 'info'> = {
  idle: 'info',
  running: 'success',
  paused: 'warning',
  stopped: 'danger',
  completed: 'success',
}

const stateLabel = computed(() => STATE_LABEL[taskState.value])
const stateTagType = computed(() => STATE_TAG_TYPE[taskState.value])
const BADGE_CLASS: Record<string, string> = {
  idle: 'rc-badge--idle',
  running: 'rc-badge--running',
  paused: 'rc-badge--paused',
  stopped: 'rc-badge--danger',
  completed: 'rc-badge--running',
  error: 'rc-badge--danger',
}
const badgeClass = computed(() => BADGE_CLASS[taskState.value] || 'rc-badge--idle')

function formatDuration(seconds: number): string {
  if (!seconds) return '-'
  const h = Math.floor(seconds / 3600)
  const m = Math.floor((seconds % 3600) / 60)
  const s = seconds % 60
  if (h > 0) return `${h}小时${m}分`
  if (m > 0) return `${m}分${s}秒`
  return `${s}秒`
}

// ── Lifecycle ─────────────────────────────────────────────────────────────────

loadSavedRoutes()

// Resume display if task was already running before page reload
;(async () => {
  const resumeId = taskStatus.value?.taskId || form.taskId || ''
  // 首次进入无任务号时跳过恢复查询，避免后端返回“任务不存在”被全局拦截器弹出
  if (!resumeId) return
  try {
    const status = await taskApi.getStatus(resumeId)
    if (status.state === 'running' || status.state === 'paused') {
      taskStatus.value = status
      taskState.value = status.state
      if (status.state === 'running') startPolling()
      fetchLogs()
    }
  } catch {
    // no active task
  }
})()

onUnmounted(() => stopPolling())

// ── Rescue action nodes ───────────────────────────────────────────────────────

const rescueActioning = ref<string | null>(null)

const canRescueAction = computed(() => !!form.caseId.trim())

const technicianActionMap = {
  sign: taskApi.technicianSign,
  arrive: taskApi.technicianArrive,
  start: taskApi.technicianStart,
  complete: taskApi.technicianComplete,
} as const

async function technicianAction(action: keyof typeof technicianActionMap) {
  if (!canRescueAction.value) {
    ElMessage.warning('请先填写订单号')
    return
  }
  const body: TechnicianActionRequest = {
    ...(form.taskId && { taskId: form.taskId }),
    ...(form.jisName && { handleUserName: form.jisName }),
    ...(form.companyId && { caseFromOrgId: Number(form.companyId) }),
    ...(() => {
      const pos = taskStatus.value?.currentPosition ?? form.originCoord
      return pos ? {
        rescueRealAddressLon: Number(pos.lon),
        rescueRealAddressLat: Number(pos.lat),
      } : {}
    })(),
  }
  const actionStatusMap: Record<string, string> = {
    sign: '技师已签收',
    arrive: '技师已到达',
    start: '技师已开始',
    complete: '已完成',
  }
  rescueActioning.value = action
  try {
    await technicianActionMap[action](form.caseId, body, activeToken.value || undefined)
    ElMessage.success('操作成功')
    if (orderSummary.value && actionStatusMap[action]) {
      orderSummary.value = { ...orderSummary.value, caseStatusName: actionStatusMap[action] }
    }
    if (action === 'complete' && !isIdle.value) {
      try {
        await taskApi.stop(taskStatus.value?.taskId || '')
        stopPolling()
        taskState.value = 'idle'
        taskStatus.value = null
        ElMessage.info('任务已自动停止')
      } catch {
        // stop failure is non-critical
      }
    }
  } catch {
    // error already shown by axios interceptor
  } finally {
    rescueActioning.value = null
  }
}

async function doAgentAssign(): Promise<boolean> {
  if (!canRescueAction.value) {
    ElMessage.warning('请先填写订单号')
    return false
  }
  if (!form.rescueOrgId) {
    ElMessage.warning('请填写救援机构ID')
    return false
  }
  rescueActioning.value = 'agentAssign'
  try {
    await taskApi.agentAssign(form.caseId, Number(form.rescueOrgId), activeToken.value || undefined)
    ElMessage.success('派单成功')
    return true
  } catch {
    // error already shown by axios interceptor
    return false
  } finally {
    rescueActioning.value = null
  }
}

/**
 * 调度要带的「实际救援项目」。平台按这个值覆盖订单的救援项目，写死或猜错就会把
 * 搭电、换胎的单改成拖车，所以取订单自己的；手点调度时订单还没查过就补查一次。
 */
async function resolveRescueCategory(caseId: string): Promise<string | undefined> {
  const cached = orderSummary.value?.caseId === caseId ? orderSummary.value.rescueCategory : undefined
  if (cached != null) return String(cached)
  try {
    const detail = await taskApi.queryOrder(caseId)
    orderSummary.value = detail
    return detail.rescueCategory == null ? undefined : String(detail.rescueCategory)
  } catch {
    // 查不到就不带这个字段，宁可让平台保持原样，也别把项目改错
    return undefined
  }
}

async function doDispatch(): Promise<boolean> {
  if (!canRescueAction.value) {
    ElMessage.warning('请先填写订单号')
    return false
  }
  if (!form.jisId) {
    ElMessage.warning('请填写技师ID (jisId)')
    return false
  }
  rescueActioning.value = 'dispatch'
  try {
    await taskApi.dispatch(form.caseId, {
      rescueJsId: form.jisId,
      rescueVehId: form.vehId ? Number(form.vehId) : undefined,
      realRescueCategory: await resolveRescueCategory(form.caseId),
      dataTransMethod: 0,
      projectUnit: '',
      estArrDur: form.estArrDur,
      carOwnerObjection: 0,
    }, activeToken.value || undefined)
    ElMessage.success('调度技师成功')
    return true
  } catch {
    // error already shown by axios interceptor
    return false
  } finally {
    rescueActioning.value = null
  }
}
</script>

<style scoped>
.task-view {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

/* 页头 */
.tv-head { display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap; }
.tv-head-title { font-size: 20px; font-weight: 800; color: var(--rc-text); margin-top: 4px; }

/* 渐进式披露：令牌紧凑条 + 折叠区 + 吸底主操作 */
.tv-token-bar { display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap; }
.tv-token-summary { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
.tv-token-ops { display: flex; align-items: center; gap: 8px; }
.tv-collapse { border: 1px solid var(--rc-border); border-radius: var(--rc-radius-sm); overflow: hidden; margin-top: 6px; }
.tv-collapse :deep(.el-collapse-item__header) {
  padding: 0 12px; height: 38px; line-height: 38px; font-size: 12px; font-weight: 600;
  background: var(--rc-surface-2); color: var(--rc-text);
}
.tv-collapse :deep(.el-collapse-item__wrap) { background: transparent; }
.tv-collapse :deep(.el-collapse-item__content) { padding: 12px; }
.tv-collapse-head { display: flex; align-items: center; justify-content: space-between; width: 100%; padding-right: 8px; gap: 8px; }
.tv-collapse-sub { font-size: 11px; font-weight: 400; color: var(--rc-text-3); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.tv-sticky-ops {
  position: sticky;
  bottom: 0;
  z-index: 5;
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin: 14px -20px -20px;
  padding: 12px 20px 16px;
  background: var(--rc-surface);
  border-top: 1px solid var(--rc-border);
  backdrop-filter: blur(12px);
}
.tv-sticky-ops :deep(.el-button + .el-button) { margin-left: 0; }

/* 面板标题（复用 el-card header 内联） */
.tv-card-title { font-weight: 700; color: var(--rc-text); font-size: 14px; }

/* 状态统计格 */
.stat-item {
  display: flex;
  flex-direction: column;
  gap: 3px;
  background: var(--rc-surface-2);
  border: 1px solid var(--rc-border);
  border-radius: var(--rc-radius-sm);
  padding: 10px 12px;
}
.stat-label { font-size: 12px; color: var(--rc-text-3); }
.stat-value {
  font-size: 14px;
  font-weight: 600;
  color: var(--rc-text);
  display: flex;
  align-items: center;
  gap: 4px;
  font-variant-numeric: tabular-nums;
}
.tv-map :deep(.el-card__body) { height: 580px; }

@media (max-width: 768px) {
  .tv-main { flex-direction: column; }
  .tv-config { width: 100% !important; }
  .tv-map :deep(.el-card__body) { height: 320px; }
  .task-view :deep(.w-72) { width: 100% !important; }
  .task-view :deep(.flex) { flex-wrap: wrap; }
}
</style>

<style>
.log-row-error td {
  background-color: var(--rc-danger-soft) !important;
  color: var(--rc-danger) !important;
}
</style>
