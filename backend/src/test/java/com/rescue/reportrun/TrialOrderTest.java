package com.rescue.reportrun;

import com.rescue.multiorder.OrderSubmitter;
import com.rescue.multiorder.OrderSubmitter.Outcome;
import com.rescue.multiorder.OrderSubmitter.Result;
import com.rescue.reportrun.TrialOrder.Attempt;
import com.rescue.reportrun.TrialOrder.Trial;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 给一个来源试着建单：先试名字里的城市，按平台的拒绝原因换城市 / 换项目，别的原因不再试 */
class TrialOrderTest {

    private static final String NO_CITY = "订单创建失败：此城市尚未开通救援，请联系管理员";
    private static final String NO_KIND = "订单创建失败：未开通的救援项目";

    private OrderSubmitter submitter;
    private TrialOrder trials;
    /** 每次提交的 城市·项目，按先后 */
    private final List<String> tried = new ArrayList<>();
    private final List<Attempt> saved = new ArrayList<>();
    private Function<Attempt, Outcome> platform = a -> new Outcome(Result.BUILT, "2612230000001", "");

    @BeforeEach
    void setUp() {
        submitter = mock(OrderSubmitter.class);
        when(submitter.submit(anyMap(), any(), any())).thenAnswer(inv -> {
            Attempt a = saved.get(saved.size() - 1);
            assertEquals(a.getBody(), inv.getArgument(0), "发出去的就是刚存下的那一次");
            tried.add(a.what());
            return platform.apply(a);
        });
        trials = new TrialOrder(submitter);
    }

    private Trial create(String orgName) {
        ReportRun.Source s = new ReportRun.Source();
        s.setSeq(7);
        s.setOrgId(1000123);
        s.setOrgName(orgName);
        return trials.create(s, "报备用例批量自动建单", Set.of(), () -> false, saved::add);
    }

    private static Outcome refused(String why) {
        return new Outcome(Result.REFUSED, null, why);
    }

    @Test
    void firstTriesTheCityInTheNameWithABatteryJump() {
        Trial t = create("人保财险盐城分公司");

        assertEquals("2612230000001", t.outcome().caseId());
        assertEquals(List.of("盐城·故障搭电"), tried);
        Map<String, Object> b = t.attempt().getBody();
        assertEquals(1000123, b.get("caseFromOrgId"));
        assertEquals("报备用例批量自动建单", b.get("remark"), "取消时靠备注认出是测试单");
        assertEquals("320902", b.get("rescueCountyCode"));
        assertTrue(String.valueOf(b.get("vehNo")).startsWith("苏J"), "车牌跟着城市走");
        assertTrue(String.valueOf(b.get("rescueLon")).matches("120\\.1[5-7]\\d{4}"), "坐标在城市附近，6 位小数：" + b.get("rescueLon"));
        assertFalse(b.containsKey("expdestAddress"), "搭电不要目的地");
        assertFalse(b.containsKey("accidentNo"), "故障单没有事故案件号");
        assertEquals(7, t.attempt().getSeq());
    }

    @Test
    void movesToTheNextCityWhenThisOneIsNotOpen() {
        platform = a -> a.getCity().equals("杭州") ? new Outcome(Result.BUILT, "1", "") : refused(NO_CITY);
        Trial t = create("某保险公司");

        assertTrue(t.outcome().built());
        assertEquals(List.of("南京·故障搭电", "苏州·故障搭电", "无锡·故障搭电", "盐城·故障搭电", "杭州·故障搭电"), tried,
                "城市没开通就不用在这个城市再试别的项目");
        Set<Object> plates = new HashSet<>();
        saved.forEach(a -> plates.add(a.getBody().get("vehNo")));
        assertEquals(5, plates.size(), "每个城市换一个车牌，查有没有建成时不会认错");
        assertEquals(1, saved.stream().map(a -> a.getBody().get("userPhone")).distinct().count());
    }

    @Test
    void neverRetriesAProjectThisSourceDoesNotHave() {
        // 只开了事故拖车，而且只在上海
        platform = a -> a.getRescueType() == 1 ? refused(NO_KIND) : a.getCity().equals("上海") ? new Outcome(Result.BUILT, "1", "") : refused(NO_CITY);
        Trial t = create("太保安徽");

        assertEquals("上海·事故拖车", t.attempt().what());
        assertEquals(List.of("安徽·故障搭电", "安徽·故障换胎", "安徽·故障拖车", "安徽·事故拖车", "南京·事故拖车"), tried.subList(0, 5));
        assertTrue(tried.stream().skip(3).allMatch(x -> x.endsWith("事故拖车")), "没开通的项目换哪个城市都不会通");
        Map<String, Object> b = t.attempt().getBody();
        assertTrue(String.valueOf(b.get("accidentNo")).length() > 5, "事故单不带案件号平台不让建");
        assertEquals(b.get("rescueCountyCode"), b.get("expdestCountyCode"));
        assertTrue(Double.parseDouble((String) b.get("expdestLat")) > Double.parseDouble((String) b.get("rescueLat")), "拖车要有个不一样的目的地");
    }

    @Test
    void givesUpWhenNoProjectIsOpen() {
        platform = a -> refused(NO_KIND);
        Trial t = create("某保险公司");

        assertEquals(4, tried.size());
        assertEquals(Result.REFUSED, t.outcome().result());
        assertEquals(NO_KIND + "（搭电、换胎、拖车都试过了）", t.outcome().message());
    }

    @Test
    void triesEveryCityOnceThenGivesUp() {
        platform = a -> refused(NO_CITY);
        Trial t = create("平安产险广东");

        assertEquals(36, tried.size());
        assertEquals("广东·故障搭电", tried.get(0));
        assertEquals(36, new HashSet<>(tried).size());
        assertEquals(NO_CITY + "（36 个城市都试过了）", t.outcome().message());
    }

    @Test
    void otherReasonsAreFinal() {
        platform = a -> refused("该客户今日创建次数已达上限");
        Trial t = create("某保险公司");

        assertEquals(1, tried.size());
        assertEquals("该客户今日创建次数已达上限", t.outcome().message());
    }

    @Test
    void anUnclearAnswerIsNeverRetriedElsewhere() {
        // 可能已经建成了，再换个城市建就成了两单
        for (Result r : List.of(Result.MISSING, Result.UNCLEAR, Result.SILENT, Result.NOT_SENT)) {
            tried.clear();
            platform = a -> new Outcome(r, null, "此城市尚未开通救援");
            assertEquals(r, create("某保险公司").outcome().result());
            assertEquals(1, tried.size(), r.name());
        }
    }

    @Test
    void asksBeforeEverySubmissionWhetherToStop() {
        platform = a -> refused(NO_CITY);
        ReportRun.Source s = new ReportRun.Source();
        s.setOrgName("某保险公司");
        Trial t = trials.create(s, "x", Set.of(), () -> tried.size() == 3, saved::add);

        assertNull(t.outcome());
        assertEquals(3, tried.size());
    }

    @Test
    void nothingIsSentWhenTheAttemptCannotBeSaved() {
        ReportRun.Source s = new ReportRun.Source();
        s.setOrgName("某保险公司");
        assertThrows(IllegalStateException.class, () -> trials.create(s, "x", Set.of(), () -> false, a -> {
            throw new IllegalStateException("库连不上");
        }));
        assertTrue(tried.isEmpty(), "存不下来就不能提交，否则重启后不知道提交过");
    }
}
