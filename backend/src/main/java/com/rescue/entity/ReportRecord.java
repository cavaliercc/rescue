package com.rescue.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 一次模拟报备的结果：供应商提交了什么、系统回了什么、有没有报备客户、客服要不要介入。 */
@Data
@TableName("report_record")
public class ReportRecord {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String taskId;
    private String caseId;
    private String workId;
    private Long sceneId;
    /** 一级 / 二级 / 场景 */
    private String scenePath;
    /** start / signed / arrived / started / completed / manual */
    private String triggerStage;
    private String inputType;
    /** 预约时间、补贴金额、报价等录入值（按 inputType 解释） */
    private String inputValue;
    /** 供应商提交的说明文字（完整报备内容） */
    private String remark;
    private String systemReply;
    private Boolean notifyCustomer;
    /** 按模板生成的报备客户信息 */
    private String customerMessage;
    private Boolean csIntervene;
    /** 客服沟通异常内容 */
    private String csAbnormal;
    /** recorded=已记录 cs_pending=待客服处理 cs_handled=客服已处理 */
    private String status;
    private Boolean platformSync;
    private String platformResult;
    private String vehNo;
    private String jisName;
    private String rescueCategoryName;
    private Integer caseFromOrgId;
    private Integer rescueType;
    private LocalDateTime createdAt;
    private LocalDateTime handledAt;
}
