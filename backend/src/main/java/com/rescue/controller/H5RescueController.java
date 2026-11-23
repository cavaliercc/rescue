package com.rescue.controller;

import com.rescue.dto.ApiResponse;
import com.rescue.service.H5RescueApiService;
import lombok.RequiredArgsConstructor;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;

import jakarta.servlet.http.HttpServletRequest;
import java.util.HashMap;
import java.util.Map;

/**
 * H5 模拟的坐席侧准备接口代理：生成技师 H5 链接、改派成线下技师、发送短信验证码、看订单。
 * 技师四步 / 位置上报不在这里——它们由 {@link com.rescue.service.TaskService} 的 H5 通道在跑任务时调。
 */
@RestController
@RequestMapping("/api/external/h5")
@RequiredArgsConstructor
public class H5RescueController {

    private final H5RescueApiService h5Api;

    private String token(HttpServletRequest request) {
        String t = request.getHeader("X-Esb-Token");
        return StringUtils.hasText(t) ? t : null;
    }

    /** 生成技师 H5 链接，返回链接里的 id（后续模拟都用它） */
    @PostMapping("/gen-link")
    public ApiResponse<Map<String, Object>> genLink(@RequestBody Map<String, Object> body, HttpServletRequest request) {
        int rescueType = asInt(body.get("rescueType"), 1);
        String caseId = String.valueOf(body.get("caseId"));
        int caseFromOrgId = asInt(body.get("caseFromOrgId"), 0);
        int caseToOrgId = asInt(body.get("caseToOrgId"), 0);
        String id = h5Api.genH5Link(rescueType, caseId, caseFromOrgId, caseToOrgId, token(request));
        Map<String, Object> result = new HashMap<>();
        result.put("id", id);
        return ApiResponse.ok(result);
    }

    /**
     * 改派成「线下技师」（executeFlag=3），H5 才认这单。
     * 带 taskId = 改调（orgDispatchUpdate），不带 = 首调（supplierDispatchExecutive）。
     */
    @PostMapping("/offline-dispatch")
    public ApiResponse<Map<String, Object>> offlineDispatch(@RequestBody Map<String, Object> body, HttpServletRequest request) {
        boolean change = StringUtils.hasText(objToStr(body.get("taskId")));
        Map<String, Object> resp = h5Api.offlineDispatch(new HashMap<>(body), change, token(request));
        return ApiResponse.ok(resp);
    }

    /** 发送短信验证码，返回 sno */
    @PostMapping("/send-code")
    public ApiResponse<Map<String, Object>> sendCode(@RequestBody Map<String, Object> body) {
        String phone = String.valueOf(body.get("mobilePhone"));
        String sno = h5Api.sendVerifyCode(phone);
        Map<String, Object> result = new HashMap<>();
        result.put("sno", sno);
        return ApiResponse.ok(result);
    }

    /** H5 视角的订单信息（可选，用于页面核对链接是否已可用） */
    @GetMapping("/order-info/{h5Id}")
    public ApiResponse<Map<String, Object>> orderInfo(@PathVariable String h5Id) {
        return ApiResponse.ok(h5Api.getOrderInfo(h5Id));
    }

    private static int asInt(Object v, int dft) {
        if (v instanceof Number n) return n.intValue();
        if (v instanceof String s && !s.isBlank()) {
            try { return Integer.parseInt(s.trim()); } catch (NumberFormatException ignored) {}
        }
        return dft;
    }

    private static String objToStr(Object v) {
        return v == null ? null : String.valueOf(v);
    }
}
