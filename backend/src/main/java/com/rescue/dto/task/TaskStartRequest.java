package com.rescue.dto.task;

import lombok.Data;

import java.util.List;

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

    private Boolean autoTechnicianFlow;
    private Boolean uploadPhotos;

    @Data
    public static class CoordPoint {
        private String address;
        private String lon;
        private String lat;
    }
}
