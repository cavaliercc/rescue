package com.rescue.agent;

import com.rescue.service.TaskService;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 后端重启后批量模拟接着排：已启动的接着等、正在启动的能找到任务就认领、找不到不重做、没启动的照常启动 */
class BatchResumeTest {

    private final Map<String, TaskService.TaskState> taskStates = new ConcurrentHashMap<>();
    private final List<String> started = new CopyOnWriteArrayList<>();
    private final List<Map<String, Object>> saved = new CopyOnWriteArrayList<>();

    private BatchSimulation build(List<Map<String, Object>> stored) {
        OrderSimulation sim = mock(OrderSimulation.class);
        TaskService tasks = mock(TaskService.class);
        when(sim.techOf("hu")).thenReturn(new OrderSimulation.Tech("hu", "101", "胡伟", "t1"));
        when(tasks.activeTaskIds(isNull(), anyString())).thenReturn(List.of());
        when(tasks.activeTaskIds(eq("B"), isNull())).thenReturn(List.of("TASK_B"));
        when(tasks.activeTaskIds(eq("C"), isNull())).thenReturn(List.of());
        when(tasks.getStatus(anyString())).thenAnswer(inv -> {
            TaskService.TaskStatus st = new TaskService.TaskStatus();
            String id = inv.getArgument(0);
            st.setTaskId(id);
            st.setState(taskStates.getOrDefault(id, TaskService.TaskState.running));
            st.setAutoTechnicianFlow(true);
            st.setCompleted(st.getState() == TaskService.TaskState.completed);
            return st;
        });
        when(sim.run(any(OrderSimulation.Params.class))).thenAnswer(inv -> {
            OrderSimulation.Params p = inv.getArgument(0);
            started.add(p.caseId());
            taskStates.put("TASK_" + p.caseId(), TaskService.TaskState.completed);
            return new OrderSimulation.Result("TASK_" + p.caseId(), "W", p.tech(), 10, 5.0, 5, true, true, true, List.of());
        });
        BatchStore store = mock(BatchStore.class);
        when(store.recent(any(Integer.class))).thenReturn(stored);
        doAnswer(inv -> { saved.add(inv.getArgument(3)); return null; })
                .when(store).save(anyString(), any(), anyBoolean(), anyMap());
        BatchSimulation b = new BatchSimulation(sim, tasks, 5, 10_000);
        b.setStore(store);
        return b;
    }

    private static Map<String, Object> item(String caseId, String state, String taskId) {
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("caseId", caseId);
        m.put("techKey", "hu");
        m.put("techName", "胡伟");
        m.put("bound", false);
        m.put("state", state);
        m.put("taskId", taskId);
        m.put("message", "");
        return m;
    }

    private static Map<String, Object> snapshot(List<Map<String, Object>> items, boolean finished) {
        Map<String, Object> params = new java.util.LinkedHashMap<>();
        params.put("caseIds", items.stream().map(i -> i.get("caseId")).toList());
        params.put("techs", List.of("hu"));
        params.put("rescueOrgId", null);
        params.put("speedKmh", 60.0);
        params.put("intervalSeconds", 30);
        params.put("randomDestKm", 5.0);
        params.put("autoTechnicianFlow", true);
        params.put("uploadPhotos", true);
        params.put("stopAfter", null);
        params.put("settleStopAt", null);
        params.put("maxRouteKm", 0.0);
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("id", "BATCH_x");
        m.put("owner", "admin");
        m.put("createdAt", "2026-12-02 10:00:00");
        m.put("finishedAt", finished ? "2026-12-02 10:30:00" : null);
        m.put("stopRequested", false);
        m.put("params", params);
        m.put("items", new ArrayList<>(items));
        return m;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> states(Map<String, Object> status) {
        Map<String, String> out = new java.util.LinkedHashMap<>();
        for (Map<String, Object> row : (List<Map<String, Object>>) status.get("items")) {
            out.put((String) row.get("caseId"), (String) row.get("state"));
        }
        return out;
    }

    @Test
    void anUnfinishedBatchCarriesOnAfterARestart() throws Exception {
        taskStates.put("TASK_A", TaskService.TaskState.completed);
        taskStates.put("TASK_B", TaskService.TaskState.completed);
        BatchSimulation b = build(List.of(snapshot(List.of(
                item("Z", "DONE", "TASK_Z"),
                item("A", "RUNNING", "TASK_A"),
                item("B", "STARTING", null),
                item("C", "STARTING", null),
                item("D", "WAITING", null)), false)));

        b.resumeSaved();
        for (int i = 0; i < 400 && !"finished".equals(b.status("BATCH_x").get("state")); i++) Thread.sleep(10);

        Map<String, Object> st = b.status("BATCH_x");
        assertEquals("finished", st.get("state"));
        assertEquals(Map.of("Z", "done", "A", "done", "B", "done", "C", "failed", "D", "done"), states(st));
        assertEquals(List.of("D"), started, "只启动没启动过的；正在启动的不重做");
        // 状态先变 finished（workersLeft 归零）、随后才落库，等一下最后那次写入
        for (int i = 0; i < 200 && saved.get(saved.size() - 1).get("finishedAt") == null; i++) Thread.sleep(10);
        assertTrue(saved.get(saved.size() - 1).get("finishedAt") != null, "结束也落库");
    }

    @Test
    void finishedBatchesAreReadBackForStatusButNotRerun() {
        BatchSimulation b = build(List.of(snapshot(List.of(item("A", "DONE", "TASK_A"), item("B", "FAILED", null)), true)));
        b.resumeSaved();
        assertEquals("finished", b.status("BATCH_x").get("state"));
        assertEquals(null, b.activeBatch(), "已结束的批次不挡新批次");
        assertTrue(started.isEmpty());
    }

    @Test
    void aSnapshotRoundTrips() {
        Map<String, Object> m = snapshot(List.of(item("A", "RUNNING", "TASK_A"), item("B", "WAITING", null)), false);
        BatchSimulation.Batch batch = BatchSimulation.fromSnapshot(m);
        assertEquals(m, BatchSimulation.snapshot(batch));
    }
}
