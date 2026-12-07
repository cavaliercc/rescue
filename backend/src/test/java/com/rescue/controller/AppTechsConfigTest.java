package com.rescue.controller;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AppTechsConfigTest {

    @Test
    void parsesAccountsWithDeviceIdsAndDefaultPassword() {
        Map<String, ExternalAuthController.TechAccount> m = ExternalAuthController.parseAppTechs(
                " DD@1035,u1,d1 ; jishiceshi@1030,u2,d2,own ;bad@1030,u3; ;", "default");
        assertEquals(List.of("dd@1035", "jishiceshi@1030"), List.copyOf(m.keySet()));
        ExternalAuthController.TechAccount dd = m.get("dd@1035");
        assertEquals("DD@1035", dd.loginName());
        assertEquals("default", dd.password());
        assertEquals("u1", dd.appUuid());
        assertEquals("d1", dd.deviceToken());
        assertTrue(dd.plainPassword());
        assertEquals("own", m.get("jishiceshi@1030").password());
    }

    @Test
    void emptyConfigMeansNoExtraTechnicians() {
        assertTrue(ExternalAuthController.parseAppTechs("", "x").isEmpty());
        assertTrue(ExternalAuthController.parseAppTechs(null, "x").isEmpty());
    }
}
