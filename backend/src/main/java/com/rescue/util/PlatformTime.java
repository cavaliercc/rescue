package com.rescue.util;

import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * SOS 平台和用户都用北京时间，而容器默认 UTC（2026-11-30 实测 rescue-backend / rescue-postgres 都是 UTC）。
 * 凡是要和平台、用户对齐的「现在」（给大模型的当前时间、报备预约时间、页面上展示的记录时间）都走这里，
 * 别直接 {@code LocalDateTime.now()}——那是 UTC，北京时间 0~8 点之间连日期都差一天。
 */
public final class PlatformTime {

    public static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private PlatformTime() {
    }

    public static LocalDateTime now() {
        return LocalDateTime.now(ZONE);
    }
}
