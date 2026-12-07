package com.rescue.service;

import com.rescue.controller.ExternalOrderController;
import com.rescue.dto.ApiResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 小鹏同组联动探测：平台替这单做了就跳过，该联动没联动就记下来 */
class XpengLinkTest {

    private ExternalOrderController orders;
    private XpengLink link;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        orders = mock(ExternalOrderController.class);
        ObjectProvider<ExternalOrderController> p = mock(ObjectProvider.class);
        when(p.getObject()).thenReturn(orders);
        link = new XpengLink(p, 4098);
        link.recheckMs = 0;
        // 一组两张：A（拖车）是本单，B（搭电）是同组另一张
        when(orders.queryCaseIdListByKey("XP1")).thenReturn(ApiResponse.ok(List.of(
                Map.of("caseId", "A", "rescueCategory", 1), Map.of("caseId", "B", "rescueCategory", 3))));
    }

    private void task(String caseId, String taskId, String jisId, int status) {
        when(orders.queryRescueTaskListByCaseId(caseId)).thenReturn(ApiResponse.ok(Map.of("list", List.of(
                Map.of("taskId", "OLD" + caseId, "taskStatus", 40, "dispatchJisId", "999"),
                Map.of("taskId", taskId, "taskStatus", status, "dispatchJisId", jisId)))));
    }

    @Test
    void onlyXpengOrdersWithAWorkIdBelongToAGroup() {
        assertEquals("XP1", link.groupOf(Map.of("caseFromOrgId", 4098, "workId", "XP1")));
        assertEquals("XP1", link.groupOf(Map.of("caseFromOrgId", "4098", "workId", " XP1 ")));
        assertEquals("", link.groupOf(Map.of("caseFromOrgId", 1069, "workId", "XP1")), "别的客户的 workId 不算");
        assertEquals("", link.groupOf(Map.of("caseFromOrgId", 4098, "workId", "")));
        assertEquals(java.util.Set.of("B"), link.siblings("XP1", "A"));
        assertTrue(link.siblings("", "A").isEmpty());
    }

    @Test
    void aStepThePlatformAlreadyDidByLinkageIsSkipped() {
        task("A", "WA", "101", 30);
        XpengLink.Probe p = link.probe(XpengLink.Step.SIGN, "A", "WA", "101", "XP1");
        assertTrue(p.skip());
        assertTrue(p.note().contains("平台已联动签收"), p.note());
    }

    @Test
    void aMissingLinkageIsRecordedAndTheStepIsDoneByUs() {
        task("A", "WA", "101", 22);
        task("B", "WB", "101", 30);
        XpengLink.Probe p = link.probe(XpengLink.Step.SIGN, "A", "WA", "101", "XP1");
        assertFalse(p.skip());
        assertTrue(p.note().contains("✗ 联动没生效"), p.note());
        assertTrue(p.note().contains("B 已签收"), p.note());
    }

    @Test
    void theFirstOrderOfTheGroupGoesFirstWithoutExpectingLinkage() {
        task("A", "WA", "101", 22);
        task("B", "WB", "102", 30); // 另一位技师签收的不算
        XpengLink.Probe p = link.probe(XpengLink.Step.SIGN, "A", "WA", "101", "XP1");
        assertFalse(p.skip());
        assertTrue(p.note().contains("本单先签收"), p.note());
        assertFalse(p.note().contains("✗"));
    }

    @Test
    void arrivalLinkageNeedsTheSiblingToHaveArrived() {
        task("A", "WA", "101", 30);
        task("B", "WB", "101", 30);
        assertTrue(link.probe(XpengLink.Step.ARRIVE, "A", "WA", "101", "XP1").note().contains("本单先到达"));
        task("B", "WB", "101", 32);
        assertTrue(link.probe(XpengLink.Step.ARRIVE, "A", "WA", "101", "XP1").note().contains("✗"));
        task("A", "WA", "101", 32);
        assertTrue(link.probe(XpengLink.Step.ARRIVE, "A", "WA", "101", "XP1").skip());
    }

    @Test
    void startIsNotLinkedButAnUnexpectedStartIsFlagged() {
        task("A", "WA", "101", 32);
        task("B", "WB", "101", 33);
        XpengLink.Probe quiet = link.probe(XpengLink.Step.START, "A", "WA", "101", "XP1");
        assertFalse(quiet.skip());
        assertNull(quiet.note(), "开始不联动：同组开始了也不期望本单跟着开始");

        task("A", "WA", "101", 33);
        XpengLink.Probe odd = link.probe(XpengLink.Step.START, "A", "WA", "101", "XP1");
        assertTrue(odd.skip());
        assertTrue(odd.note().contains("⚠"), odd.note());
    }

    @Test
    void aFailedLookupNeverBlocksTheFlow() {
        when(orders.queryRescueTaskListByCaseId("A")).thenThrow(new RuntimeException("timeout"));
        XpengLink.Probe p = link.probe(XpengLink.Step.SIGN, "A", "WA", "101", "XP1");
        assertFalse(p.skip());
        assertTrue(p.note().contains("查不了联动状态"), p.note());
    }
}
