package com.rescue.dto.task;

import lombok.Data;

import java.util.List;
import java.util.Map;

@Data
public class TaskStartRequest {
    private String caseId;
    private String workId;
    private CoordPoint origin;
    private CoordPoint destination;
    private double speed;
    private int interval;

    // GPS position reporting fields
    private String jisId;
    private String jisName;
    private String vehId;
    private String vehNo;
    private String companyName;
    private Integer companyId;
    private String appVersion;
    private String esbToken;

    // H5 模拟：技师走 H5 页面接口（而非 App token）
    /** APP（默认）/ H5 */
    private String channel;
    /** genH5Link 链接里的 id（H5 必填） */
    private String h5Id;
    /** 技师手机号（H5 签收 / 发验证码用） */
    private String jisPhone;
    /** H5 签收用的短信验证码 + 其 sno（只在启动签收那一次用，不入库） */
    private String verifyCode;
    private String sno;

    private Boolean autoTechnicianFlow;
    private Boolean uploadPhotos;
    /** 自动技师流程停在哪一步：signed / arrived / started；空或 completed = 走到完成 */
    private String stopAfter;
    /** 小鹏多项目拆单的工单号（订单详情的 workId）：带上就在签收 / 到达 / 开始前查平台联动，见 XpengLink */
    private String linkGroup;

    // 订单信息（模拟报备匹配场景 / 渲染报备客户模板用）
    private Integer rescueType;
    private String rescueCategoryName;

    // 模拟报备：指定场景，或给一个类型（一级/二级，空 = 全部）让后端按来源/服务类型匹配
    private Boolean reportEnabled;
    private Long reportSceneId;
    private Long reportCategoryId;
    private Boolean reportRandom;
    /** start / signed / arrived / started / completed */
    private String reportTrigger;
    private String reportRemark;
    private String reportInputValue;
    /** 补贴类：补贴子类型（平台 AllowanceSubType 的 key）与预估里程（公里），空则随机 */
    private Integer reportSubType;
    private Double reportMile;
    private Boolean reportSyncPlatform;

    /** 从请求体里读模拟报备的参数（键名和字段名一致）；单任务启动和多订单发起页的批量模拟共用 */
    public void readReport(Map<String, Object> body) {
        reportEnabled = Boolean.TRUE.equals(body.get("reportEnabled"));
        reportSceneId = body.get("reportSceneId") instanceof Number n ? n.longValue() : null;
        reportCategoryId = body.get("reportCategoryId") instanceof Number n ? n.longValue() : null;
        reportRandom = Boolean.TRUE.equals(body.get("reportRandom"));
        reportTrigger = (String) body.get("reportTrigger");
        reportRemark = (String) body.get("reportRemark");
        reportInputValue = (String) body.get("reportInputValue");
        reportSubType = body.get("reportSubType") instanceof Number n ? n.intValue() : null;
        reportMile = body.get("reportMile") instanceof Number n ? n.doubleValue() : null;
        reportSyncPlatform = Boolean.TRUE.equals(body.get("reportSyncPlatform"));
    }

    @Data
    public static class CoordPoint {
        private String address;
        private String lon;
        private String lat;
    }
}
