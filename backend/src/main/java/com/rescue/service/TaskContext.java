package com.rescue.service;

import com.rescue.entity.RescueTask;
import lombok.Data;

import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicBoolean;

/** 内存里的一个模拟任务：库里那一行，加上只在内存里的进度。由 {@link TaskService} 建、放在它的任务表里 */
@Data
class TaskContext {
    private RescueTask entity;
    private List<TaskService.RoutePoint> points;
    private List<TaskService.ReportLog> logs;
    private ScheduledFuture<?> future;
    private TaskService.TaskState state;
    private TaskService.ReportLog lastLog;
    /** 最近一次分步传照片的后台任务；没传完之前不触发下一个技师动作 */
    private volatile Future<?> photoJob;
    /** 第 1 步照片（到达前）/ 第 4 步起的照片（完成前）是否已发起上传，避免每一拍重复传 */
    private volatile boolean arrivePhotosQueued;
    private volatile boolean finishPhotosQueued;
    /** 最近一次推进被没传完的照片挡住了：后面还有步骤要点，路线跑完也不能收尾 */
    private volatile boolean heldByPhotos;
    /** 点「到达」成功时已上报的点数：完工整段轨迹按它切成「签收→到达」「到达→完成」两段（只在内存，缺了按 25% 估） */
    private volatile Integer arriveReportedCount;
    private volatile String photoMessage;
    private volatile String vehPositionNote;
    /** 这次运行已经替技师自动上过班：只上一次，之后他又变成未上班就是有人让他下班了，不再改回来 */
    private volatile boolean autoClockedIn;
    /** 上一次车辆位置还没报完就跳过这一拍，避免平台慢的时候越积越多 */
    private final AtomicBoolean vehPositionBusy = new AtomicBoolean();
    /** 最近一次技师步骤（jis*）重试后仍失败的原因，成功一步就清空；只在内存 */
    private volatile String flowError;
    /** 步骤钩子（AI助手「到达时报备」这类）的执行结果，只在内存 */
    private volatile String stageNote;
    /** 路线跑完、还在等照片 / 完成时的起始时间 */
    private Long endWaitSince;
    /** H5 签收用的验证码 + sno（只在启动签收那一次用，不入库） */
    private String verifyCode;
    private String sno;
    /** H5 完成时要带的救援项目（逗号串），首次从 getOrderInfo 取回后缓存 */
    private volatile String h5RescueCategory;

    static boolean isH5(RescueTask entity) {
        return TaskService.CHANNEL_H5.equalsIgnoreCase(entity.getChannel());
    }

    static boolean isKefu(RescueTask entity) {
        return TaskService.CHANNEL_KEFU.equalsIgnoreCase(entity.getChannel());
    }
}
