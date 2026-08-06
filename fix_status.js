const fs = require('fs');
const path = '/root/.openclaw/workspace-coding/rescue/backend/src/main/java/com/rescue/service/TaskService.java';
let code = fs.readFileSync(path, 'utf8');

// The code looks correct, let's verify what we have locally.
console.log(code.includes('public TaskStatus getStatus(String taskId)'));
