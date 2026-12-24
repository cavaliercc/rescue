package com.rescue.service;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import com.rescue.dto.task.TaskStartRequest;
import com.rescue.mapper.RescueTaskMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 照片节奏与技师 App 一致：第 1 步在到达点传完才「到达」，第 2 步到达后传，第 3 步开始后传，
 * 第 4 步起在路线终点传完才「完成」。
 */
class TaskServicePhotoStageTest {

    private ExternalRescueApiService api;
    private CaseFileService files;
    private VehicleDuty duty;
    private TaskService service;
    private final Deque<Runnable> ticks = new ArrayDeque<>();
    /** 每次发起分步上传时：步骤范围 + 当时已上报到第几个点 */
    private final List<String> uploads = new ArrayList<>();
    private String taskId;
    private boolean autoFlow = true;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        api = mock(ExternalRescueApiService.class);
        files = mock(CaseFileService.class);
        ThreadPoolTaskScheduler scheduler = mock(ThreadPoolTaskScheduler.class);
        when(scheduler.schedule(any(Runnable.class), any(Date.class))).thenAnswer(inv -> {
            ticks.add(inv.getArgument(0));
            return mock(ScheduledFuture.class);
        });
        when(api.reportLocation(anyDouble(), anyDouble(), anyString(), any())).thenReturn(Map.of("code", 200));
        when(files.uploadStepPhotosAsync(any(), any(), any())).thenAnswer(inv -> {
            CaseFileService.StepUpload req = inv.getArgument(0);
            uploads.add(req.minStep() + "-" + req.maxStep() + "@" + service.getStatus(taskId).getReportedCount());
            return CompletableFuture.completedFuture(null);
        });
        service = new TaskService(api, mock(H5RescueApiService.class), files,
                mock(ReportSceneService.class), mock(ReportSimulationService.class), mock(RescueTaskMapper.class),
                scheduler, JsonMapper.builderWithJackson2Defaults().build(), mock(JdbcTemplate.class));
        duty = mock(VehicleDuty.class);
        service.setVehicleDuty(duty);
        service.setVehPositionPool(Runnable::run);
    }

    private static VehicleDuty.Vehicle vehicle(String onDuty, int live) {
        return new VehicleDuty.Vehicle("879", "苏A88888", "101", "陈", 1057, "123", onDuty, live);
    }

    private void start(String stopAfter, boolean uploadPhotos) {
        start(stopAfter, uploadPhotos, null);
    }

    private void start(String stopAfter, boolean uploadPhotos, String vehId) {
        TaskStartRequest req = new TaskStartRequest();
        req.setVehId(vehId);
        req.setCaseId("2612042700010");
        req.setWorkId("W1");
        req.setInterval(30);
        req.setSpeed(60.0);
        req.setJisId("101");
        req.setJisName("陈");
        req.setEsbToken("tok");
        req.setAutoTechnicianFlow(autoFlow);
        req.setUploadPhotos(uploadPhotos);
        req.setStopAfter(stopAfter);
        List<TaskService.RoutePoint> pts = new ArrayList<>();
        for (int i = 0; i < 8; i++) pts.add(new TaskService.RoutePoint("118.70" + i, "32.00"));
        taskId = service.start(req, pts).getTaskId();
    }

    private void runAllTicks() {
        for (int n = 0; !ticks.isEmpty() && n < 60; n++) ticks.poll().run();
    }

    @Test
    void photosFollowTheAppSteps() {
        start(null, true);
        runAllTicks();

        assertTrue(service.getStatus(taskId).isCompleted());
        // 8 个点：25% = 第 2 个点到达，50% = 第 4 个点开始，100% = 第 8 个点完成；签收时不传照片
        assertEquals(List.of("1-1@2", "2-2@2", "3-3@4", "4-" + Integer.MAX_VALUE + "@8"), uploads);

        InOrder seq = inOrder(api, files);
        seq.verify(api).technicianSign(anyString(), any(), any());
        seq.verify(files).uploadStepPhotosAsync(argThat(r -> r != null && r.minStep() == 1), any(), any());
        seq.verify(api).technicianArrive(anyString(), any(), any());
        seq.verify(files).uploadStepPhotosAsync(argThat(r -> r != null && r.minStep() == 2), any(), any());
        seq.verify(api).technicianStart(anyString(), any(), any());
        seq.verify(files).uploadStepPhotosAsync(argThat(r -> r != null && r.minStep() == 3 && r.maxStep() == 3), any(), any());
        seq.verify(files).uploadStepPhotosAsync(argThat(r -> r != null && r.minStep() == 4), any(), any());
        seq.verify(api).technicianComplete(anyString(), any(), any());
    }

    /** 四步交给 ExternalRescueApiService 的是当前路线点原值（GCJ-02），由它统一转 WGS-84，这里不能先转一次 */
    @Test
    void technicianStepsCarryTheCurrentRoutePointUnconverted() {
        start(null, false);
        runAllTicks();

        org.mockito.ArgumentCaptor<com.rescue.dto.rescue.TechnicianActionRequest> sign =
                org.mockito.ArgumentCaptor.forClass(com.rescue.dto.rescue.TechnicianActionRequest.class);
        org.mockito.ArgumentCaptor<com.rescue.dto.rescue.TechnicianActionRequest> arrive =
                org.mockito.ArgumentCaptor.forClass(com.rescue.dto.rescue.TechnicianActionRequest.class);
        org.mockito.ArgumentCaptor<com.rescue.dto.rescue.TechnicianActionRequest> complete =
                org.mockito.ArgumentCaptor.forClass(com.rescue.dto.rescue.TechnicianActionRequest.class);
        verify(api).technicianSign(anyString(), sign.capture(), any());
        verify(api).technicianArrive(anyString(), arrive.capture(), any());
        verify(api).technicianComplete(anyString(), complete.capture(), any());
        // 8 个点：签收在第 1 个点，第 2 个点到达，终点完成
        assertEquals(118.700, sign.getValue().getRescueRealAddressLon(), 1e-9);
        assertEquals(118.701, arrive.getValue().getRescueRealAddressLon(), 1e-9);
        assertEquals(118.707, complete.getValue().getRescueRealAddressLon(), 1e-9);
        assertEquals(32.00, complete.getValue().getRescueRealAddressLat(), 1e-9);
    }

    @Test
    @SuppressWarnings("unchecked")
    void afterCompletingTheWholeTrackIsUploadedLikeTheApp() {
        start(null, true);
        runAllTicks();

        org.mockito.ArgumentCaptor<List<Map<String, Object>>> a = org.mockito.ArgumentCaptor.forClass(List.class);
        org.mockito.ArgumentCaptor<List<Map<String, Object>>> b = org.mockito.ArgumentCaptor.forClass(List.class);
        InOrder seq = inOrder(api);
        seq.verify(api).technicianComplete(anyString(), any(), any());
        seq.verify(api).uploadAppTrack(eq("2612042700010"), eq("W1"), anyDouble(), a.capture(), b.capture(), eq("tok"));
        // 第 2 个点到达：签收→到达 2 点，到达→完成 6 点
        assertEquals(2, a.getValue().size());
        assertEquals(6, b.getValue().size());
        assertEquals("unknow", a.getValue().get(0).get("type"));
    }

    @Test
    void everyPointAlsoReportsTheVehiclePositionInWgs84() {
        VehicleDuty.Vehicle veh = vehicle("接单中", 1);
        when(duty.find("879", "101")).thenReturn(veh);
        start(null, false, "879");
        runAllTicks();

        org.mockito.ArgumentCaptor<Double> lon = org.mockito.ArgumentCaptor.forClass(Double.class);
        org.mockito.ArgumentCaptor<Double> lat = org.mockito.ArgumentCaptor.forClass(Double.class);
        verify(api, times(8)).reportVehPosition(eq(veh), lon.capture(), lat.capture(), any(), eq("tok"));
        verify(api, never()).reportVehPoint(any(), anyDouble(), anyDouble(), any());
        // 路线是 GCJ-02，车辆位置按 App 传 WGS-84：南京一带差几百米
        double[] gcj = com.rescue.util.CoordUtil.wgs84ToGcj02(lon.getAllValues().get(0), lat.getAllValues().get(0));
        assertEquals(118.700, gcj[0], 1e-6);
        assertEquals(32.00, gcj[1], 1e-6);
        assertTrue(Math.abs(lon.getAllValues().get(0) - 118.700) > 0.003);
        assertEquals("车辆位置已上报（苏A88888）", service.getStatus(taskId).getVehPositionNote());
    }

    /** App 接口的报文带着上班状态，没上班不能用；换成按车上报，订单实时位置照样更新 */
    @Test
    void offDutyTechnicianStillUpdatesTheLivePositionOfTheOrder() {
        service.setAutoOnDuty(false);
        when(duty.find("879", "101")).thenReturn(vehicle("未上班", 0));
        start(null, false, "879");
        runAllTicks();

        verify(api, never()).reportVehPosition(any(), anyDouble(), anyDouble(), any(), any());
        org.mockito.ArgumentCaptor<Double> lon = org.mockito.ArgumentCaptor.forClass(Double.class);
        verify(api, times(8)).reportVehPoint(eq("879"), lon.capture(), anyDouble(), eq("tok"));
        assertEquals(com.rescue.util.CoordUtil.gcj02ToWgs84(118.700, 32.00)[0], lon.getAllValues().get(0), 1e-9);
        assertTrue(service.getStatus(taskId).isCompleted());
        assertTrue(service.getStatus(taskId).getVehPositionNote().contains("未上班"));
    }

    @Test
    void goingOffDutyMidwaySwitchesToTheReportWithoutDutyState() {
        service.setAutoOnDuty(false);
        when(duty.find("879", "101")).thenReturn(vehicle("接单中", 1), vehicle("接单中", 1), vehicle("未上班", 0));
        start(null, false, "879");
        runAllTicks();

        verify(api, times(2)).reportVehPosition(any(), anyDouble(), anyDouble(), any(), any());
        verify(api, times(6)).reportVehPoint(eq("879"), anyDouble(), anyDouble(), eq("tok"));
    }

    @Test
    void unboundVehicleOrUnknownDutyNeverUsesTheAppInterface() {
        when(duty.find("879", "101")).thenReturn(null).thenThrow(new IllegalStateException("查技师上班状态失败：超时"));
        start(null, false, "879");
        runAllTicks();

        verify(api, never()).reportVehPosition(any(), anyDouble(), anyDouble(), any(), any());
        verify(api, times(8)).reportVehPoint(eq("879"), anyDouble(), anyDouble(), eq("tok"));
        assertTrue(service.getStatus(taskId).getVehPositionNote().contains("超时"));
    }

    /** 平台拒收只影响车辆位置，不影响订单 */
    @Test
    void vehiclePositionFailuresShowInTheNoteOnly() {
        when(duty.find("879", "101")).thenReturn(vehicle("接单中", 1));
        when(api.reportVehPosition(any(), anyDouble(), anyDouble(), any(), any())).thenThrow(new RuntimeException("平台拒绝"));
        start(null, false, "879");
        runAllTicks();

        assertTrue(service.getStatus(taskId).isCompleted());
        assertTrue(service.getStatus(taskId).isLastReportSuccess());
        assertEquals("车辆位置没报上：平台拒绝", service.getStatus(taskId).getVehPositionNote());
    }

    /** 平台慢的时候：上一次没报完就跳过这一拍，不排队 */
    @Test
    void aSlowVehicleReportIsNotQueuedUp() {
        service.setAutoOnDuty(false);
        Deque<Runnable> pending = new ArrayDeque<>();
        service.setVehPositionPool(pending::add);
        start(null, false, "879");
        runAllTicks();
        assertEquals(1, pending.size());
        assertTrue(service.getStatus(taskId).isCompleted());
    }

    /**
     * 平台把逐点上报的坐标当 WGS-84 再转一次 GCJ-02（2026-12-13 读回轨迹实测）：直接发路线的 GCJ-02 会在平台地图上偏几百米。
     * 没有 vehId 的单（不报车辆位置）也要转；本地记录仍是 GCJ-02，页面地图和完工轨迹都按它算。
     * 只有没开自动技师流程的单才逐点报。
     */
    @Test
    @SuppressWarnings("unchecked")
    void perPointReportsAreWgs84AndLocalLogsStayGcj02() {
        autoFlow = false;
        start(null, false);
        runAllTicks();

        org.mockito.ArgumentCaptor<Double> lon = org.mockito.ArgumentCaptor.forClass(Double.class);
        org.mockito.ArgumentCaptor<Double> lat = org.mockito.ArgumentCaptor.forClass(Double.class);
        verify(api, times(8)).reportLocation(lon.capture(), lat.capture(), eq("2612042700010"), eq("tok"));
        for (int i = 0; i < 8; i++) {
            double[] onPlatform = com.rescue.util.CoordUtil.wgs84ToGcj02(lon.getAllValues().get(i), lat.getAllValues().get(i));
            assertEquals(118.700 + i * 0.001, onPlatform[0], 1e-6, "第 " + (i + 1) + " 个点经度");
            assertEquals(32.00, onPlatform[1], 1e-6, "第 " + (i + 1) + " 个点纬度");
        }
        List<TaskService.ReportLog> logs = (List<TaskService.ReportLog>) service.getLogs(taskId, 1, 50).get("logs");
        assertEquals(8, logs.size());
        assertTrue(logs.stream().anyMatch(l -> "118.707".equals(l.getLon()) && "32.00".equals(l.getLat())));
    }

    /** 平台只留最后一次逐点上报，它落在哪一段，那一段整段上传的点就只剩 1 个：会传整段的单一个逐点都不能报 */
    @Test
    void ordersThatUploadTheWholeTrackSendNoPerPointReports() {
        start(null, false, "879");
        runAllTicks();
        verify(api, never()).reportLocation(anyDouble(), anyDouble(), any(), any());
        verify(api).uploadAppTrack(eq("2612042700010"), eq("W1"), anyDouble(), any(), any(), eq("tok"));
        assertEquals(8, service.getStatus(taskId).getReportedCount());
    }

    @Test
    void noVehicleIdNoVehiclePosition() {
        start(null, false);
        runAllTicks();
        verifyNoInteractions(duty);
        verify(api, never()).reportVehPosition(any(), anyDouble(), anyDouble(), any(), any());
        verify(api, never()).reportVehPoint(any(), anyDouble(), anyDouble(), any());
        assertNull(service.getStatus(taskId).getVehPositionNote());
    }

    /** 客服执行没有技师手机，平台上本来就没有车辆点：一个位置都不报，流程和本地进度照走 */
    @Test
    void customerServiceWalkedOrdersReportNoPositionAtAll() {
        service.setKefu(mock(KefuIntervene.class));
        TaskStartRequest req = new TaskStartRequest();
        req.setCaseId("2612042700007");
        req.setWorkId("W2");
        req.setInterval(30);
        req.setSpeed(60.0);
        req.setJisId("555");
        req.setJisName("张林林");
        req.setVehId("880");
        req.setChannel(TaskService.CHANNEL_KEFU);
        req.setAutoTechnicianFlow(true);
        req.setUploadPhotos(false);
        List<TaskService.RoutePoint> pts = new ArrayList<>();
        for (int i = 0; i < 4; i++) pts.add(new TaskService.RoutePoint("118.70" + i, "32.00"));
        taskId = service.start(req, pts).getTaskId();

        runAllTicks();

        assertTrue(service.getStatus(taskId).isCompleted());
        assertEquals(4, service.getStatus(taskId).getReportedCount());
        assertEquals("客服执行，不上报位置", service.getStatus(taskId).getLastReportMsg());
        verifyNoInteractions(api, duty);
    }

    @Test
    void stoppingBeforeCompletionUploadsNoTrack() {
        start("started", true);
        runAllTicks();
        verify(api, never()).uploadAppTrack(anyString(), anyString(), anyDouble(), any(), any(), any());
    }

    @Test
    void trackPointsAreWgs84InBeijingTimeWithMileage() {
        List<TaskService.ReportLog> logs = new ArrayList<>();
        double[][] gcj = {{118.7761754, 31.9746704}, {118.7861754, 31.9746704}, {118.7961754, 31.9746704}};
        for (int i = 0; i < gcj.length; i++) {
            TaskService.ReportLog l = new TaskService.ReportLog();
            l.setSeq(i + 1);
            l.setLon(String.valueOf(gcj[i][0]));
            l.setLat(String.valueOf(gcj[i][1]));
            l.setTimestamp("2026-12-04 02:40:5" + i);
            logs.add(l);
        }
        logs.add(logs.get(1)); // 续跑重报同一 seq，只算一次

        AppTrack t = AppTrack.of(logs, 1, java.time.ZoneOffset.UTC);

        assertEquals(1, t.signToArrive().size());
        assertEquals(2, t.arriveToFinish().size());
        Map<String, Object> first = t.signToArrive().get(0);
        assertEquals("2026-12-04 10:40:50", first.get("time"));
        double[] wgs = com.rescue.util.CoordUtil.gcj02ToWgs84(gcj[0][0], gcj[0][1]);
        assertEquals(wgs[0], (double) first.get("lon"), 1e-9);
        assertEquals(wgs[1], (double) first.get("lat"), 1e-9);
        // 两段各约 0.01° 经度 ≈ 0.94 km
        assertEquals(1.89, t.kilomiles(), 0.03);
    }

    @Test
    void eachStageUploadsOnlyOnce() {
        start(null, true);
        runAllTicks();
        verify(files, times(4)).uploadStepPhotosAsync(any(), any(), any());
    }

    /** 完工照片恰好在「先不点完成」和「要不要等照片」两次判断之间传完：下一拍仍要去点完成，不能直接收尾 */
    @Test
    void finishPhotosDoneBetweenTheTwoChecksStillLeadToComplete() {
        java.util.concurrent.Future<?> job = mock(java.util.concurrent.Future.class);
        when(job.isDone()).thenReturn(false, true);
        doReturn(job).when(files).uploadStepPhotosAsync(argThat(r -> r != null && r.minStep() == 4), any(), any());
        start(null, true);
        runAllTicks();
        verify(api, times(1)).technicianComplete(anyString(), any(), any());
        assertEquals(TaskService.TaskState.completed, service.getStatus(taskId).getState());
    }

    @Test
    void stopAfterStartedNeverUploadsFinishPhotos() {
        start("started", true);
        runAllTicks();
        assertEquals(3, uploads.size());
        verify(api, never()).technicianComplete(anyString(), any(), any());
    }
}
