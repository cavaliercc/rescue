const fs = require('fs');

const path = 'backend/src/main/java/com/rescue/service/TaskService.java';
let content = fs.readFileSync(path, 'utf8');

// 1. In getStatus
content = content.replace(
    /public TaskStatus getStatus\(String taskId\) {[\s\S]*?return buildStatusFromCtx\(ctx\);\s*}/,
    `public TaskStatus getStatus(String taskId) {
        TaskContext ctx = activeTasks.get(taskId);
        if (ctx == null) {
            // maybe taskId is actually workId? Look up active tasks by workId
            for (TaskContext t : activeTasks.values()) {
                if (taskId.equals(t.getEntity().getWorkId())) {
                    return buildStatusFromCtx(t);
                }
            }

            // fallback to db (check both taskId and workId)
            RescueTask entity = taskMapper.selectOne(new LambdaQueryWrapper<RescueTask>()
                    .eq(RescueTask::getTaskId, taskId)
                    .or()
                    .eq(RescueTask::getWorkId, taskId)
                    .orderByDesc(RescueTask::getCreatedAt)
                    .last("LIMIT 1"));
            if (entity == null) {
                throw new IllegalArgumentException("任务不存在: " + taskId);
            }
            return buildStatusFromDb(entity);
        }
        return buildStatusFromCtx(ctx);
    }`
);

// 2. In getLogs
content = content.replace(
    /public Map<String, Object> getLogs\(String taskId, int page, int limit\) {[\s\S]*?if \(entity == null\) throw new IllegalArgumentException\("任务不存在: " \+ taskId\);/,
    `public Map<String, Object> getLogs(String taskId, int page, int limit) {
        TaskContext ctx = activeTasks.get(taskId);
        if (ctx == null) {
            // maybe taskId is actually workId?
            for (TaskContext t : activeTasks.values()) {
                if (taskId.equals(t.getEntity().getWorkId())) {
                    ctx = t;
                    break;
                }
            }
        }
        
        List<ReportLog> all;
        if (ctx != null) {
            all = new ArrayList<>(ctx.getLogs());
        } else {
            RescueTask entity = taskMapper.selectOne(new LambdaQueryWrapper<RescueTask>()
                    .eq(RescueTask::getTaskId, taskId)
                    .or()
                    .eq(RescueTask::getWorkId, taskId)
                    .orderByDesc(RescueTask::getCreatedAt)
                    .last("LIMIT 1"));
            if (entity == null) throw new IllegalArgumentException("任务不存在: " + taskId);`
);

// 3. In getActiveTask (used for pause/resume/stop)
content = content.replace(
    /private TaskContext getActiveTask\(String taskId\) {\s*TaskContext ctx = activeTasks\.get\(taskId\);\s*if \(ctx == null\) throw new IllegalArgumentException\("任务不活跃或不存在: " \+ taskId\);\s*return ctx;\s*}/,
    `private TaskContext getActiveTask(String taskId) {
        TaskContext ctx = activeTasks.get(taskId);
        if (ctx == null) {
            // try by workId
            for (TaskContext t : activeTasks.values()) {
                if (taskId.equals(t.getEntity().getWorkId())) {
                    ctx = t;
                    break;
                }
            }
        }
        if (ctx == null) throw new IllegalArgumentException("任务不活跃或不存在: " + taskId);
        return ctx;
    }`
);

fs.writeFileSync(path, content, 'utf8');
console.log('Patched TaskService.java');
