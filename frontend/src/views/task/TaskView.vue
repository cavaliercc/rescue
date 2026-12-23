<template>
  <div class="task-view">
    <!-- 页头 -->
    <div class="tv-head">
      <div>
        <span class="rc-eyebrow">GPS SIMULATION · 单任务模拟</span>
        <h2 class="tv-head-title">单任务模拟</h2>
      </div>
      <span class="rc-badge" :class="stateView.badge"><span class="rc-dot"></span>{{ stateView.label }}</span>
    </div>

    <TaskTokenBar :tokens="tokens" />

    <!-- 历史路线 -->
    <el-card class="mb-4" shadow="never" body-style="padding: 12px 16px;">
      <div class="flex items-center gap-3">
        <span class="text-sm text-rc-2 font-medium whitespace-nowrap">历史路线：</span>
        <el-select
          v-model="routes.selectedRouteId"
          placeholder="从历史路线选择（可跳过）"
          clearable
          class="w-72"
          :disabled="!run.isIdle"
          @change="routes.apply"
        >
          <el-option
            v-for="r in routes.savedRoutes"
            :key="r.routeId"
            :label="r.name"
            :value="r.routeId"
          >
            <span>{{ r.name }}</span>
            <span class="text-xs text-rc-3 ml-2">使用 {{ r.usedCount }} 次</span>
          </el-option>
        </el-select>
        <el-button
          v-if="routes.savedRoutes.length > 0 && routes.selectedRouteId"
          type="danger"
          link
          size="small"
          @click="routes.remove(routes.selectedRouteId)"
        >删除</el-button>
        <span class="text-xs text-rc-3 ml-auto">共 {{ routes.savedRoutes.length }} 条历史路线</span>
      </div>
    </el-card>

    <!-- 主内容区 -->
    <div class="tv-main flex gap-4 items-start">
      <!-- 左侧：配置表单 -->
      <el-card class="tv-config w-[380px] flex-shrink-0" shadow="never">
        <template #header>
          <span class="font-semibold text-rc-1">任务配置</span>
          <el-tag class="ml-2" :type="stateView.tag" size="small">{{ stateView.label }}</el-tag>
        </template>

        <el-form ref="formRef" :model="form" :rules="rules" label-position="top" size="default">
          <el-form-item label="订单号 (caseId)" prop="caseId">
            <el-input v-model="form.caseId" placeholder="如：2604102700015" clearable>
              <template #append>
                <el-button :loading="order.querying" @click="order.query">查询</el-button>
              </template>
            </el-input>
          </el-form-item>

          <!-- 订单摘要 -->
          <div v-if="order.summary" class="flex flex-col gap-1 -mt-2 mb-3 p-2.5 bg-blue-50 dark:bg-slate-800 rounded text-xs text-rc-2">
            <div><span class="font-medium">车牌：</span>{{ order.summary.vehNo }} <span v-if="form.taskId" class="ml-2 opacity-75">任务号 {{ form.taskId }}</span></div>
            <div><span class="font-medium">车主：</span>{{ order.summary.userName }} {{ order.summary.userPhone }}</div>
            <div><span class="font-medium">救援地址：</span>{{ order.summary.rescueAddress }}</div>
            <div><span class="font-medium">类型：</span>{{ order.summary.rescueCategoryName }} · {{ order.summary.caseStatusName }}</div>
            <div v-if="order.summary.rescueJsName"><span class="font-medium">技师：</span>{{ order.summary.rescueJsName }}</div>
          </div>

          <AddressField
            v-model="form.originAddress"
            label="起点"
            prop="originAddress"
            placeholder="输入地址（如：南京南站）或经纬度（118.77,31.97）"
            :coord="form.originCoord"
            :loading="geocoding.origin"
            :disabled="!run.isIdle"
            @locate="handleGeocode('origin')"
            @clear="clearCoord('origin')"
          />
          <AddressField
            v-model="form.destAddress"
            label="终点"
            prop="destAddress"
            placeholder="输入地址或经纬度"
            :coord="form.destCoord"
            :loading="geocoding.dest"
            :disabled="!run.isIdle"
            @locate="handleGeocode('dest')"
            @clear="clearCoord('dest')"
          />

          <!-- 速度 -->
          <el-form-item label="行驶速度 (km/h)" prop="speed">
            <el-radio-group v-model="form.speedPreset" class="mb-2" :disabled="!run.isIdle" @change="onSpeedPresetChange">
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
              :disabled="!run.isIdle"
              controls-position="right"
              style="width: 120px"
            />
          </el-form-item>

          <!-- 上报频率 -->
          <el-form-item label="上报频率" prop="interval">
            <el-radio-group v-model="form.interval" :disabled="!run.isIdle">
              <el-radio-button :label="10">10秒（默认）</el-radio-button>
              <el-radio-button :label="20">20秒</el-radio-button>
              <el-radio-button :label="30">30秒</el-radio-button>
            </el-radio-group>
          </el-form-item>

          <el-form-item label="自动执行技师流程">
            <el-switch
              v-model="form.autoTechnicianFlow"
              :disabled="!run.isIdle"
              active-text="开启"
              inactive-text="关闭"
            />
            <span class="text-xs text-rc-3 ml-3">随 GPS 进度自动触发签收/到达/开始/完成</span>
          </el-form-item>

          <el-form-item label="救援中上传照片">
            <el-switch
              v-model="form.uploadPhotos"
              :disabled="!run.isIdle || !form.autoTechnicianFlow"
              active-text="开启"
              inactive-text="关闭"
            />
            <span class="text-xs text-rc-3 ml-3">到达后传到场照、开始后传施救照，带 GPS 水印</span>
          </el-form-item>

          <TaskAdvancedPanels :form="form" :order="order" />
        </el-form>

        <!-- 路线信息 -->
        <div v-if="routeInfo" class="mt-3 p-3 bg-blue-50 dark:bg-slate-800 rounded-md text-sm">
          <div class="flex justify-between mb-1">
            <span class="text-rc-2">总里程</span>
            <span class="font-medium rc-mono">{{ (routeInfo.distance / 1000).toFixed(1) }} km</span>
          </div>
          <div class="flex justify-between mb-1">
            <span class="text-rc-2">预计时长</span>
            <span class="font-medium rc-mono">{{ formatDuration(routeInfo.duration) }}</span>
          </div>
          <div class="flex justify-between">
            <span class="text-rc-2">采样点数</span>
            <span class="font-medium rc-mono">{{ routePoints.length }} 个</span>
          </div>
        </div>

        <!-- F 型操作锚点：主动作吸底固定，无需翻滚找按钮 -->
        <div class="tv-sticky-ops">
          <el-button class="w-full" :loading="previewing" :disabled="!canPreview" @click="previewRoute">
            <el-icon class="mr-1"><MapLocation /></el-icon>
            预览路线
          </el-button>

          <el-button v-if="run.isIdle" type="primary" class="w-full" :loading="run.starting" :disabled="!canStart" @click="startTask">
            <el-icon class="mr-1"><VideoPlay /></el-icon>
            开始任务
          </el-button>

          <div v-if="run.state === 'running' || run.state === 'paused'" class="grid grid-cols-2 gap-2">
            <el-button v-if="run.state === 'running'" type="warning" class="w-full" :loading="run.controlling" @click="run.pause">
              <el-icon class="mr-1"><VideoPause /></el-icon>
              暂停
            </el-button>
            <el-button v-else type="success" class="w-full" :loading="run.controlling" @click="run.resume">
              <el-icon class="mr-1"><VideoPlay /></el-icon>
              继续
            </el-button>
            <el-button type="danger" class="w-full" :loading="run.controlling" @click="run.stop">
              <el-icon class="mr-1"><SwitchButton /></el-icon>
              停止
            </el-button>
          </div>

          <el-button
            v-if="run.state === 'running' || run.state === 'paused'"
            type="primary"
            class="w-full"
            plain
            :loading="run.uploading"
            @click="run.uploadPhotos(form.caseId)"
          >
            <el-icon class="mr-1"><Picture /></el-icon>
            自动上传照片
          </el-button>
        </div>
      </el-card>

      <!-- 右侧：地图 + 状态 + 日志 -->
      <div class="flex-1 min-w-0 flex flex-col gap-4">
        <el-card class="tv-map" shadow="never" body-style="padding: 0;">
          <MapPicker
            :origin="mapOrigin"
            :destination="mapDest"
            :route-points="routePoints"
            :current-position="run.status?.currentPosition ?? null"
            :reported-count="run.status?.reportedCount ?? 0"
            :interval-seconds="form.interval"
            :moving="run.state === 'running'"
          />
        </el-card>

        <el-alert
          v-if="run.backendError"
          title="后端连接异常，请检查网络或后端服务"
          type="error"
          :closable="false"
          show-icon
        />

        <TaskStatusCard v-if="run.status && !run.isIdle" :status="run.status" :state="run.state" />
        <TaskLogTable :logs="run.logs" :total="run.logTotal" />
      </div>
    </div>

    <SaveRouteDialog :routes="routes" :form="form" />
  </div>
</template>

<script setup lang="ts">
import { computed, reactive, ref, toRef } from 'vue'
import { ElMessage, type FormInstance } from 'element-plus'
import { MapLocation, Picture, SwitchButton, VideoPause, VideoPlay } from '@element-plus/icons-vue'
import MapPicker from '@/components/MapPicker.vue'
import AddressField from '@/components/task/AddressField.vue'
import SaveRouteDialog from '@/components/task/SaveRouteDialog.vue'
import TaskAdvancedPanels from '@/components/task/TaskAdvancedPanels.vue'
import TaskLogTable from '@/components/task/TaskLogTable.vue'
import TaskStatusCard from '@/components/task/TaskStatusCard.vue'
import TaskTokenBar from '@/components/task/TaskTokenBar.vue'
import { useSavedRoutes } from '@/composables/useSavedRoutes'
import { useTaskForm } from '@/composables/useTaskForm'
import { useTaskOrder } from '@/composables/useTaskOrder'
import { useTaskRoute } from '@/composables/useTaskRoute'
import { useTaskRun } from '@/composables/useTaskRun'
import { useTaskTokens } from '@/composables/useTaskTokens'
import { formatDuration } from '@/utils/format'
import type { TaskState } from '@/types/task'

const { form, rules } = useTaskForm()
const formRef = ref<FormInstance>()
const tokens = reactive(useTaskTokens(form))
const routes = reactive(useSavedRoutes(form))
const { geocoding, handleGeocode, clearCoord, previewing, routeInfo, routePoints, previewRoute } = useTaskRoute(form)
const run = reactive(useTaskRun({
  completed: () => { routes.saveVisible = true },
  reset: () => { order.summary = null },
}))
const order = reactive(useTaskOrder(form, toRef(tokens, 'activeToken'), run, previewRoute))

routes.load()
run.restore(form.taskId)

const STATES: Record<TaskState, { label: string; tag: 'success' | 'warning' | 'danger' | 'info'; badge: string }> = {
  idle: { label: '待机', tag: 'info', badge: 'rc-badge--idle' },
  running: { label: '运行中', tag: 'success', badge: 'rc-badge--running' },
  paused: { label: '已暂停', tag: 'warning', badge: 'rc-badge--paused' },
  stopped: { label: '已停止', tag: 'danger', badge: 'rc-badge--danger' },
  completed: { label: '已完成', tag: 'success', badge: 'rc-badge--running' },
}
const stateView = computed(() => STATES[run.state])

function onSpeedPresetChange(val: string) {
  if (val !== 'custom') form.speed = parseInt(val)
}

const mapOrigin = computed(() => form.originCoord && { ...form.originCoord, address: form.originAddress })
const mapDest = computed(() => form.destCoord && { ...form.destCoord, address: form.destAddress })

const canPreview = computed(() => !!form.originCoord && !!form.destCoord && run.isIdle)
const canStart = computed(() =>
  !!form.originCoord && !!form.destCoord && !!form.caseId.trim() && routePoints.value.length > 0)

async function startTask() {
  const valid = await formRef.value?.validate().catch(() => false)
  if (!valid) return
  if (!form.originCoord || !form.destCoord) {
    ElMessage.warning('请先完成起终点地理编码')
    return
  }
  form.caseId = form.caseId.trim()
  await order.ensureWorkIdMatchesCase(form.caseId)
  if (form.autoTechnicianFlow && !form.taskId.trim()) {
    ElMessage.warning('自动技师流程需要任务号，这张订单在平台上还没有任务（可能尚未调度技师）')
    return
  }
  if (routePoints.value.length === 0) {
    ElMessage.warning('请先点击「预览路线」')
    return
  }

  await run.start({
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
    esbToken: tokens.activeToken || undefined,
    autoTechnicianFlow: form.autoTechnicianFlow,
    uploadPhotos: form.autoTechnicianFlow && form.uploadPhotos,
  })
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

/* 整页滚动，卡片和它的内容区不能裁切，否则下面的 sticky 不生效；bottom 抵掉 .el-main 的内边距 */
.tv-config, .tv-config :deep(.el-card__body) { overflow: visible; }
.tv-sticky-ops {
  position: sticky;
  bottom: -20px;
  z-index: 5;
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin: 14px -20px -20px;
  padding: 12px 20px 16px;
  background: var(--rc-table-solid);
  border-top: 1px solid var(--rc-border);
  border-radius: 0 0 var(--rc-radius) var(--rc-radius);
}
.tv-sticky-ops :deep(.el-button + .el-button) { margin-left: 0; }

.tv-map :deep(.el-card__body) { height: 580px; }

@media (max-width: 768px) {
  .tv-main { flex-direction: column; align-items: stretch; }
  .tv-config { width: 100% !important; }
  .tv-sticky-ops { bottom: calc(-12px - env(safe-area-inset-bottom)); padding-bottom: calc(12px + env(safe-area-inset-bottom)); }
  .tv-map :deep(.el-card__body) { height: 320px; }
  .task-view :deep(.w-72) { width: 100% !important; }
  .task-view :deep(.flex:not(.flex-col)) { flex-wrap: wrap; }
}
</style>
