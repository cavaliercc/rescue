package com.rescue.service;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.rescue.dto.rescue.DispatchTechnicianRequest;
import com.rescue.dto.rescue.OrderCallbackDTO;
import com.rescue.dto.rescue.TechnicianActionRequest;
import com.rescue.entity.RescueCase;

public interface RescueCaseService {

    void handleOrderCallback(OrderCallbackDTO dto, String rawJson);

    Page<RescueCase> pageList(int page, int size, String keyword);

    RescueCase getDetail(String caseId);

    void agentAssign(String caseId, Integer rescueOrgId, String esbToken);

    void dispatchTechnician(String caseId, DispatchTechnicianRequest req, String esbToken);

    void technicianSign(String caseId, TechnicianActionRequest req, String esbToken);

    void technicianArrive(String caseId, TechnicianActionRequest req, String esbToken);

    void technicianStart(String caseId, TechnicianActionRequest req, String esbToken);

    void technicianComplete(String caseId, TechnicianActionRequest req, String esbToken);
}
