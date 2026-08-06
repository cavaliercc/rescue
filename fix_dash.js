const fs = require('fs');
const dashPath = '/root/.openclaw/workspace-coding/rescue/frontend/src/views/task/MultiTaskDashboard.vue';
let dash = fs.readFileSync(dashPath, 'utf8');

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
    ElMessage.success('照片上传触发成功');
  } catch (e: any) {
    ElMessage.error(e.message || '照片上传失败');
  } finally {
    done();
  }
}`
);
fs.writeFileSync(dashPath, dash);
