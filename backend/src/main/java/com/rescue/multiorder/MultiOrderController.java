package com.rescue.multiorder;

import com.rescue.agent.BatchSimulation;
import com.rescue.agent.SimOptions;
import com.rescue.dto.ApiResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/** 多订单发起（{@code page=order}）/ 多任务预派单（{@code page=predispatch}）的待发列表，每个登录用户一份 */
@RestController
@RequestMapping("/api/multi-order")
@RequiredArgsConstructor
public class MultiOrderController {

    private final MultiOrderService service;
    private final BatchSimulation batches;
    private final PreAcceptService accepts;

    public record SaveRequest(long rev, List<Map<String, Object>> rows) {
    }

    public record SendRequest(long rev, List<Map<String, Object>> rows, Map<String, Map<String, Object>> bodies, Integer intervalMs) {
    }

    /** {@code options} 见 {@link SimOptions} */
    public record SimulateRequest(List<String> caseIds, List<String> techs, Integer rescueOrgId, double speedKmh, int intervalSeconds,
                                  double randomDestKm, boolean autoTechnicianFlow, boolean uploadPhotos, Map<String, Object> options) {
    }

    public record PlanRequest(List<String> caseIds) {
    }

    public record AcceptRequest(List<PreAcceptService.Entry> entries, Integer intervalMs) {
    }

    @GetMapping("/{page}")
    public ApiResponse<Map<String, Object>> view(@PathVariable String page, @RequestParam(required = false) Long since, Authentication me) {
        return run(() -> service.view(me.getName(), page, since));
    }

    @PutMapping("/{page}")
    public ApiResponse<Map<String, Object>> save(@PathVariable String page, @RequestBody SaveRequest req, Authentication me) {
        return run(() -> service.save(me.getName(), page, req.rev(), req.rows()));
    }

    @PostMapping("/{page}/send")
    public ApiResponse<Map<String, Object>> send(@PathVariable String page, @RequestBody SendRequest req, Authentication me) {
        return run(() -> service.send(me.getName(), page, req.rev(), req.rows(), req.bodies(), req.intervalMs() == null ? 800 : req.intervalMs()));
    }

    @PostMapping("/{page}/stop")
    public ApiResponse<Map<String, Object>> stop(@PathVariable String page, Authentication me) {
        return run(() -> service.stop(me.getName(), page));
    }

    @PostMapping("/{page}/simulate")
    public ApiResponse<Map<String, Object>> simulate(@PathVariable String page, @RequestBody SimulateRequest q, Authentication me) {
        return run(() -> {
            require(q.caseIds() != null && !q.caseIds().isEmpty(), "没有要模拟的订单");
            require(q.caseIds().stream().allMatch(id -> id != null && id.matches("\\d{6,20}")), "订单号格式不对");
            require(q.techs() != null && !q.techs().isEmpty(), "至少选一位技师");
            require(q.speedKmh() >= 5 && q.speedKmh() <= 200, "速度要在 5~200 km/h 之间");
            require(q.intervalSeconds() >= 5 && q.intervalSeconds() <= 600, "上报间隔要在 5~600 秒之间");
            require(q.randomDestKm() >= 0.5 && q.randomDestKm() <= 100, "随机终点里程要在 0.5~100 km 之间");
            SimOptions o = SimOptions.of(q.options());
            require(o == null || o.vehId() == null || o.vehId().matches("\\d{1,9}"), "救援车辆ID 要填数字");
            return service.simulate(me.getName(), page, new BatchSimulation.Params(q.caseIds(), q.techs(), q.rescueOrgId(), q.speedKmh(),
                    q.intervalSeconds(), q.randomDestKm(), q.autoTechnicianFlow(), q.uploadPhotos(), null, null, 0, o));
        });
    }

    /** 预派单弹窗要的东西：各单预派给了哪几家、各家能派的技师、预计到达的选项（只读平台，单多时要几秒） */
    @PostMapping("/predispatch/accept/plan")
    public ApiResponse<Map<String, Object>> acceptPlan(@RequestBody PlanRequest q, Authentication me) {
        return run(() -> {
            require(q.caseIds() != null && !q.caseIds().isEmpty(), "没有要预派单的订单");
            require(q.caseIds().stream().allMatch(id -> id != null && id.matches("\\d{6,20}")), "订单号格式不对");
            return accepts.plan(me.getName(), q.caseIds());
        });
    }

    /** 替各家救援公司接单，在后台一条一条报 */
    @PostMapping("/predispatch/accept")
    public ApiResponse<Map<String, Object>> accept(@RequestBody AcceptRequest q, Authentication me) {
        return run(() -> service.accept(me.getName(), q.entries(), q.intervalMs() == null ? 500 : q.intervalMs()));
    }

    @PostMapping("/predispatch/accept/stop")
    public ApiResponse<Map<String, Object>> stopAccepting(Authentication me) {
        return run(() -> service.stopAccepting(me.getName()));
    }

    /** 能选来跑模拟的技师（第一次要登录几个账号，可能要几秒） */
    @GetMapping("/techs")
    public ApiResponse<List<Map<String, Object>>> techs() {
        return run(batches::techOptions);
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalArgumentException(message);
    }

    /** 说得清的问题按业务错误回，原因给用户看 */
    private static <T> ApiResponse<T> run(Supplier<T> body) {
        try {
            return ApiResponse.ok(body.get());
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ApiResponse.fail(e.getMessage());
        }
    }
}
