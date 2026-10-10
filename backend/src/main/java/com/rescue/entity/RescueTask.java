package com.rescue.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("rescue_task")
public class RescueTask {
    @TableId(type = IdType.AUTO)
    private Long id;
    
    private String taskId;
    private String caseId;
    private String workId;
    private String status;
    private Integer currentPointIndex;
    private Integer intervalSeconds;
    private String routePointsJson;
    private String logsJson;
    
    private Boolean autoTechnicianFlow;
    /** 技师流程跑完（jisComplete 成功）后自动上传现场照片 */
    private Boolean uploadPhotos;
    private Boolean signed;
    private Boolean arrived;
    private Boolean started;
    private Boolean completed;
    
    private String jisId;
    private String jisName;
    private String vehId;
    private String vehNo;
    private String companyName;
    private Integer companyId;
    private String appVersion;
    private String esbToken;

    /** 订单的服务类型（rescueType）与救援项目名称，模拟报备匹配场景 / 渲染模板用 */
    private Integer rescueType;
    private String rescueCategoryName;

    /** 模拟报备：命中的场景（空 = 本任务不报备）、触发阶段、供应商说明文字、录入值、是否同步平台 */
    private Long reportSceneId;
    private String reportTrigger;
    private String reportRemark;
    private String reportInputValue;
    /** 补贴类报备的补贴子类型 / 预估里程，空则提交时随机 */
    private Integer reportSubType;
    private Double reportMile;
    private Boolean reportSyncPlatform;
    private Boolean reportDone;
    private Long reportRecordId;
    /** 场景名 / 未命中原因等给前端看的一句话 */
    private String reportMessage;
    
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
