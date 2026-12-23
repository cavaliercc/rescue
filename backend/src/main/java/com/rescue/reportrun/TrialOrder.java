package com.rescue.reportrun;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.rescue.agent.OrderMock;
import com.rescue.multiorder.OrderSubmitter;
import com.rescue.multiorder.OrderSubmitter.Outcome;
import com.rescue.multiorder.OrderSubmitter.Result;
import com.rescue.util.PlatformTime;
import lombok.Data;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * 给一个来源建一张测试单。平台按来源配了开通城市和救援项目，没有接口能查，只能挨个试：
 * 「此城市尚未开通救援」换城市，「未开通的救援项目」以后不再试这个项目（对这个来源哪个城市都不会通），
 * 别的原因（次数上限、缺起保日期…）换城市也一样，直接算失败。
 */
@Component
public class TrialOrder {

    private record City(String key, String county, String address, double lon, double lat, String plate) {
    }

    private record Kind(int rescueType, int category, String name) {
    }

    /** 来源名里带哪个关键字就先试哪个，再依次试其余 */
    private static final List<City> CITIES = List.of(
            new City("南京", "320106", "江苏省南京市鼓楼区宁海路街道古林公园", 118.752733, 32.067176, "苏A"),
            new City("苏州", "320508", "江苏省苏州市姑苏区人民路", 120.62, 31.3, "苏E"),
            new City("无锡", "320214", "江苏省无锡市新吴区长江路", 120.35, 31.49, "苏B"),
            new City("盐城", "320902", "江苏省盐城市亭湖区解放南路", 120.16, 33.35, "苏J"),
            new City("杭州", "330106", "浙江省杭州市西湖区文三路", 120.13, 30.27, "浙A"),
            new City("宁波", "330212", "浙江省宁波市鄞州区宁穿路", 121.55, 29.87, "浙B"),
            new City("铜陵", "340705", "安徽省铜陵市铜官区长江西路", 117.81, 30.94, "皖G"),
            new City("安徽", "340104", "安徽省合肥市蜀山区长江西路", 117.23, 31.82, "皖A"),
            new City("上海", "310104", "上海市徐汇区漕溪北路", 121.44, 31.19, "沪A"),
            new City("北京", "110105", "北京市朝阳区建国路", 116.46, 39.92, "京A"),
            new City("天津", "120101", "天津市和平区南京路", 117.2, 39.12, "津A"),
            new City("大连", "210202", "辽宁省大连市中山区人民路", 121.64, 38.92, "辽B"),
            new City("辽宁", "210102", "辽宁省沈阳市和平区南京北街", 123.43, 41.8, "辽A"),
            new City("吉林", "220102", "吉林省长春市南关区人民大街", 125.32, 43.88, "吉A"),
            new City("河北", "130102", "河北省石家庄市长安区中山东路", 114.52, 38.05, "冀A"),
            new City("青岛", "370202", "山东省青岛市市南区香港中路", 120.38, 36.07, "鲁B"),
            new City("山东", "370102", "山东省济南市历下区泉城路", 117.02, 36.65, "鲁A"),
            new City("福建", "350102", "福建省福州市鼓楼区五四路", 119.3, 26.08, "闽A"),
            new City("湖北", "420106", "湖北省武汉市武昌区中北路", 114.31, 30.55, "鄂A"),
            new City("湖南", "430102", "湖南省长沙市芙蓉区五一大道", 112.98, 28.2, "湘A"),
            new City("四川", "510107", "四川省成都市武侯区人民南路", 104.06, 30.64, "川A"),
            new City("陕西", "610113", "陕西省西安市雁塔区长安南路", 108.94, 34.23, "陕A"),
            new City("宁夏", "640104", "宁夏回族自治区银川市兴庆区解放东街", 106.23, 38.49, "宁A"),
            new City("新疆", "650102", "新疆维吾尔自治区乌鲁木齐市天山区解放北路", 87.62, 43.79, "新A"),
            new City("海南", "460106", "海南省海口市龙华区滨海大道", 110.33, 20.03, "琼A"),
            new City("广西", "450103", "广西壮族自治区南宁市青秀区民族大道", 108.37, 22.82, "桂A"),
            new City("广东", "440106", "广东省广州市天河区天河路", 113.36, 23.12, "粤A"),
            new City("河南", "410105", "河南省郑州市金水区花园路", 113.68, 34.76, "豫A"),
            new City("重庆", "500103", "重庆市渝中区解放碑", 106.55, 29.55, "渝A"),
            new City("江西", "360102", "江西省南昌市东湖区八一大道", 115.89, 28.68, "赣A"),
            new City("云南", "530102", "云南省昆明市五华区东风西路", 102.71, 25.04, "云A"),
            new City("贵州", "520102", "贵州省贵阳市南明区中华南路", 106.71, 26.57, "贵A"),
            new City("山西", "140105", "山西省太原市小店区长风街", 112.55, 37.87, "晋A"),
            new City("黑龙江", "230102", "黑龙江省哈尔滨市道里区中央大街", 126.63, 45.75, "黑A"),
            new City("内蒙古", "150102", "内蒙古自治区呼和浩特市新城区新华大街", 111.67, 40.81, "蒙A"),
            new City("甘肃", "620102", "甘肃省兰州市城关区东岗西路", 103.83, 36.06, "甘A"));

    /** 先故障搭电（不要目的地），再换胎 / 拖车，最后事故拖车 */
    private static final List<Kind> KINDS = List.of(
            new Kind(1, 3, "搭电"), new Kind(1, 2, "换胎"), new Kind(1, 1, "拖车"), new Kind(0, 1, "拖车"));

    /** 一次提交。发出去之前先存库：后端在这时重启，靠它到平台上找单建没建成 */
    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Attempt {
        /** 给哪个来源建的（{@link ReportRun.Source#getSeq}） */
        private int seq;
        /** 哪天提交的（北京时间） */
        private String date;
        private String city;
        private int rescueType;
        private String categoryName;
        private Map<String, Object> body;

        /** 例：南京·故障搭电 */
        String what() {
            return city + "·" + (rescueType == 0 ? "事故" : "故障") + categoryName;
        }
    }

    /** {@code outcome} 为 null = 中途叫停，没建成 */
    public record Trial(Outcome outcome, Attempt attempt) {
    }

    private final OrderSubmitter submitter;
    private final Random random = new Random();

    public TrialOrder(OrderSubmitter submitter) {
        this.submitter = submitter;
    }

    /**
     * @param known  已经有主的单号（见 {@link OrderSubmitter#submit}）
     * @param stop   每次提交前问一句要不要停
     * @param before 每次提交前调一次；抛异常就不提交
     */
    Trial create(ReportRun.Source src, String remark, Set<String> known, BooleanSupplier stop, Consumer<Attempt> before) {
        List<City> cities = new ArrayList<>(CITIES.stream().filter(c -> src.getOrgName().contains(c.key)).toList());
        CITIES.stream().filter(c -> !cities.contains(c)).forEach(cities::add);
        List<Kind> kinds = new ArrayList<>(KINDS);
        String userName = OrderMock.randomName(random);
        String userPhone = OrderMock.randomPhone(random);
        Trial last = null;
        for (City city : cities) {
            String vehNo = OrderMock.randomPlate(city.plate, random);
            for (Kind kind : List.copyOf(kinds)) {
                if (stop.getAsBoolean()) return new Trial(null, null);
                Attempt a = new Attempt();
                a.setSeq(src.getSeq());
                a.setDate(LocalDate.now(PlatformTime.ZONE).toString());
                a.setCity(city.key);
                a.setRescueType(kind.rescueType);
                a.setCategoryName(kind.name);
                a.setBody(body(src.getOrgId(), city, kind, userName, userPhone, vehNo, remark));
                before.accept(a);
                last = new Trial(submitter.submit(a.getBody(), LocalDate.parse(a.getDate()), known), a);
                String why = last.outcome.message();
                if (last.outcome.result() != Result.REFUSED) return last;
                if (why.contains("城市尚未开通")) break;
                if (!why.contains("未开通的救援项目")) return last;
                kinds.remove(kind);
            }
            if (kinds.isEmpty()) return refused(last, "搭电、换胎、拖车都试过了");
        }
        return refused(last, cities.size() + " 个城市都试过了");
    }

    private static Trial refused(Trial last, String tried) {
        return new Trial(new Outcome(Result.REFUSED, null, last.outcome.message() + "（" + tried + "）"), last.attempt);
    }

    /** 以前没收到结果的一次提交：到平台上找建没建成。{@code why} = 当时为什么没收到 */
    Trial lookUp(Attempt a, Set<String> known, String why) {
        return new Trial(submitter.lookUp(a.getBody(), LocalDate.parse(a.getDate()), known, why), a);
    }

    private Map<String, Object> body(int orgId, City city, Kind kind, String userName, String userPhone, String vehNo, String remark) {
        double lon = jitter(city.lon);
        double lat = jitter(city.lat);
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("caseFromOrgId", orgId);
        b.put("additionalOrderFlag", 0);
        b.put("rescueType", kind.rescueType);
        b.put("rescueCategory", kind.category);
        b.put("isDragFloor", 0);
        // 事故单不带案件号平台不让建
        if (kind.rescueType == 0) b.put("accidentNo", OrderMock.randomAccidentNo(random, PlatformTime.now().getYear()));
        b.put("userName", userName);
        b.put("userPhone", Long.parseLong(userPhone));
        b.put("callInPhone", Long.parseLong(userPhone));
        b.put("userType", "0");
        b.put("userVehInfoFromFlag", 1);
        b.put("remark", remark);
        b.put("rescueCountyCode", city.county);
        b.put("rescueAddress", city.address);
        b.put("rescueLon", degrees(lon));
        b.put("rescueLat", degrees(lat));
        b.put("vehNo", vehNo);
        b.put("seatCount", 5);
        // 拖车要目的地：同区县挪几公里
        if (kind.category == 1) {
            b.put("expdestCountyCode", city.county);
            b.put("expdestAddress", city.address + "附近维修厂");
            b.put("expdestLon", degrees(lon + 0.03));
            b.put("expdestLat", degrees(lat + 0.02));
        }
        return b;
    }

    private double jitter(double v) {
        return v + (random.nextDouble() - 0.5) * 0.02;
    }

    private static String degrees(double v) {
        return String.format(Locale.ROOT, "%.6f", v);
    }
}
