package com.rescue.agent;

import tools.jackson.databind.ObjectMapper;
import com.rescue.controller.ExternalAuthController;
import com.rescue.controller.ExternalOrderController;
import com.rescue.controller.ProblemReportCfgController;
import com.rescue.controller.ReportController;
import com.rescue.service.ReportSimulationService;
import com.rescue.service.TaskService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 给大模型的工具。只读的直接执行；写操作（{@code write=true}）的 handler 只做预检并返回
 * {@link PendingActions.Proposal}，用户在页面上确认后才执行。
 * 只读工具直接调现有 controller / service 的 Java 方法（不绕 HTTP），
 * 所以坐席 token 的自动补齐、401 重登、手动令牌这些逻辑和页面上一模一样。
 * 每一族工具一个类（{@link ToolFamily}），这里只负责接线和拼顺序。
 */
@Component
public class RescueAgentTools {

    private final ExternalOrderController orders;
    private final ExternalAuthController auth;
    private final TaskService taskService;
    private final ReportController reports;
    private final ProblemReportCfgController reportCfg;
    private final ReportSimulationService reportSimulation;
    private final OrderSimulation simulation;
    private final OrderCreation creation;
    private final BatchSimulation batches;
    private final ReportFiling reportFiling;
    private final ActionLog actionLog;
    private final OrderResume resume;
    private final OrderClosing closing;
    private final TechBusy techBusy;
    private final OrderDispatch dispatch;
    private final OrderOperations operations;
    private final OrderAudit audit;
    private final OrderCheck check;
    private final OrderDuty duty;
    private final OrderRespond respond;
    private final ObjectMapper mapper;

    public RescueAgentTools(ExternalOrderController orders,
                            ExternalAuthController auth,
                            TaskService taskService,
                            ReportController reports,
                            ProblemReportCfgController reportCfg,
                            ReportSimulationService reportSimulation,
                            OrderSimulation simulation,
                            OrderCreation creation,
                            BatchSimulation batches,
                            ReportFiling reportFiling,
                            ActionLog actionLog,
                            OrderResume resume,
                            OrderClosing closing,
                            TechBusy techBusy,
                            OrderDispatch dispatch,
                            OrderOperations operations,
                            OrderAudit audit,
                            OrderDuty duty,
                            OrderRespond respond,
                            ObjectMapper mapper) {
        this.orders = orders;
        this.auth = auth;
        this.taskService = taskService;
        this.reports = reports;
        this.reportCfg = reportCfg;
        this.reportSimulation = reportSimulation;
        this.simulation = simulation;
        this.creation = creation;
        this.batches = batches;
        this.reportFiling = reportFiling;
        this.actionLog = actionLog;
        this.resume = resume;
        this.closing = closing;
        this.techBusy = techBusy;
        this.dispatch = dispatch;
        this.operations = operations;
        this.audit = audit;
        this.check = new OrderCheck(orders, taskService, audit);
        this.duty = duty;
        this.respond = respond;
        this.mapper = mapper;
    }

    /** 批量取消测试单；单测里可以不设（不设就不注册 cancel_orders） */
    private OrderBatchCancel batchCancel;
    private OrderSettlement settlement;
    /** 供应商拒绝 / 退回；单测里可以不设（不设就不注册 supplier_return） */
    private SupplierReturn supplierReturn;

    @Autowired(required = false)
    void setSupplierReturn(SupplierReturn supplierReturn) {
        this.supplierReturn = supplierReturn;
    }

    private OrderCostAdjust costAdjust;

    @Autowired(required = false)
    void setCostAdjust(OrderCostAdjust costAdjust) {
        this.costAdjust = costAdjust;
    }

    @Autowired(required = false)
    void setSettlement(OrderSettlement settlement) {
        this.settlement = settlement;
    }

    @Autowired(required = false)
    void setBatchCancel(OrderBatchCancel batchCancel) {
        this.batchCancel = batchCancel;
    }

    /** 客户侧接口（催单 / 评价）；单测里可以不设（不设就不注册 urge_order / evaluate_order） */
    private OrderInsurer insurer;

    @Autowired(required = false)
    void setInsurer(OrderInsurer insurer) {
        this.insurer = insurer;
    }

    /** 小鹏多项目拆单测试；单测里可以不设（不设就不注册 xpeng_create / xpeng_check） */
    private XpengOrders xpeng;

    @Autowired(required = false)
    void setXpeng(XpengOrders xpeng) {
        this.xpeng = xpeng;
    }

    /** 小鹏测试用例执行器；单测里可以不设（不设就不注册 xpeng_run_*） */
    private XpengCaseRunner xpengRunner;

    @Autowired(required = false)
    void setXpengRunner(XpengCaseRunner xpengRunner) {
        this.xpengRunner = xpengRunner;
    }

    /** H5 通道模拟；单测里可以不设（不设就不注册 h5_prepare / h5_start） */
    private OrderH5 h5;

    @Autowired(required = false)
    void setH5(OrderH5 h5) {
        this.h5 = h5;
    }

    /** 全部工具。顺序和文字就是大模型看到的，改了要跑一遍回归评测（docs/dev/agent.md） */
    public List<AgentTool> all() {
        List<AgentTool> list = new ArrayList<>();
        list.addAll(new QueryTools(orders, auth, taskService, reports, reportCfg, reportSimulation, check, mapper).tools());
        // 写操作：先预检，确认后执行
        list.addAll(new SimulationTools(orders, taskService, simulation, reportFiling, resume, techBusy).tools());
        list.addAll(new XpengTools(orders, xpeng, xpengRunner).tools());
        list.addAll(new H5Tools(orders, h5).tools());
        list.addAll(new OrderFlowTools(orders, dispatch, closing, batchCancel, supplierReturn).tools());
        list.addAll(new TaskTools(orders, taskService, batches, actionLog, techBusy, mapper).tools());
        list.addAll(new ReportTools(orders, reportFiling).tools());
        list.addAll(new CreateTools(orders, taskService, creation, simulation, dispatch, batches, list).tools());
        list.addAll(new OrderEditTools(orders, insurer, operations, creation).tools());
        list.addAll(new SettleTools(orders, audit, settlement, costAdjust).tools());
        list.addAll(new DutyTools(orders, duty, respond).tools());
        return list;
    }
}
