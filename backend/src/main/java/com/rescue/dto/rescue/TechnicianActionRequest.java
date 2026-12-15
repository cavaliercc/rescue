package com.rescue.dto.rescue;

import lombok.Data;

@Data
public class TechnicianActionRequest {

    private String taskId;

    private String handleUserId;

    private String handleOrgId;
    private String handleUserName;
    private String handleMethod;

    /** 高德坐标（GCJ-02）；发给平台前在 {@code ExternalRescueApiService} 里转成 WGS-84 */
    private Double rescueRealAddressLat;
    private Double rescueRealAddressLon;

    private Integer rescueReason;
    private String rescueType;
    private Integer rescueVehId = 0;
    private Integer roadType = 0;
    private Integer waitTimelenMin = 0;
    private Integer dragFloorNum = 0;
    private Integer wheelGroupNum = 0;
    private Integer estArrDur = 0;
    private Integer carOwnerObjection = 0;
    private Integer caseFromOrgId;
    private Integer dataTransMethod = 1;
    private String appVersion = "android app v3.9.9";
    private String version = "3.9.9";
    private String deviceToken;
}
