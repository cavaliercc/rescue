<template>
  <div class="multi-task-dashboard">
    <el-card shadow="never" class="mb-4">
      <div class="flex justify-between items-center">
        <h2 class="text-lg font-bold m-0">任务监控大盘</h2>
        <el-button type="primary" @click="fetchTasks" :loading="loading">
          <el-icon class="mr-1"><Refresh /></el-icon> 刷新状态
        </el-button>
      </div>
    </el-card>

    <div v-loading="loading">
      <el-empty v-if="tasks.length === 0" description="暂无活动任务" />
      
      <div v-else class="grid grid-cols-1 md:grid-cols-2 xl:grid-cols-3 gap-4">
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
import { ref, onMounted, onUnmounted } from 'vue'
import { ElMessage } from 'element-plus'
import { Refresh } from '@element-plus/icons-vue'
import { taskApi } from '@/api/task'
import type { TaskStatus } from '@/types/task'
import TaskCard from '@/components/task/TaskCard.vue'
import TaskLogsModal from './TaskLogsModal.vue'

const tasks = ref<TaskStatus[]>([])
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
