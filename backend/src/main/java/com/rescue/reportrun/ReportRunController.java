package com.rescue.reportrun;

import com.rescue.dto.ApiResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/** 「报备用例批量」（{@code kind=cases}）和「新增报备」（{@code kind=add}）的后台运行，每人只看得到自己的。见 {@link ReportRunService} */
@RestController
@RequestMapping("/api/report-runs")
@RequiredArgsConstructor
public class ReportRunController {

    private final ReportRunService service;

    /** {@code file} 是原表的 base64；{@code sources} 是页面从表里读出来的用例 */
    public record UploadRequest(String fileName, byte[] file, List<ReportRun.Source> sources) {
    }

    public record StartRequest(Integer rescueOrgId, Boolean syncPlatform, boolean retryFailed) {
    }

    @GetMapping
    public ApiResponse<List<Map<String, Object>>> list(@RequestParam String kind, Authentication me) {
        return run(() -> service.list(me.getName(), kind));
    }

    @PostMapping("/cases")
    public ApiResponse<Map<String, Object>> upload(@RequestBody UploadRequest q, Authentication me) {
        return run(() -> service.upload(me.getName(), q.fileName(), q.file(), q.sources()));
    }

    @PostMapping("/add")
    public ApiResponse<Map<String, Object>> add(@RequestBody ReportRunService.AddRequest q, Authentication me) {
        return run(() -> service.add(me.getName(), q));
    }

    @GetMapping("/{id}")
    public ApiResponse<Map<String, Object>> view(@PathVariable String id, @RequestParam(required = false) Long since, Authentication me) {
        return run(() -> service.view(me.getName(), id, since));
    }

    /** 上传的原表（base64），页面把结果写进去给人下载 */
    @GetMapping("/{id}/file")
    public ApiResponse<byte[]> file(@PathVariable String id, Authentication me) {
        return run(() -> service.file(me.getName(), id));
    }

    @PostMapping("/{id}/start")
    public ApiResponse<Map<String, Object>> start(@PathVariable String id, @RequestBody StartRequest q, Authentication me) {
        return run(() -> service.start(me.getName(), id, q.rescueOrgId(), q.syncPlatform(), q.retryFailed()));
    }

    @PostMapping("/{id}/stop")
    public ApiResponse<Map<String, Object>> stop(@PathVariable String id, Authentication me) {
        return run(() -> service.stop(me.getName(), id));
    }

    @PostMapping("/{id}/cancel-orders")
    public ApiResponse<Map<String, Object>> cancelOrders(@PathVariable String id, Authentication me) {
        return run(() -> service.cancelOrders(me.getName(), id));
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
