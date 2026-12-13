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
    /** 自动技师流程走到哪一步就收尾：signed / arrived / started；空 = 走到完成（rescue_task.stop_after，启动时自动加列） */
    private String stopAfter;
    /** 小鹏多项目拆单：所属小鹏工单号（订单详情的 workId），空 = 不是这类单；签收 / 到达前查平台联动（rescue_task.link_group，启动时自动加列） */
    private String linkGroup;
    /** 联动探测记录，一步一行（rescue_task.link_note） */
    private String linkNote;
    
    private String jisId;
    private String jisName;
    private String vehId;
    private String vehNo;
    private String companyName;
    private Integer companyId;
    private String appVersion;
    private String esbToken;

    /** 通道：APP（技师 App token，默认）/ H5（技师 H5 链接 + 设备号 + 短信验证码） */
    private String channel;
    /** genH5Link 返回链接里的 id，H5 全部接口都用它 */
    private String h5Id;
    /** 任务级设备号（签收时绑定，之后每步 checkCaseIdDeviceNumber 都用它） */
    private String deviceNumber;
    /** 技师手机号（H5 签收 / 发验证码用） */
    private String jisPhone;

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
    /** 这次模拟替技师自动上了班，结束时要恢复成未上班；恢复成功就清掉（服务重启后靠它接着恢复） */
    private Boolean dutyRestore;
    private Long reportRecordId;
    /** 场景名 / 未命中原因等给前端看的一句话 */
    private String reportMessage;
    
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
