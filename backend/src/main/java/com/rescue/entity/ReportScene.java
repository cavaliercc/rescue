package com.rescue.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 报备场景：挂在二级分类下，决定供应商提交这类报备后系统怎么处理。
 * 适用范围由救援来源（sourceMode + sourceOrgIdsJson）和服务类型（serviceTypesJson）共同决定。
 */
@Data
@TableName("report_scene")
public class ReportScene {
    @TableId(type = IdType.AUTO)
    private Long id;
    /** 所属二级分类 */
    private Long categoryId;
    private String name;
    /** all=全部来源 include=适用客户 exclude=排除客户 */
    private String sourceMode;
    /** 适用/排除的客户（caseFromOrgId）数组 JSON，如 [1069,1057] */
    private String sourceOrgIdsJson;
    /** 服务类型（rescueType）数组 JSON，空数组 = 全部；0=事故 1=故障 2=代为驾驶 */
    private String serviceTypesJson;
    /** none / customer / book_time / subsidy / crane_quote / trap_bargain */
    private String inputType;
    /** 供应商提交后系统自动回复的沟通内容 */
    private String systemReply;
    /** 是否报备客户（向甲方报备） */
    private Boolean notifyCustomer;
    /** 报备客户模板，notifyCustomer=true 时按它生成报备信息 */
    private String customerTemplate;
    /** 客服是否介入：介入则生成客服沟通异常 */
    private Boolean csIntervene;
    /** 同步到平台时的 remarkType（平台值班记录类型），空则用 8=沟通 */
    private Integer platformRemarkType;
    /** 备注：机构控制说明、客服相关操作等 */
    private String note;
    private Integer sortNo;
    private Boolean enabled;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
