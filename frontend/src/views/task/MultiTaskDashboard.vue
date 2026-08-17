<template>
  <div class="multi-task-dashboard">
    <!-- 顶部工具条 -->
    <div class="board-head rc-card">
      <div class="board-head-title">
        <div class="rc-panel-title">任务监控大盘 <span class="rc-sub">GPS 实时轨迹上报</span></div>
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
        <el-button type="primary" @click="fetchTasks" :loading="loading">刷新状态</el-button>
      </div>
    </div>

    <div v-loading="loading" class="board-body">
      <div v-if="tasks.length === 0" class="board-empty rc-card">
        <div class="board-empty-icon"><el-icon :size="30"><Location /></el-icon></div>
        <p class="board-empty-title">暂无活动任务</p>
        <p class="board-empty-desc">启动单任务模拟后，运行中的任务会实时出现在这里。</p>
      </div>

      <div v-else class="board-grid">
        <TaskCard
          v-for="task in tasks"
          :key="task.taskId"
          :task="task"
          @pause="handlePause"
          @resume="handleResume"
          @stop="handleStop"
          @view-logs="viewLogs"
          @auto-upload="handleAutoUpload"
        />
      </div>
    </div>

    <TaskLogsModal v-model="logsVisible" :task-id="currentLogsTaskId" />
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted, onUnmounted } from 'vue'
import { ElMessage } from 'element-plus'
import { Location } from '@element-plus/icons-vue'
import { taskApi } from '@/api/task'
import type { TaskStatus } from '@/types/task'
import TaskCard from '@/components/task/TaskCard.vue'
import TaskLogsModal from './TaskLogsModal.vue'

const tasks = ref<TaskStatus[]>([])
const runningCount = computed(() => tasks.value.filter((t) => t.state === 'running').length)
const loading = ref(false)
const logsVisible = ref(false)
const currentLogsTaskId = ref('')
let pollingTimer: number | null = null

async function fetchTasks() {
  loading.value = true
  try {
    tasks.value = await taskApi.getAllStatus()
    checkAutoUploadOnComplete()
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

// 已自动上传过照片的任务，避免技师流程完成后每次轮询重复触发
const autoUploadedTasks = new Set<string>()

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

// 手动按钮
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

// 技师流程完成（completed 由 false→true）时自动触发一次照片上传
function checkAutoUploadOnComplete() {
  for (const t of tasks.value) {
    if (t.autoTechnicianFlow && t.completed && t.caseId && !autoUploadedTasks.has(t.taskId)) {
      autoUploadedTasks.add(t.taskId); // 先登记，单次尝试，避免轮询重复触发
      triggerAutoUpload(t.taskId, t.caseId)
        .then(() => ElMessage.success(`任务 ${t.caseId} 技师流程完成，已自动触发照片上传`))
        .catch((e: any) => ElMessage.error(`任务 ${t.caseId} 自动上传照片失败：${e?.message || e}`));
    }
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
.multi-task-dashboard { display: flex; flex-direction: column; gap: 18px; }

.board-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 16px 20px;
  flex-wrap: wrap;
  border-color: color-mix(in srgb, var(--rc-cyan, var(--rc-primary)) 22%, var(--rc-border));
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

.board-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(360px, 1fr));
  gap: 16px;
}

.board-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  padding: 64px 24px;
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

@media (max-width: 720px) {
  .board-head-right { gap: 14px; }
  .board-grid { grid-template-columns: 1fr; }
}
</style>
