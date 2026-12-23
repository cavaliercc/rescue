package com.rescue.agent;

import com.rescue.controller.ExternalAuthController;
import com.rescue.controller.ExternalOrderController;
import com.rescue.dto.ApiResponse;
import com.rescue.service.AmapService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * 自然语言建单：多订单发起（{@code MultiOrderView} 的 buildRow + bodyOf + submitAll）的服务端版。
 * <p>
 * {@link #plan} 只读：按地市撒点 + 逆地理拿真实地址和县区代码，拖吊类再按里程反推目的地（驾车路线校正），
 * 随机车主信息，<b>不碰平台</b>。确认卡上列的就是要提交的那几行，{@link #run} 原样逐单提交，不重新生成。
 * 平台订单删不掉，所以一单失败在「未开通」类原因上（同一批后面必然一样失败）就停，别把错误刷满。
 */
@Slf4j
@Component
public class OrderCreation {

    static final int MAX_COUNT = 10;
    /** 与多订单发起页的「发单间隔」默认值一致 */
    private static final long SEND_GAP_MS = 800;

    private final ExternalOrderController orders;
    private final ExternalAuthController auth;
    private final AmapService amap;
    private final int defaultFromOrgId;
    private final Random random;
    private final long sendGapMs;

    @Autowired
    public OrderCreation(ExternalOrderController orders, ExternalAuthController auth, AmapService amap,
                         @Value("${agent.create.case-from-org-id:1069}") int defaultFromOrgId) {
        this(orders, auth, amap, defaultFromOrgId, new Random(), SEND_GAP_MS);
    }

    OrderCreation(ExternalOrderController orders, ExternalAuthController auth, AmapService amap,
                  int defaultFromOrgId, Random random, long sendGapMs) {
        this.orders = orders;
        this.auth = auth;
        this.amap = amap;
        this.defaultFromOrgId = defaultFromOrgId;
        this.random = random;
        this.sendGapMs = sendGapMs;
    }

    /**
     * @param withDestination     null = 按救援项目决定（拖吊类带目的地）
     * @param caseFromOrgId       null = 默认来源机构（{@code agent.create.case-from-org-id}）
     * @param bookRescueTime      可选预约时间（yyyy-MM-dd HH:mm[:ss]，未来时间），下单时携带
     * @param additionalOrderFlag 补单/附加单标识（0 正常单，1 补单），null 按 0
     */
    public record Params(String city, int count, int rescueType, int rescueCategory, Integer caseFromOrgId,
                         Boolean withDestination, double mileageKm, double spreadKm, String malfunctionDesc,
                         String bookRescueTime, Integer additionalOrderFlag) {

        public Params(String city, int count, int rescueType, int rescueCategory, Integer caseFromOrgId,
                      Boolean withDestination, double mileageKm, double spreadKm, String malfunctionDesc) {
            this(city, count, rescueType, rescueCategory, caseFromOrgId, withDestination, mileageKm, spreadKm,
                    malfunctionDesc, null, 0);
        }
    }

    public record Row(String vehNo, String userName, String userPhone,
                      String rescueAddress, String rescueCountyCode, String rescueLon, String rescueLat,
                      String destAddress, String destCountyCode, String destLon, String destLat, double distanceKm) {
        boolean hasDest() {
            return destLon != null && !destLon.isEmpty();
        }
    }

    public record Plan(String cityName, int caseFromOrgId, int rescueType, int rescueCategory, String malfunctionDesc,
                       List<Row> rows, List<String> warnings, String bookRescueTime, int additionalOrderFlag,
                       String sourceCaseId) {

        public Plan(String cityName, int caseFromOrgId, int rescueType, int rescueCategory, String malfunctionDesc,
                    List<Row> rows, List<String> warnings) {
            this(cityName, caseFromOrgId, rescueType, rescueCategory, malfunctionDesc, rows, warnings, null, 0, null);
        }

        String categoryName() {
            return OrderMock.CATEGORIES.getOrDefault(rescueCategory, String.valueOf(rescueCategory));
        }

        public String title() {
            if (sourceCaseId != null && !sourceCaseId.isBlank()) {
                return "按原单 " + sourceCaseId + " 重下" + categoryName();
            }
            return "建单 " + cityName + " " + rows.size() + " 单" + categoryName();
        }

        public String summary() {
            StringBuilder sb = new StringBuilder();
            if (sourceCaseId != null && !sourceCaseId.isBlank()) {
                sb.append("复制原单 ").append(sourceCaseId).append(" 重新下单：")
                        .append(rescueType == 0 ? "事故" : "故障").append("·").append(categoryName())
                        .append("（来源机构 ").append(caseFromOrgId)
                        .append(additionalOrderFlag == 1 ? "，补单/附加单" : "")
                        .append("，故障描述「").append(malfunctionDesc).append("」）");
            } else {
                sb.append("在").append(cityName).append("建 ").append(rows.size()).append(" 单 ")
                        .append(rescueType == 0 ? "事故" : "故障").append("·").append(categoryName())
                        .append("（来源机构 ").append(caseFromOrgId)
                        .append(additionalOrderFlag == 1 ? "，补单" : "")
                        .append("，故障描述「").append(malfunctionDesc).append("」）");
            }
            if (bookRescueTime != null && !bookRescueTime.isBlank()) {
                sb.append("\n· 预约时间：").append(bookRescueTime).append("（下单时携带）");
            }
            for (int i = 0; i < rows.size(); i++) {
                Row r = rows.get(i);
                sb.append("\n").append(i + 1).append(". ").append(r.vehNo()).append(" ").append(r.userName())
                        .append(" ").append(r.userPhone()).append("\n   救援地址：").append(r.rescueAddress());
                if (r.hasDest()) {
                    sb.append("\n   目的地：").append(r.destAddress());
                    if (r.distanceKm() > 0) {
                        sb.append("（驾车约 ").append(r.distanceKm()).append(" km）");
                    }
                } else {
                    sb.append("\n   无目的地（").append(categoryName()).append("类，模拟时再随机终点）");
                }
            }
            for (String w : warnings) sb.append("\n⚠ ").append(w);
            sb.append("\n提交后订单会留在平台上，平台不支持删除。");
            return sb.toString();
        }
    }

    public record Result(List<String> caseIds, int ok, int fail, List<String> done) {
    }

    public Plan plan(Params p) {
        if (!amap.configured()) throw new IllegalStateException("未配置高德 Web 服务 key（AMAP_SERVICE_KEY），生成不了地址");
        if (p.city() == null || p.city().isBlank()) throw new IllegalArgumentException("要说在哪个地市建单");
        if (p.count() < 1 || p.count() > MAX_COUNT) {
            throw new IllegalArgumentException("一次最多建 " + MAX_COUNT + " 单，至少 1 单（收到 " + p.count() + "）");
        }
        if (p.rescueType() != 0 && p.rescueType() != 1) throw new IllegalArgumentException("rescueType 只能是 0 事故 / 1 故障");
        if (!OrderMock.CATEGORIES.containsKey(p.rescueCategory())) {
            throw new IllegalArgumentException("不认识的救援项目编号 " + p.rescueCategory());
        }
        AmapService.City city = amap.district(p.city().trim());
        if (city == null) throw new IllegalArgumentException("高德里找不到地市「" + p.city() + "」");

        boolean withDest = p.withDestination() != null ? p.withDestination()
                : OrderMock.CATEGORIES_NEED_DEST.contains(p.rescueCategory());
        List<String> warnings = new ArrayList<>();
        if (withDest && !OrderMock.CATEGORIES_NEED_DEST.contains(p.rescueCategory())) {
            warnings.add(OrderMock.CATEGORIES.get(p.rescueCategory()) + "一般不带目的地，这批按要求带上了");
        }

        // 车牌前缀按地市：先用撒点逆地理拿到的省 / 市名推，比高德行政区名（可能是区县）准
        String platePrefix = null;
        List<Row> rows = new ArrayList<>();
        for (int i = 0; i < p.count(); i++) {
            AmapService.Point point = null;
            AmapService.Geo geo = null;
            for (int attempt = 0; attempt < 4 && geo == null; attempt++) {
                point = amap.randomPoint(city.center(), p.spreadKm() * 1000);
                AmapService.Geo g = amap.regeoDetail(point);
                if (g != null && !g.adcode().isEmpty()) geo = g;
            }
            if (geo == null) {
                throw new IllegalStateException("第 " + (i + 1) + " 单救援地址生成失败：撒点范围内逆地理无结果，可以把撒点半径调小再试");
            }
            if (platePrefix == null) platePrefix = OrderMock.platePrefixOf(geo.province(), geo.city());

            String destAddress = "", destCounty = "", destLon = "", destLat = "";
            double km = 0;
            if (withDest) {
                // 与页面一致：目标里程 ±10% 抖动
                double target = Math.max(0.5, p.mileageKm() * (1 + (random.nextDouble() * 2 - 1) * 0.1));
                AmapService.Destination d = amap.pickDestination(point, target);
                destAddress = d.address();
                destCounty = d.adcode();
                destLon = d.point().lon();
                destLat = d.point().lat();
                km = d.km();
            }
            rows.add(new Row(OrderMock.randomPlate(platePrefix, random), OrderMock.randomName(random),
                    OrderMock.randomPhone(random), geo.address(), geo.adcode(), point.lon(), point.lat(),
                    destAddress, destCounty, destLon, destLat, km));
        }
        int orgId = p.caseFromOrgId() != null ? p.caseFromOrgId() : defaultFromOrgId;
        String desc = p.malfunctionDesc() == null || p.malfunctionDesc().isBlank()
                ? defaultDesc(p.rescueType(), p.rescueCategory()) : p.malfunctionDesc().trim();
        String bookTime = p.bookRescueTime() == null || p.bookRescueTime().isBlank()
                ? null : OrderOperations.normalizeDateTime(p.bookRescueTime(), true);
        int addFlag = p.additionalOrderFlag() == null ? 0 : p.additionalOrderFlag();
        return new Plan(city.name(), orgId, p.rescueType(), p.rescueCategory(), desc, List.copyOf(rows), warnings,
                bookTime, addFlag, null);
    }

    /**
     * 按原单信息复制重下（用于补加附加服务项目时，已下发订单无法通过接口同步新增项目、需要重新下单的场景）。
     * 只读预检：查原单取来源机构、车主、车牌、救援地址与目的地，换上新服务项目和可选预约时间，不碰平台写接口。
     */
    public Plan planReorder(String sourceCaseId, Object rawCategory, Integer rescueTypeArg,
                            String bookRescueTime, boolean additionalOrder, String malfunctionDesc) {
        String id = sourceCaseId == null ? "" : sourceCaseId.trim();
        if (!id.matches("\\d{6,20}")) throw new IllegalArgumentException("原订单号格式不对：" + sourceCaseId);
        Map<String, Object> order = OrderSimulation.unwrap(orders.queryOrder(id), "查原订单");
        if (order == null) throw new IllegalStateException("平台上查不到原订单 " + id);

        Integer oldCat = OrderSimulation.intOrNull(order.get("rescueCategory"));
        Integer category = rawCategory == null ? oldCat : OrderMock.categoryOf(rawCategory);
        if (category == null || !OrderMock.CATEGORIES.containsKey(category)) {
            throw new IllegalArgumentException("不认识的救援项目「" + rawCategory + "」");
        }
        Integer oldType = OrderSimulation.intOrNull(order.get("rescueType"));
        int rescueType = rescueTypeArg != null ? rescueTypeArg : (oldType != null ? oldType : 1);
        if (rescueType != 0 && rescueType != 1) throw new IllegalArgumentException("rescueType 只能是 0 事故 / 1 故障");

        Integer fromOrgId = OrderSimulation.intOrNull(order.get("caseFromOrgId"));
        int orgId = fromOrgId != null ? fromOrgId : defaultFromOrgId;

        String vehNo = OrderSimulation.str(order.get("vehNo"));
        String userName = OrderSimulation.str(order.get("userName"));
        String userPhone = OrderSimulation.str(order.get("userPhone"));
        String rescueAddress = OrderSimulation.str(order.get("rescueAddress"));
        String rescueCountyCode = OrderSimulation.str(order.get("rescueCountyCode"));
        String rescueLon = OrderSimulation.str(order.get("rescueLon"));
        String rescueLat = OrderSimulation.str(order.get("rescueLat"));
        if (vehNo.isBlank() || userPhone.isBlank() || rescueLon.isBlank() || rescueLat.isBlank() || rescueAddress.isBlank()) {
            throw new IllegalStateException("原订单 " + id + " 缺少车牌 / 联系电话 / 救援地址坐标，无法直接复制重下");
        }
        if (userName.isBlank()) userName = "车主";

        List<String> warnings = new ArrayList<>();
        String destAddress = OrderSimulation.str(order.get("expdestAddress"));
        if (destAddress.isBlank()) destAddress = OrderSimulation.str(order.get("destAddress"));
        String destCounty = OrderSimulation.str(order.get("expdestCountyCode"));
        if (destCounty.isBlank()) destCounty = OrderSimulation.str(order.get("destCountyCode"));
        String destLon = OrderSimulation.str(order.get("expdestLon"));
        if (destLon.isBlank()) destLon = OrderSimulation.str(order.get("destLon"));
        String destLat = OrderSimulation.str(order.get("expdestLat"));
        if (destLat.isBlank()) destLat = OrderSimulation.str(order.get("destLat"));
        double km = 0;

        boolean needDest = OrderMock.CATEGORIES_NEED_DEST.contains(category);
        if (needDest && (destLon.isBlank() || destLat.isBlank())) {
            if (!amap.configured()) {
                throw new IllegalStateException("原订单 " + id + " 没有目的地，新项目「"
                        + OrderMock.CATEGORIES.get(category) + "」需要目的地但未配置高德 key（AMAP_SERVICE_KEY）");
            }
            AmapService.Destination d = amap.pickDestination(new AmapService.Point(rescueLon, rescueLat), 5);
            destAddress = d.address();
            destCounty = d.adcode();
            destLon = d.point().lon();
            destLat = d.point().lat();
            km = d.km();
            warnings.add("原订单没有目的地，已按高德自动生成约 " + km + " km 的目的地");
        } else if (!needDest) {
            destAddress = "";
            destCounty = "";
            destLon = "";
            destLat = "";
        }

        String bookTime = bookRescueTime == null || bookRescueTime.isBlank()
                ? null : OrderOperations.normalizeDateTime(bookRescueTime, true);
        String desc = malfunctionDesc == null || malfunctionDesc.isBlank()
                ? defaultDesc(rescueType, category) : malfunctionDesc.trim();
        String cityName = OrderSimulation.str(order.get("rescueCityName"));
        if (cityName.isBlank()) cityName = "原单地址";

        Row row = new Row(vehNo, userName, userPhone, rescueAddress, rescueCountyCode, rescueLon, rescueLat,
                destAddress, destCounty, destLon, destLat, km);
        warnings.add("按平台规范，新增/补加附加服务项目前请确认已向迪迪报备并获得同意（可用 submit_report 提交报备）");
        return new Plan(cityName, orgId, rescueType, category, desc, List.of(row), warnings,
                bookTime, additionalOrder ? 1 : 0, id);
    }

    /** 没说故障描述时按项目给一句像样的（页面默认一律「启动不了」，换胎单写这个很怪） */
    static String defaultDesc(int rescueType, int category) {
        if (rescueType == 0) return "发生事故，车辆无法行驶";
        return switch (category) {
            case 2 -> "轮胎爆了，需要换备胎";
            case 3 -> "电瓶亏电，启动不了";
            case 8 -> "没油了，开不动";
            case 16 -> "轮胎气压低，需要充气";
            case 23, 25 -> "电量耗尽，需要充电";
            case 4, 5, 7, 9 -> "车辆陷入困境，开不出来";
            default -> "车辆故障，无法行驶";
        };
    }

    /** 与 {@code MultiOrderView.bodyOf} 逐字段一致（addOrderForDidi） */
    static Map<String, Object> body(Plan plan, Row r) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("caseFromOrgId", plan.caseFromOrgId());
        b.put("additionalOrderFlag", plan.additionalOrderFlag());
        b.put("rescueType", plan.rescueType());
        b.put("rescueCategory", plan.rescueCategory());
        b.put("isDragFloor", 0);
        if (plan.rescueType() == 0) {
            b.put("accidentNo", OrderMock.randomAccidentNo(new java.util.Random(), com.rescue.util.PlatformTime.now().getYear()));
        }
        b.put("userName", r.userName());
        b.put("userPhone", Long.parseLong(r.userPhone()));
        b.put("callInPhone", Long.parseLong(r.userPhone()));
        b.put("userType", "0");
        b.put("userVehInfoFromFlag", 1);
        b.put("malfunctionDesc", plan.malfunctionDesc());
        b.put("rescueCountyCode", r.rescueCountyCode());
        b.put("rescueAddress", r.rescueAddress());
        b.put("rescueLon", r.rescueLon());
        b.put("rescueLat", r.rescueLat());
        if (r.hasDest()) {
            b.put("expdestCountyCode", r.destCountyCode());
            b.put("expdestAddress", r.destAddress());
            b.put("expdestLon", r.destLon());
            b.put("expdestLat", r.destLat());
        }
        if (plan.bookRescueTime() != null && !plan.bookRescueTime().isBlank()) {
            b.put("bookRescueTime", plan.bookRescueTime());
        }
        b.put("vehNo", r.vehNo());
        b.put("carKindCode", "A");
        b.put("seatCount", 5);
        return b;
    }

    /** 逐单提交确认卡上的那几行（不重新生成） */
    public Result run(Plan plan) {
        List<String> caseIds = new ArrayList<>();
        List<String> done = new ArrayList<>();
        int ok = 0, fail = 0;
        String token = auth.getCachedToken();
        boolean refreshed = false;
        for (int i = 0; i < plan.rows().size(); i++) {
            Row r = plan.rows().get(i);
            if (i > 0) pause();
            ApiResponse<Object> resp = orders.createOrder(body(plan, r), token);
            if (!isOk(resp) && !refreshed && looksLikeTokenProblem(resp.getMsg())) {
                // 缓存的坐席令牌过期：强刷一次再提交这一单
                refreshed = true;
                token = auth.getCachedToken(true);
                resp = orders.createOrder(body(plan, r), token);
            }
            String label = "第 " + (i + 1) + " 单（" + r.vehNo() + "）";
            if (isOk(resp)) {
                String caseId = caseIdOf(resp.getData());
                ok++;
                if (caseId.isEmpty()) {
                    done.add("✓ " + label + "已提交，但返回里没有订单号");
                } else {
                    caseIds.add(caseId);
                    done.add("✓ " + label + "订单号 " + caseId);
                }
            } else {
                fail++;
                String msg = resp == null ? "无响应" : resp.getMsg();
                done.add("✗ " + label + "失败：" + msg);
                if (msg != null && msg.contains("未开通")) {
                    int left = plan.rows().size() - i - 1;
                    if (left > 0) done.add("后面 " + left + " 单没有提交：平台对这个来源 / 地市 / 项目没开通，同一批会一样失败");
                    break;
                }
            }
        }
        done.add("成功 " + ok + " 单，失败 " + fail + " 单" + (caseIds.isEmpty() ? "" : "：" + String.join("、", caseIds)));
        log.info("[agent] 建单 {} {}：成功 {} 失败 {} {}", plan.cityName(), plan.categoryName(), ok, fail, caseIds);
        return new Result(caseIds, ok, fail, done);
    }

    private static boolean isOk(ApiResponse<Object> r) {
        return r != null && r.getCode() == 200;
    }

    public static boolean looksLikeTokenProblem(String msg) {
        if (msg == null) return false;
        String m = msg.toLowerCase();
        return m.contains("token") || msg.contains("登录") || msg.contains("令牌") || m.contains("401");
    }

    /** 与前端 extractCaseId 一致：addOrderForDidi 的订单号在返回顶层，字段名兼容几种写法 */
    public static String caseIdOf(Object data) {
        if (data == null) return "";
        if (data instanceof String || data instanceof Number) return String.valueOf(data);
        if (data instanceof Map<?, ?> m) {
            for (String k : List.of("caseId", "caseNo", "orderNo", "orderId", "id")) {
                Object v = m.get(k);
                if (v != null && !String.valueOf(v).isBlank()) return String.valueOf(v);
            }
        }
        return "";
    }

    private void pause() {
        if (sendGapMs <= 0) return;
        try {
            Thread.sleep(sendGapMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
