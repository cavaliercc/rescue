const fs = require('fs');
const path = '/root/.openclaw/workspace-coding/rescue/frontend/src/api/task.ts';
let content = fs.readFileSync(path, 'utf8');

const apiToAdd = `  uploadImage: (formData: FormData, token?: string) =>
    req<unknown>('post', '/api/external/caseFile/uploadImage', formData,
      token ? { 'X-Esb-Token': token } : undefined),
  autoUpload: (caseId: string, taskId: string, token?: string) =>
    req<unknown>('post', '/api/external/caseFile/autoUpload', { caseId, taskId },
      token ? { 'X-Esb-Token': token } : undefined),`;

content = content.replace(/  uploadImage: .*?\),/s, apiToAdd);
fs.writeFileSync(path, content);
