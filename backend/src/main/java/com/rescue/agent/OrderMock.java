package com.rescue.agent;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * 建单造数：救援项目字典 + 随机车主信息。{@code frontend/src/constants/rescue.ts} 与 {@code frontend/src/utils/mock.ts}
 * 的后端版（表是照抄的，两边改动要同步）。
 */
public final class OrderMock {

    private OrderMock() {
    }

    /** 救援项目 rescueCategory → 名称，与外部 SOS 平台一致 */
    static final Map<Integer, String> CATEGORIES = new LinkedHashMap<>();

    static {
        CATEGORIES.put(1, "拖车");
        CATEGORIES.put(2, "换胎");
        CATEGORIES.put(3, "搭电");
        CATEGORIES.put(4, "困境救援");
        CATEGORIES.put(5, "特殊困境救援");
        CATEGORIES.put(6, "车库牵引");
        CATEGORIES.put(7, "简单困境");
        CATEGORIES.put(8, "送油");
        CATEGORIES.put(9, "特殊救援");
        CATEGORIES.put(10, "加小轮");
        CATEGORIES.put(11, "拖车+加小轮");
        CATEGORIES.put(12, "地库+加小轮");
        CATEGORIES.put(13, "困境+拖车");
        CATEGORIES.put(14, "地库+拖车");
        CATEGORIES.put(15, "拖车无油无电");
        CATEGORIES.put(16, "充气");
        CATEGORIES.put(17, "加车衣");
        CATEGORIES.put(18, "送水");
        CATEGORIES.put(19, "备用钥匙取送");
        CATEGORIES.put(20, "小修");
        CATEGORIES.put(21, "送防冻液");
        CATEGORIES.put(22, "拖车+搭电");
        CATEGORIES.put(23, "新能源车充电");
        CATEGORIES.put(24, "简单困境+拖车");
        CATEGORIES.put(25, "代客充电");
        CATEGORIES.put(26, "拖车充电");
        CATEGORIES.put(31, "吊车");
        CATEGORIES.put(32, "现场救援(平安)");
        CATEGORIES.put(33, "拖车+吊车");
        CATEGORIES.put(34, "大灾救援");
        CATEGORIES.put(35, "叉车");
        CATEGORIES.put(36, "拖拉机/牵引车");
        CATEGORIES.put(37, "勾车");
        CATEGORIES.put(41, "使用灭火器");
        CATEGORIES.put(42, "下水穿绳(非冬季)");
        CATEGORIES.put(43, "潜水穿绳(非冬季)");
        CATEGORIES.put(44, "使用重型托架");
        CATEGORIES.put(45, "等候费用");
        CATEGORIES.put(56, "城市住宿关怀");
        CATEGORIES.put(61, "车辆定期保养");
        CATEGORIES.put(65, "货车救援");
    }

    /** 需要目的地（拖/吊/牵引类）的救援项目；其它项目（搭电/换胎/送油…）建单不带目的地 */
    static final Set<Integer> CATEGORIES_NEED_DEST = Set.of(1, 6, 11, 12, 13, 14, 15, 22, 24, 26, 33);

    /** 项目可以给编号（3 / "3"）或名称（"搭电"）；对不上回 null */
    static Integer categoryOf(Object v) {
        if (v == null) return null;
        String s = String.valueOf(v).trim();
        if (s.isEmpty()) return null;
        try {
            int code = (int) Double.parseDouble(s);
            return CATEGORIES.containsKey(code) ? code : null;
        } catch (NumberFormatException ignored) {
            // 按名称找
        }
        for (Map.Entry<Integer, String> e : CATEGORIES.entrySet()) {
            if (e.getValue().equals(s)) return e.getKey();
        }
        // 口头叫法：「地库」就是车库牵引
        if (s.equals("地库") || s.equals("地库牵引")) return 6;
        return null;
    }

    private static final Map<String, String> PROVINCE_ABBR = pairs(
            "北京市", "京", "天津市", "津", "河北省", "冀", "山西省", "晋", "内蒙古自治区", "蒙", "辽宁省", "辽",
            "吉林省", "吉", "黑龙江省", "黑", "上海市", "沪", "江苏省", "苏", "浙江省", "浙", "安徽省", "皖",
            "福建省", "闽", "江西省", "赣", "山东省", "鲁", "河南省", "豫", "湖北省", "鄂", "湖南省", "湘",
            "广东省", "粤", "广西壮族自治区", "桂", "海南省", "琼", "重庆市", "渝", "四川省", "川", "贵州省", "贵",
            "云南省", "云", "西藏自治区", "藏", "陕西省", "陕", "甘肃省", "甘", "青海省", "青", "宁夏回族自治区", "宁",
            "新疆维吾尔自治区", "新");

    /** 地市 → 完整车牌前缀（只收录常用省份，其余走省简称 + A 兜底） */
    private static final Map<String, String> CITY_PLATE = pairs(
            "北京市", "京A", "上海市", "沪A", "天津市", "津A", "重庆市", "渝A", "南京市", "苏A", "无锡市", "苏B",
            "徐州市", "苏C", "常州市", "苏D", "苏州市", "苏E", "南通市", "苏F", "连云港市", "苏G", "淮安市", "苏H",
            "盐城市", "苏J", "扬州市", "苏K", "镇江市", "苏L", "泰州市", "苏M", "宿迁市", "苏N", "杭州市", "浙A",
            "宁波市", "浙B", "温州市", "浙C", "绍兴市", "浙D", "湖州市", "浙E", "嘉兴市", "浙F", "金华市", "浙G",
            "衢州市", "浙H", "台州市", "浙J", "丽水市", "浙K", "舟山市", "浙L", "合肥市", "皖A", "芜湖市", "皖B",
            "蚌埠市", "皖C", "淮南市", "皖D", "马鞍山市", "皖E", "淮北市", "皖F", "铜陵市", "皖G", "安庆市", "皖H",
            "黄山市", "皖J", "阜阳市", "皖K", "宿州市", "皖L", "滁州市", "皖M", "六安市", "皖N", "宣城市", "皖P",
            "池州市", "皖R", "亳州市", "皖S", "济南市", "鲁A", "青岛市", "鲁B", "淄博市", "鲁C", "枣庄市", "鲁D",
            "东营市", "鲁E", "烟台市", "鲁F", "潍坊市", "鲁G", "济宁市", "鲁H", "泰安市", "鲁J", "威海市", "鲁K",
            "日照市", "鲁L", "滨州市", "鲁M", "德州市", "鲁N", "聊城市", "鲁P", "临沂市", "鲁Q", "菏泽市", "鲁R",
            "广州市", "粤A", "深圳市", "粤B", "珠海市", "粤C", "汕头市", "粤D", "佛山市", "粤E", "韶关市", "粤F",
            "湛江市", "粤G", "肇庆市", "粤H", "江门市", "粤J", "茂名市", "粤K", "惠州市", "粤L", "梅州市", "粤M",
            "汕尾市", "粤N", "河源市", "粤P", "阳江市", "粤Q", "清远市", "粤R", "东莞市", "粤S", "中山市", "粤T",
            "潮州市", "粤U", "揭阳市", "粤V", "云浮市", "粤W", "郑州市", "豫A", "开封市", "豫B", "洛阳市", "豫C",
            "平顶山市", "豫D", "安阳市", "豫E", "鹤壁市", "豫F", "新乡市", "豫G", "焦作市", "豫H", "濮阳市", "豫J",
            "许昌市", "豫K", "漯河市", "豫L", "三门峡市", "豫M", "商丘市", "豫N", "周口市", "豫P", "驻马店市", "豫Q",
            "南阳市", "豫R", "信阳市", "豫S", "石家庄市", "冀A", "唐山市", "冀B", "秦皇岛市", "冀C", "邯郸市", "冀D",
            "邢台市", "冀E", "保定市", "冀F", "张家口市", "冀G", "承德市", "冀H", "沧州市", "冀J", "廊坊市", "冀R",
            "衡水市", "冀T", "武汉市", "鄂A", "黄石市", "鄂B", "十堰市", "鄂C", "荆州市", "鄂D", "宜昌市", "鄂E",
            "襄阳市", "鄂F", "鄂州市", "鄂G", "荆门市", "鄂H", "黄冈市", "鄂J", "孝感市", "鄂K", "咸宁市", "鄂L",
            "随州市", "鄂S", "长沙市", "湘A", "株洲市", "湘B", "湘潭市", "湘C", "衡阳市", "湘D", "邵阳市", "湘E",
            "岳阳市", "湘F", "张家界市", "湘G", "益阳市", "湘H", "常德市", "湘J", "娄底市", "湘K", "郴州市", "湘L",
            "永州市", "湘M", "怀化市", "湘N", "成都市", "川A", "绵阳市", "川B", "自贡市", "川C", "攀枝花市", "川D",
            "泸州市", "川E", "德阳市", "川F", "广元市", "川H", "遂宁市", "川J", "内江市", "川K", "乐山市", "川L",
            "资阳市", "川M", "宜宾市", "川Q", "南充市", "川R", "达州市", "川S", "雅安市", "川T", "广安市", "川X",
            "巴中市", "川Y", "眉山市", "川Z", "福州市", "闽A", "莆田市", "闽B", "泉州市", "闽C", "厦门市", "闽D",
            "漳州市", "闽E", "龙岩市", "闽F", "三明市", "闽G", "南平市", "闽H", "宁德市", "闽J", "南昌市", "赣A",
            "赣州市", "赣B", "宜春市", "赣C", "吉安市", "赣D", "上饶市", "赣E", "抚州市", "赣F", "九江市", "赣G",
            "景德镇市", "赣H", "萍乡市", "赣J", "新余市", "赣K", "鹰潭市", "赣L", "西安市", "陕A", "铜川市", "陕B",
            "宝鸡市", "陕C", "咸阳市", "陕D", "渭南市", "陕E", "汉中市", "陕F", "安康市", "陕G", "商洛市", "陕H",
            "延安市", "陕J", "榆林市", "陕K", "沈阳市", "辽A", "大连市", "辽B", "鞍山市", "辽C", "抚顺市", "辽D",
            "本溪市", "辽E", "丹东市", "辽F", "锦州市", "辽G", "营口市", "辽H", "阜新市", "辽J", "辽阳市", "辽K",
            "盘锦市", "辽L", "铁岭市", "辽M", "朝阳市", "辽N", "葫芦岛市", "辽P");

    private static Map<String, String> pairs(String... kv) {
        Map<String, String> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        return m;
    }

    /** 由省 + 地市推导车牌前缀，未收录时回退「省简称 + A」，都取不到回「苏A」 */
    static String platePrefixOf(String province, String city) {
        if (city != null && CITY_PLATE.containsKey(city)) return CITY_PLATE.get(city);
        String abbr = province == null ? null : PROVINCE_ABBR.get(province);
        return abbr != null ? abbr + "A" : "苏A";
    }

    // 车牌序号不用 I / O，避免与 1 / 0 混淆
    private static final String PLATE_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ";
    private static final String DIGITS = "0123456789";
    private static final String SURNAMES = "赵钱孙李周吴郑王冯陈褚卫蒋沈韩杨朱秦尤许何吕施张孔曹严华金魏陶姜戚谢邹喻柏水窦章";
    private static final String GIVEN_NAMES = "伟芳娜秀英敏静丽强磊洋艳勇军杰娟涛明超秀霞平刚桂英建华文博宇轩浩然子涵梓萱";

    private static char pick(String s, Random r) {
        return s.charAt(r.nextInt(s.length()));
    }

    /** 随机民用车牌：前缀 + 1 位字母 + 4 位数字，例：苏AB0065 */
    public static String randomPlate(String prefix, Random r) {
        StringBuilder sb = new StringBuilder(prefix).append(pick(PLATE_CHARS, r));
        for (int i = 0; i < 4; i++) sb.append(pick(DIGITS, r));
        return sb.toString();
    }

    /** 随机中文姓名（2~3 字） */
    public static String randomName(Random r) {
        int len = r.nextDouble() < 0.6 ? 2 : 1;
        StringBuilder sb = new StringBuilder().append(pick(SURNAMES, r));
        for (int i = 0; i < len; i++) sb.append(pick(GIVEN_NAMES, r));
        return sb.toString();
    }

    /** 随机手机号：1 + [3-9] + 9 位数字 */
    public static String randomPhone(Random r) {
        StringBuilder sb = new StringBuilder("1").append(pick("3456789", r));
        for (int i = 0; i < 9; i++) sb.append(pick(DIGITS, r));
        return sb.toString();
    }

    /**
     * 随机事故案件号：C0211 + 4 位 + 年份 + 6 位（与一体化事故订单页 ClaimOrderView 的报案号同格式）。
     * 平台事故单（rescueType=0）建单必填 accidentNo，否则回「事故必填事故案件号」。
     */
    public static String randomAccidentNo(Random r, int year) {
        StringBuilder sb = new StringBuilder("C0211");
        for (int i = 0; i < 4; i++) sb.append(pick(DIGITS, r));
        sb.append(year);
        for (int i = 0; i < 6; i++) sb.append(pick(DIGITS, r));
        return sb.toString();
    }
}
