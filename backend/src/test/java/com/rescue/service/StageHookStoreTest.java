package com.rescue.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class StageHookStoreTest {

    @Test
    void eachHookIsClaimedOnceAndTheLatestNoteWins() {
        StageHookStore s = new StageHookStore.Memory();
        s.add("T1", "arrived", "report", "{}", "等走到「到达」");
        s.add("T2", "arrived", "report", "{}", "等走到「到达」");
        assertNull(s.claim("T1", "signed"));
        StageHookStore.Hook h = s.claim("T1", "arrived");
        assertEquals("T1", h.taskId());
        assertNull(s.claim("T1", "arrived"), "取走一次就没了");
        assertEquals("等走到「到达」", s.latestNote("T1"));
        s.note(h.id(), "到达后：已提交", true);
        assertEquals("到达后：已提交", s.latestNote("T1"));
        assertNull(s.latestNote("T9"));
    }
}
