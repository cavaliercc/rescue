const fs = require('fs');

const taskCardPath = '/root/.openclaw/workspace-coding/rescue/frontend/src/components/task/TaskCard.vue';
let taskCard = fs.readFileSync(taskCardPath, 'utf8');

// Fix TaskCard.vue
taskCard = taskCard.replace("import { computed } from 'vue'", "import { computed, ref } from 'vue'");
taskCard = taskCard.replace(
`defineEmits<{
  (e: 'pause', id: string): void
  (e: 'resume', id: string): void
  (e: 'stop', id: string): void
  (e: 'view-logs', id: string): void
  (e: 'auto-upload', id: string, caseId: string, done: () => void): void
}>()`,
`const emit = defineEmits<{
  (e: 'pause', id: string): void
  (e: 'resume', id: string): void
  (e: 'stop', id: string): void
  (e: 'view-logs', id: string): void
  (e: 'auto-upload', id: string, caseId: string, done: () => void): void
}>()

const uploading = ref(false)
function handleUpload() {
  uploading.value = true
  emit('auto-upload', props.task.taskId, props.task.caseId, () => {
    uploading.value = false
  })
}`
);
fs.writeFileSync(taskCardPath, taskCard);


const dashPath = '/root/.openclaw/workspace-coding/rescue/frontend/src/views/task/MultiTaskDashboard.vue';
let dash = fs.readFileSync(dashPath, 'utf8');

if (!dash.includes('handleAutoUpload')) {
  dash = dash.replace(
`function viewLogs(taskId: string) {
  currentLogsTaskId.value = taskId
  logsVisible.value = true
}`,
`function viewLogs(taskId: string) {
  currentLogsTaskId.value = taskId
  logsVisible.value = true
}

async function handleAutoUpload(taskId: string, caseId: string, done: () => void) {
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
    
    await taskApi.autoUpload(caseId, taskId, token || undefined);
    ElMessage.success('照片上传成功');
  } catch (e: any) {
    ElMessage.error(e.message || '照片上传失败');
  } finally {
    done();
  }
}`
  );
  fs.writeFileSync(dashPath, dash);
}

