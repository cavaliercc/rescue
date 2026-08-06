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
    
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
