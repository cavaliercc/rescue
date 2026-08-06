const fs = require('fs');
const path = require('path');

function patchTaskCard() {
  const file = path.join('/root/.openclaw/workspace-coding/rescue/frontend/src/components/task/TaskCard.vue');
  let content = fs.readFileSync(file, 'utf8');

  // Insert the auto upload button at the bottom of the card content
  const buttonHtml = `
    <div class="mt-3 pt-3 border-t border-gray-100 flex justify-end">
      <el-button 
        size="small" 
        type="primary" 
        plain 
        :loading="uploading"
        @click="handleUpload"
      >
        自动上传照片
      </el-button>
    </div>`;

  if (!content.includes('自动上传照片')) {
    content = content.replace('</el-card>', buttonHtml + '\n  </el-card>');
  }

  // Add the uploading ref and emit
  if (!content.includes('auto-upload')) {
    content = content.replace(
      /(defineEmits<\{[\s\S]*?)(view-logs.*?)$/m,
      '$1$2\n  (e: \'auto-upload\', id: string, caseId: string, done: () => void): void'
    );
  }

  if (!content.includes('uploading')) {
    content = content.replace(
      'const stateMap',
      `const uploading = ref(false)
const emit = defineEmits<{
  (e: 'pause', id: string): void
  (e: 'resume', id: string): void
  (e: 'stop', id: string): void
  (e: 'view-logs', id: string): void
  (e: 'auto-upload', id: string, caseId: string, done: () => void): void
}>()

function handleUpload() {
  uploading.value = true
  emit('auto-upload', props.task.taskId, props.task.caseId, () => {
    uploading.value = false
  })
}

const stateMap`
    );

    // Remove the original defineEmits
    content = content.replace(/defineEmits<\{[\s\S]*?\}\>\(\)\n/, '');
    
    // Also we need to import ref if not imported
    if (!content.includes('ref,')) {
      content = content.replace('import { computed } from \'vue\'', 'import { computed, ref } from \'vue\'');
    }
  }
  
  fs.writeFileSync(file, content);
}

function patchDashboard() {
  const file = path.join('/root/.openclaw/workspace-coding/rescue/frontend/src/views/task/MultiTaskDashboard.vue');
  let content = fs.readFileSync(file, 'utf8');

  if (!content.includes('@auto-upload')) {
    content = content.replace(
      '@view-logs="viewLogs"',
      '@view-logs="viewLogs"\n          @auto-upload="handleAutoUpload"'
    );
  }

  if (!content.includes('handleAutoUpload')) {
    const fnHtml = `
async function handleAutoUpload(taskId: string, caseId: string, done: () => void) {
  try {
    // Attempt to get token
    let token = localStorage.getItem('token_source') === 'hu' ? techToken.value : 
                localStorage.getItem('token_source') === 'chen' ? chenToken.value : 
                localStorage.getItem('esb_token');
    
    // Fallback: request autoLogin token if needed
    if (!token) {
      try {
        const res = await taskApi.autoLogin();
        token = res.token;
      } catch (e) {
        console.warn('Failed to auto-login, proceeding without token or relying on defaults', e);
      }
    }
    
    await taskApi.autoUpload(caseId, taskId, token || undefined);
    ElMessage.success('照片上传触发成功');
  } catch (e: any) {
    ElMessage.error(e.message || '照片上传失败');
  } finally {
    done();
  }
}
`;
    content = content.replace('onMounted(() =>', fnHtml + '\nonMounted(() =>');
  }

  fs.writeFileSync(file, content);
}

patchTaskCard();
patchDashboard();
console.log('Patched');
