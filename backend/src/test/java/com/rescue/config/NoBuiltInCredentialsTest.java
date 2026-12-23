package com.rescue.config;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 密码、密钥、令牌、设备标识不许在仓库里写默认值：要放 .env。
 * 曾经坐席密码、App 技师的登录密文和登录密钥都写在 application.yml 里，谁能看仓库谁就能用。
 */
class NoBuiltInCredentialsTest {

    /** {@code ${名字:默认值}}（compose 里是 {@code :-}） */
    private static final Pattern DEFAULTED = Pattern.compile("\\$\\{([A-Za-z0-9_.\\-]+):-?([^}]*)}");
    private static final Pattern SENSITIVE = Pattern.compile("(?i)password|secret|token|api.?key|service.?key|userid|uuid|accounts|techs|webhook.?url");
    /** 数字、开关不是密码（如 token-ttl-minutes:60） */
    private static final Pattern HARMLESS = Pattern.compile("|\\d{1,6}|true|false");
    /** 本机开发用的数据库，compose 里也不对外开放 */
    private static final Set<String> ALLOWED = Set.of("DB_PASSWORD");

    @Test
    void nothingSensitiveHasADefault() throws IOException {
        List<Path> files = new ArrayList<>(List.of(Path.of("src/main/resources/application.yml")));
        Path compose = Path.of("../docker-compose.yml");
        if (Files.exists(compose)) files.add(compose);
        try (Stream<Path> java = Files.walk(Path.of("src/main/java"))) {
            java.filter(f -> f.toString().endsWith(".java")).forEach(files::add);
        }
        assertTrue(files.size() > 50, "没找到源码");
        List<String> found = new ArrayList<>();
        for (Path f : files) {
            Matcher m = DEFAULTED.matcher(Files.readString(f));
            // 只报名字，不把值打到日志里
            while (m.find()) {
                if (SENSITIVE.matcher(m.group(1)).find() && !HARMLESS.matcher(m.group(2)).matches() && !ALLOWED.contains(m.group(1))) found.add(f.getFileName() + " " + m.group(1));
            }
        }
        assertEquals(List.of(), found);
    }
}
