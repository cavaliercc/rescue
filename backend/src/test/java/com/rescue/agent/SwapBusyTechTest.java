package com.rescue.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rescue.service.TaskService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 没点名技师、默认那位在平台上被占着：自动换一位空着的（先 App 账号，再客服代点的技师） */
class SwapBusyTechTest {

    private OrderSimulation sim;
    private TechBusy busy;
    private TaskService tasks;
    private RescueAgentTools tools;
    private final OrderSimulation.Tech hu = new OrderSimulation.Tech("hu", "101", "胡伟", null);
    private final OrderSimulation.Tech chen = new OrderSimulation.Tech("chen", "102", "陈", null);
    private final OrderSimulation.Tech wang = new OrderSimulation.Tech("555", "555", "技师王", null);
    private final TechBusy.Holding held = new TechBusy.Holding("OTHER", "救援中", "拖车", "W0", 32, "已到达", true, "", List.of());

    @BeforeEach
    void setUp() {
        sim = mock(OrderSimulation.class);
        busy = mock(TechBusy.class);
        tasks = mock(TaskService.class);
        tools = build(tasks, sim, busy);
        when(sim.candidates()).thenReturn(List.of(hu, chen, wang));
        when(sim.candidatesFor(anyInt())).thenReturn(List.of(hu, chen, wang));
        when(tasks.activeTaskIds(isNull(), anyString())).thenReturn(List.of());
        when(busy.blockingFor(anyString(), anyInt())).thenReturn(List.of());
    }

    /** 只填用得到的依赖，其余传 null（按类型填，构造器加参数时不用跟着改） */
    private static RescueAgentTools build(Object... deps) {
        try {
            java.lang.reflect.Constructor<?> c = RescueAgentTools.class.getConstructors()[0];
            Object[] args = new Object[c.getParameterCount()];
            for (int i = 0; i < args.length; i++) {
                Class<?> t = c.getParameterTypes()[i];
                if (t == ObjectMapper.class) args[i] = new ObjectMapper();
                for (Object d : deps) if (t.isInstance(d)) args[i] = d;
            }
            return (RescueAgentTools) c.newInstance(args);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private OrderSimulation.Plan plan(String tech, OrderSimulation.Tech chosen, boolean needDispatch) {
        OrderSimulation.Params p = new OrderSimulation.Params("C1", tech, null, 60, 30, 5, true, true, 20, null);
        return new OrderSimulation.Plan(p, Map.of("caseStatus", 0), "", "", chosen, true, 1057, needDispatch, "", "不指定",
                null, null, "", new ArrayList<>(), null);
    }

    @Test
    void aBusyDefaultTechnicianIsSwappedForTheNextFreeOne() {
        when(busy.blockingFor("101", 14)).thenReturn(List.of(held));
        when(busy.blockingFor("102", 14)).thenReturn(List.of(held));
        when(sim.check(any())).thenAnswer(inv -> plan(((OrderSimulation.Params) inv.getArgument(0)).tech(), wang, true));

        OrderSimulation.Plan out = tools.swapBusyTech(plan(null, hu, true));

        assertEquals("555", out.params().tech(), "胡伟、陈都被占，换成技师王");
        assertTrue(out.warnings().get(0).contains("自动换成 技师王"), out.warnings().toString());
    }

    @Test
    void aNamedTechnicianOrAnAlreadyDispatchedOrderIsLeftAlone() {
        when(busy.blockingFor("101", 14)).thenReturn(List.of(held));
        OrderSimulation.Plan named = plan("hu", hu, true);
        assertSame(named, tools.swapBusyTech(named));
        OrderSimulation.Plan dispatched = plan(null, hu, false);
        assertSame(dispatched, tools.swapBusyTech(dispatched));
        OrderSimulation.Plan free = plan(null, chen, true);
        assertSame(free, tools.swapBusyTech(free));
        verify(sim, never()).check(any());
    }

    private PendingActions.Proposal simulate(Map<String, Object> args) {
        return (PendingActions.Proposal) tools.all().stream().filter(t -> t.name().equals("simulate_order")).findFirst().orElseThrow()
                .handler().apply(args);
    }

    @Test
    void aNamedBannedTechnicianIsNotSwappedButTheFreeOnesAreSuggested() {
        when(busy.prefetch(anyInt())).thenReturn(java.util.concurrent.CompletableFuture.completedFuture(null));
        when(busy.blockingFor("102", 14)).thenReturn(List.of(held));
        when(sim.plan(any())).thenReturn(plan("hu", hu, true));
        when(sim.run(any(), any())).thenThrow(new OrderSimulation.TechBannedException("胡伟 调度不了", hu, List.of(), null));

        PendingActions.Proposal card = simulate(Map.of("caseId", "2612222700001", "tech", "胡伟"));
        IllegalStateException e = org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () -> card.executor().get());

        assertTrue(e.getMessage().contains("没有自动换人") && e.getMessage().contains("技师王"), e.getMessage());
        assertTrue(!e.getMessage().contains("陈"), "陈在平台上有活，不推荐：" + e.getMessage());
        verify(sim, never()).runSwapping(any(), any(), any());
    }

    @Test
    void withoutANamedTechnicianTheCardSaysHeMayBeSwapped() {
        when(busy.prefetch(anyInt())).thenReturn(java.util.concurrent.CompletableFuture.completedFuture(null));
        when(sim.plan(any())).thenReturn(plan(null, hu, true));
        PendingActions.Proposal card = simulate(Map.of("caseId", "2612222700001"));
        assertTrue(card.summary().contains("自动换同公司下一位空闲的"), card.summary());
        card.executor().get();
        verify(sim).runSwapping(any(), any(), any());
    }
}
