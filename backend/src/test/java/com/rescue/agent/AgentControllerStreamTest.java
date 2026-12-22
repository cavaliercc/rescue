package com.rescue.agent;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 流式对话在另一个线程里跑，免确认的写操作也在那里执行：发起人不能丢，否则「跑完提醒」没人收得到 */
class AgentControllerStreamTest {

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void theLoggedInUserIsKnownInsideTheStreamThread() throws Exception {
        AgentService service = mock(AgentService.class);
        CompletableFuture<String> user = new CompletableFuture<>();
        when(service.chat(any(), any(), anyBoolean(), any())).thenAnswer(inv -> {
            user.complete(AgentController.currentUser());
            return new AgentService.Reply("好", List.of(), List.of());
        });
        AgentController controller = controller(service);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("admin", null, List.of()));

        controller.chatStream(Map.of("messages", List.of()), new MockHttpServletResponse());

        assertEquals("admin", user.get(5, TimeUnit.SECONDS));
    }

    private static AgentController controller(AgentService service) throws Exception {
        var ctor = AgentController.class.getDeclaredConstructors()[0];
        Object[] args = java.util.Arrays.stream(ctor.getParameterTypes())
                .map(t -> t == AgentService.class ? service : mock(t)).toArray();
        ctor.setAccessible(true);
        return (AgentController) ctor.newInstance(args);
    }
}
