<template>
  <div class="multi-task-dashboard">
    <!-- F 型首行横轴：大盘结论 + 状态快筛 + 动作 -->
    <div class="board-head rc-card">
      <div class="board-head-top">
        <div class="board-head-title">
          <div class="rc-panel-title">任务监控大盘 <span class="rc-sub">GPS 实时轨迹上报 · 异常自动置顶</span></div>
          <div class="board-live"><span class="rc-pulse"></span> 每 5 秒自动刷新 · LIVE FEED</div>
        </div>
        <div class="board-head-right">
          <div class="board-stat">
            <span class="board-stat-num rc-mono">{{ tasks.length }}</span>
            <span class="board-stat-label">活动任务</span>
          </div>
          <div class="board-stat">
            <span class="board-stat-num rc-mono" style="color: var(--rc-success)">{{ runningCount }}</span>
            <span class="board-stat-label">运行中</span>
          </div>
          <div class="board-stat" v-if="anomalyCount > 0">
            <span class="board-stat-num rc-mono" style="color: var(--rc-danger)">{{ anomalyCount }}</span>
            <span class="board-stat-label">需排查</span>
          </div>
          <el-button type="primary" @click="fetchTasks" :loading="loading">刷新状态</el-button>
        </div>
      </div>

      <!-- F 型次横轴：状态筛选胶囊 -->
      <div class="board-filters">
        <button
          v-for="f in filterTabs"
          :key="f.key"
          type="button"
          class="board-pill"
          :class="{ 'is-active': activeFilter === f.key, 'is-danger': f.key === 'anomaly' && f.count > 0 }"
          @click="activeFilter = f.key"
        >
          <span>{{ f.label }}</span>
          <span class="board-pill-cnt rc-mono">{{ f.count }}</span>
        </button>
        <el-input
          v-model="keyword"
          size="small"
          clearable
          placeholder="筛选订单号 / 任务号"
          class="board-search"
        />
      </div>
    </div>

    <div v-loading="loading" class="board-body">
      <div v-if="filteredTasks.length === 0" class="board-empty rc-card">
        <div class="board-empty-icon"><el-icon :size="30"><Location /></el-icon></div>
        <p class="board-empty-title">{{ tasks.length === 0 ? '暂无活动任务' : '当前筛选条件下无匹配任务' }}</p>
        <p class="board-empty-desc">
          {{ tasks.length === 0 ? '启动单任务模拟或批量模拟后，运行中的任务会实时出现在这里。' : '可切换上方状态胶囊或清空搜索词查看全部任务。' }}
        </p>
        <div v-if="tasks.length === 0" class="board-empty-ops">
          <el-button type="primary" size="small" @click="router.push('/task-single')">单任务模拟</el-button>
          <el-button size="small" @click="router.push('/order-multi')">多订单发起</el-button>
          <el-button size="small" @click="router.push('/task-h5')">H5 模拟</el-button>
        </div>
      </div>

      <TransitionGroup v-else name="rc-card-move" tag="div" class="board-grid">
        <TaskCard
          v-for="task in filteredTasks"
          :key="task.taskId"
          :task="task"
          @pause="handlePause"
          @resume="handleResume"
          @stop="handleStop"
          @view-logs="viewLogs"
          @auto-upload="handleAutoUpload"
        />
      </TransitionGroup>
    </div>

    <TaskLogsModal v-model="logsVisible" :task-id="currentLogsTaskId" />
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted, onUnmounted } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { Location } from '@element-plus/icons-vue'
import { taskApi } from '@/api/task'
import type { TaskStatus } from '@/types/task'
import TaskCard from '@/components/task/TaskCard.vue'
import TaskLogsModal from './TaskLogsModal.vue'

type FilterKey = 'all' | 'anomaly' | 'running' | 'paused' | 'completed'

const router = useRouter()
const tasks = ref<TaskStatus[]>([])
const activeFilter = ref<FilterKey>('all')
const keyword = ref('')
const loading = ref(false)
const logsVisible = ref(false)
const currentLogsTaskId = ref('')
let pollingTimer: number | null = null

function isAnomalous(t: TaskStatus): boolean {
  const stalled = Boolean(t.autoTechnicianFlow && (t.progress ?? 0) >= 100 && !t.completed)
  const reportFailed = (t.reportedCount ?? 0) > 0 && t.lastReportSuccess === false
  return stalled || reportFailed || t.state === 'stopped'
}

const runningCount = computed(() => tasks.value.filter((t) => t.state === 'running').length)
const pausedCount = computed(() => tasks.value.filter((t) => t.state === 'paused').length)
const completedCount = computed(() => tasks.value.filter((t) => t.state === 'completed').length)
const anomalyCount = computed(() => tasks.value.filter((t) => isAnomalous(t)).length)

const filterTabs = computed<Array<{ key: FilterKey; label: string; count: number }>>(() => [
  { key: 'all', label: '全部', count: tasks.value.length },
  { key: 'anomaly', label: '异常 / 卡滞', count: anomalyCount.value },
  { key: 'running', label: '运行中', count: runningCount.value },
  { key: 'paused', label: '已暂停', count: pausedCount.value },
  { key: 'completed', label: '已完成', count: completedCount.value },
])

const filteredTasks = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  const list = tasks.value.filter((t) => {
    if (activeFilter.value === 'anomaly' && !isAnomalous(t)) return false
    if (activeFilter.value === 'running' && t.state !== 'running') return false
    if (activeFilter.value === 'paused' && t.state !== 'paused') return false
    if (activeFilter.value === 'completed' && t.state !== 'completed') return false
    if (kw && !t.caseId.toLowerCase().includes(kw) && !t.taskId.toLowerCase().includes(kw)) return false
    return true
  })
  // 金字塔异常优先：异常卡滞 > 运行中 > 暂停 > 已完成 > 停止
  const rank = (t: TaskStatus) =>
    isAnomalous(t) ? 0 : t.state === 'running' ? 1 : t.state === 'paused' ? 2 : t.state === 'completed' ? 3 : 4
  return [...list].sort((a, b) => rank(a) - rank(b))
})

async function fetchTasks() {
  loading.value = true
  try {
    tasks.value = await taskApi.getAllStatus()
  } catch (e: any) {
    ElMessage.error(e.message || '获取任务列表失败')
  } finally {
    loading.value = false
  }
}

async function handlePause(taskId: string) {
  try {
    await taskApi.pause(taskId)
    ElMessage.success('任务已暂停')
    fetchTasks()
  } catch (e: any) {
    ElMessage.error(e.message || '暂停失败')
  }
}

async function handleResume(taskId: string) {
  try {
    await taskApi.resume(taskId)
    ElMessage.success('任务已继续')
    fetchTasks()
  } catch (e: any) {
    ElMessage.error(e.message || '继续失败')
  }
}

async function handleStop(taskId: string) {
  try {
    await taskApi.stop(taskId)
    ElMessage.success('任务已停止')
    fetchTasks()
  } catch (e: any) {
    ElMessage.error(e.message || '停止失败')
  }
}

function viewLogs(taskId: string) {
  currentLogsTaskId.value = taskId
  logsVisible.value = true
}

async function triggerAutoUpload(taskId: string, caseId: string): Promise<void> {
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
  await taskApi.autoUpload(caseId, taskId, token || undefined);
}

async function handleAutoUpload(taskId: string, caseId: string, done: () => void) {
  try {
    await triggerAutoUpload(taskId, caseId);
    ElMessage.success('照片上传触发成功');
  } catch (e: any) {
    ElMessage.error(e.message || '照片上传失败');
  } finally {
    done();
  }
}

onMounted(() => {
  fetchTasks()
  pollingTimer = window.setInterval(fetchTasks, 5000)
})

onUnmounted(() => {
  if (pollingTimer) {
    window.clearInterval(pollingTimer)
  }
})
</script>

<style scoped>
.multi-task-dashboard { display: flex; flex-direction: column; gap: 16px; }

.board-head {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 16px 20px;
  border-color: color-mix(in srgb, var(--rc-cyan, var(--rc-primary)) 22%, var(--rc-border));
}
.board-head-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
}
.board-head-title { display: flex; flex-direction: column; gap: 6px; }
.board-live {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-size: 12px;
  color: var(--rc-success);
  font-weight: 600;
  letter-spacing: 0.04em;
}
.board-head-right { display: flex; align-items: center; gap: 22px; }
.board-stat { display: flex; flex-direction: column; align-items: center; line-height: 1.1; }
.board-stat-num {
  font-size: 24px;
  font-weight: 700;
  color: var(--rc-text);
  text-shadow: 0 0 18px rgba(34, 211, 238, 0.2);
}
.board-stat-label { font-size: 11px; color: var(--rc-text-3); margin-top: 2px; }

.board-filters {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  padding-top: 10px;
  border-top: 1px dashed var(--rc-border);
}
.board-pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 5px 11px;
  border-radius: 999px;
  border: 1px solid var(--rc-border);
  background: var(--rc-surface-2);
  color: var(--rc-text-2);
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  transition: all 0.18s var(--rc-ease);
}
.board-pill:hover { border-color: var(--rc-primary); color: var(--rc-text); }
.board-pill.is-active {
  background: var(--rc-primary-soft);
  border-color: color-mix(in srgb, var(--rc-primary) 55%, var(--rc-border));
  color: var(--rc-primary);
}
.board-pill.is-danger {
  border-color: color-mix(in srgb, var(--rc-danger) 45%, var(--rc-border));
  color: var(--rc-danger);
}
.board-pill.is-danger.is-active {
  background: var(--rc-danger-soft);
}
.board-pill-cnt {
  font-size: 11px;
  padding: 0 5px;
  border-radius: 999px;
  background: var(--rc-surface-3);
}
.board-search { width: 210px; margin-left: auto; }

.board-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(360px, 1fr));
  gap: 16px;
}

/* 动画十二法则：跟随与重叠（FLIP 空间平滑位移） */
.rc-card-move-move,
.rc-card-move-enter-active,
.rc-card-move-leave-active {
  transition: transform 0.32s var(--rc-ease), opacity 0.24s ease;
}
.rc-card-move-enter-from,
.rc-card-move-leave-to {
  opacity: 0;
  transform: translateY(10px) scale(0.98);
}

.board-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  padding: 56px 24px;
  text-align: center;
}
.board-empty-icon {
  width: 66px; height: 66px; border-radius: 18px;
  display: grid; place-items: center;
  color: var(--rc-primary); background: var(--rc-primary-soft);
  margin-bottom: 6px;
}
.board-empty-title { font-size: 16px; font-weight: 700; color: var(--rc-text); }
.board-empty-desc { font-size: 13px; color: var(--rc-text-3); }
.board-empty-ops { display: flex; gap: 8px; margin-top: 8px; }

@media (max-width: 720px) {
  .board-head-right { gap: 14px; }
  .board-search { width: 100%; margin-left: 0; }
  .board-grid { grid-template-columns: 1fr; }
}
</style>
