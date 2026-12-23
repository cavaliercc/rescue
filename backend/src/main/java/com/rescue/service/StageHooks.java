package com.rescue.service;

import com.rescue.entity.RescueTask;
import lombok.extern.slf4j.Slf4j;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 步骤钩子（如 AI助手的「到达时报备」）：登记、到那一步时取走执行。由 {@link TaskService} 建 */
@Slf4j
class StageHooks {

    /** 钩子存哪：线上是 task_stage_hook 表（重启不丢），单测 / 没有库时是内存 */
    private StageHookStore hookStore = new StageHookStore.Memory();
    /** kind → 处理者；处理者构造时自己登记（见 {@link StageHookHandler}） */
    private final Map<String, StageHookHandler> hookHandlers = new ConcurrentHashMap<>();
    private final ExecutorService hookPool = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "task-stage-hook");
        t.setDaemon(true);
        return t;
    });

    void setHookStore(StageHookStore hookStore) {
        this.hookStore = hookStore;
    }

    void register(StageHookHandler handler) {
        hookHandlers.put(handler.kind(), handler);
    }

    /**
     * 技师步骤成功后跑一次的钩子（signed / arrived / started / completed），异步执行，结果写进任务状态的 {@code stageNote}。
     * 钩子只存 kind + payload（落库），后端重启后照样在那一步触发。注册时那一步已经过了（签收在 {@link TaskService#start} 里同步做完）就马上跑。
     */
    void add(TaskContext ctx, String stage, String kind, String payload) {
        if (!hookHandlers.containsKey(kind)) throw new IllegalArgumentException("没有这种步骤钩子：" + kind);
        RescueTask e = ctx.getEntity();
        boolean passed = switch (stage) {
            case "signed" -> Boolean.TRUE.equals(e.getSigned());
            case "arrived" -> Boolean.TRUE.equals(e.getArrived());
            case "started" -> Boolean.TRUE.equals(e.getStarted());
            case "completed" -> Boolean.TRUE.equals(e.getCompleted());
            default -> throw new IllegalArgumentException("没有这个步骤：" + stage);
        };
        String waiting = "等走到「" + stageLabel(stage) + "」";
        hookStore.add(e.getTaskId(), stage, kind, payload, waiting);
        if (passed) {
            run(ctx, stage);
        } else {
            ctx.setStageNote(waiting);
        }
    }

    /** 把这一步登记的钩子逐个取走执行（取走是原子的，每个只跑一次） */
    void run(TaskContext ctx, String stage) {
        StageHookStore.Hook hook;
        while ((hook = hookStore.claim(ctx.getEntity().getTaskId(), stage)) != null) {
            runHook(ctx, hook);
        }
    }

    private void runHook(TaskContext ctx, StageHookStore.Hook hook) {
        String label = stageLabel(hook.stage());
        StageHookHandler handler = hookHandlers.get(hook.kind());
        if (handler == null) {
            String note = label + "后：没有「" + hook.kind() + "」的处理者，没有执行";
            ctx.setStageNote(note);
            hookStore.note(hook.id(), note, true);
            log.warn("[hook] 任务 {} {}", ctx.getEntity().getTaskId(), note);
            return;
        }
        String running = label + "后：执行中…";
        ctx.setStageNote(running);
        hookStore.note(hook.id(), running, false);
        hookPool.submit(() -> {
            String note;
            try {
                note = handler.run(hook.payload());
            } catch (RuntimeException ex) {
                note = "失败：" + ex.getMessage();
            }
            String text = label + "后：" + note;
            ctx.setStageNote(text);
            hookStore.note(hook.id(), text, true);
            log.info("[hook] 任务 {} {} 钩子：{}", ctx.getEntity().getTaskId(), hook.stage(), note);
        });
    }

    private static String stageLabel(String stage) {
        return switch (stage) {
            case "signed" -> "签收";
            case "arrived" -> "到达";
            case "started" -> "开始";
            case "completed" -> "完成";
            default -> stage;
        };
    }

    /** 这个任务最近一条钩子提示；重启后恢复进度卡上的说明用 */
    String latestNote(String taskId) {
        return hookStore.latestNote(taskId);
    }

}
