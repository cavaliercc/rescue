const fs = require('fs');

// 1. Update TaskService.java
const taskServiceFile = 'backend/src/main/java/com/rescue/service/TaskService.java';
let tsCode = fs.readFileSync(taskServiceFile, 'utf8');

const activeTaskIdRegex = /public String getActiveTaskIdByCaseId\(String caseId\) \{[\s\S]*?return null;\n    \}/;
const activeTaskIdReplacement = `public String getActiveWorkIdByCaseId(String caseId) {
        if (caseId == null || caseId.isBlank()) return null;
        
        // 1. Search in active in-memory tasks
        for (TaskContext ctx : activeTasks.values()) {
            if (caseId.equals(ctx.getEntity().getCaseId()) &&
                (ctx.getState() == TaskState.running || ctx.getState() == TaskState.paused)) {
                return ctx.getEntity().getWorkId();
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
            return dbTask.getWorkId();
        }
        return null;
    }`;

if (tsCode.includes('getActiveTaskIdByCaseId')) {
    tsCode = tsCode.replace(activeTaskIdRegex, activeTaskIdReplacement);
    fs.writeFileSync(taskServiceFile, tsCode, 'utf8');
    console.log('TaskService updated to return workId.');
}

// 2. Update ExternalOrderController.java
const controllerFile = 'backend/src/main/java/com/rescue/controller/ExternalOrderController.java';
let ctrlCode = fs.readFileSync(controllerFile, 'utf8');

const controllerUploadRegex = /String taskId = taskService\.getActiveTaskIdByCaseId\(caseId\);\s*if \(taskId == null\) \{\s*\/\/ fallback to request body if not found in active tasks\s*taskId = body\.get\("taskId"\);\s*\}\s*if \(taskId == null\) \{\s*return ApiResponse\.fail\("当前 case 没有活跃的模拟任务，且未提供 taskId"\);\s*\}/;

const controllerUploadReplacement = `String taskId = taskService.getActiveWorkIdByCaseId(caseId);
        if (taskId == null) {
            // fallback to request body if not found in active tasks
            taskId = body.get("taskId");
        }
        
        log.info("AutoUpload triggered for caseId: {}, resolved external taskId(workId): {}", caseId, taskId);

        if (taskId == null) {
            return ApiResponse.fail("当前 case 没有活跃的模拟任务，且未提供 taskId (workId)");
        }`;

if (ctrlCode.includes('getActiveTaskIdByCaseId')) {
    ctrlCode = ctrlCode.replace(controllerUploadRegex, controllerUploadReplacement);
    fs.writeFileSync(controllerFile, ctrlCode, 'utf8');
    console.log('ExternalOrderController updated to use workId and log it.');
}

