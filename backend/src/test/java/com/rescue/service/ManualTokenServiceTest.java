package com.rescue.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ManualTokenServiceTest {

    @Test
    void normalizeStripsWhatGetsCopiedAlongFromDevTools() {
        assertEquals("abc123", ManualTokenService.normalize("  abc123 \n"));
        assertEquals("abc123", ManualTokenService.normalize("esb-token: abc123"));
        assertEquals("abc123", ManualTokenService.normalize("ESB-TOKEN:abc123"));
        assertEquals("abc123", ManualTokenService.normalize("\"abc123\""));
        assertEquals("abc123", ManualTokenService.normalize("'abc123'"));
        assertEquals("abc123", ManualTokenService.normalize("Bearer abc123"));
        assertEquals("", ManualTokenService.normalize("   "));
        assertEquals("", ManualTokenService.normalize(null));
    }

    @Test
    void previewNeverReturnsTheWholeToken() {
        assertEquals("abcdef…wxyz", ManualTokenService.preview("abcdef0123456789wxyz"));
        assertEquals("abc…", ManualTokenService.preview("abcdefgh"));
    }

    @Test
    void roleOnlyAcceptsTheTwoSlots() {
        assertEquals("operator", ManualTokenService.role(null));
        assertEquals("supplier", ManualTokenService.role(" Supplier "));
        assertThrows(IllegalArgumentException.class, () -> ManualTokenService.role("hu"));
    }
}
