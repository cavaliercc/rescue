const fs = require('fs');
const file = 'backend/src/main/java/com/rescue/service/TaskService.java';
let code = fs.readFileSync(file, 'utf8');

// Add getActiveTaskIdByCaseId method
const methodTemplate = `
    public String getActiveTaskIdByCaseId(String caseId) {
        if (caseId == null || caseId.isBlank()) return null;
        
        // 1. Search in active in-memory tasks
        for (TaskContext ctx : activeTasks.values()) {
            if (caseId.equals(ctx.getEntity().getCaseId()) &&
                (ctx.getState() == TaskState.running || ctx.getState() == TaskState.paused)) {
                return ctx.getEntity().getTaskId();
            }
        }
        
        // 2. Fallback to DB query
        RescueTask dbTask = taskMapper.selectOne(
            new LambdaQueryWrapper<RescueTask>()
                .eq(RescueTask::getCaseId, caseId)
                .in(RescueTask::getStatus, Arrays.asList("running", "paused"))
                .orderByDesc(RescueTask::getCreatedAt)
                .last("LIMIT 1")
        );
        
        if (dbTask != null) {
            return dbTask.getTaskId();
        }
        return null;
    }

    // ── Internal ─────────────────────────────────────────────────────────────`;

if (!code.includes('getActiveTaskIdByCaseId')) {
    code = code.replace('// ── Internal ─────────────────────────────────────────────────────────────', methodTemplate);
    fs.writeFileSync(file, code, 'utf8');
    console.log('TaskService patched successfully');
} else {
    console.log('TaskService already has getActiveTaskIdByCaseId');
}
