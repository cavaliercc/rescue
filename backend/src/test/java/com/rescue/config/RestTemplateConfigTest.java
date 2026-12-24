package com.rescue.config;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.*;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestTemplate;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** 发给平台的字节：框架升级时表单格式、中文编码不能变 */
class RestTemplateConfigTest {

    private HttpServer server;
    private String url, body, type, answer = "{}";
    private RestTemplate http;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            type = ex.getRequestHeaders().getFirst("Content-Type");
            body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            byte[] out = answer.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(200, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        server.start();
        url = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
        RestTemplateConfig cfg = new RestTemplateConfig();
        ReflectionTestUtils.setField(cfg, "proxyHost", "");
        http = cfg.restTemplate();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private void post(Object payload, MediaType contentType) {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(contentType);
        http.exchange(url, HttpMethod.POST, new HttpEntity<>(payload, h), Map.class);
    }

    @Test
    void multipartKeepsChineseTextAndFiles() {
        var form = new LinkedMultiValueMap<String, Object>();
        form.add("remark", "到达现场");
        form.add("caseId", "26122400001");
        form.add("detail", Map.of("地址", "南京"));
        form.add("file", new ByteArrayResource("图".getBytes(StandardCharsets.UTF_8)) {
            @Override public String getFilename() { return "1.jpg"; }
        });
        post(form, MediaType.MULTIPART_FORM_DATA);

        assertThat(type).startsWith("multipart/form-data;");
        String boundary = type.replaceAll(".*boundary=([^;]+).*", "$1");
        assertThat(body.replace(boundary, "B").replace("\r\n", "\n")).isEqualTo("""
                --B
                Content-Disposition: form-data; name="remark"
                Content-Type: text/plain;charset=UTF-8
                Content-Length: 12

                到达现场
                --B
                Content-Disposition: form-data; name="caseId"
                Content-Type: text/plain;charset=UTF-8
                Content-Length: 11

                26122400001
                --B
                Content-Disposition: form-data; name="detail"
                Content-Type: application/json

                {"地址":"南京"}
                --B
                Content-Disposition: form-data; name="file"; filename="1.jpg"; filename*=UTF-8''1.jpg
                Content-Type: image/jpeg
                Content-Length: 3

                图
                --B--
                """);
    }

    @Test
    void chineseFileNameIsSentInTheStandardForm() {
        var form = new LinkedMultiValueMap<String, Object>();
        form.add("file", new ByteArrayResource(new byte[]{1}) {
            @Override public String getFilename() { return "苏A1_行驶证.png"; }
        });
        post(form, MediaType.MULTIPART_FORM_DATA);
        assertThat(body).contains("filename*=UTF-8''%E8%8B%8FA1_%E8%A1%8C%E9%A9%B6%E8%AF%81.png");
    }

    @Test
    void jsonAndUrlEncodedFormAreUtf8() {
        post(new java.util.LinkedHashMap<>(Map.of("remark", "到达")), MediaType.APPLICATION_JSON);
        assertThat(body).isEqualTo("{\"remark\":\"到达\"}");
        var form = new LinkedMultiValueMap<String, String>();
        form.add("name", "张 三");
        post(form, MediaType.APPLICATION_FORM_URLENCODED);
        assertThat(body).isEqualTo("name=%E5%BC%A0+%E4%B8%89");
    }

    @Test
    void readsPlatformJsonLeniently() {
        answer = "{\"retCode\":1,\"big\":2612240000100001,\"lon\":118.7865,\"data\":null,\"list\":[1]} ok";
        Map<?, ?> got = http.getForObject(url, Map.class);
        assertThat(got.get("retCode")).isEqualTo(1);
        assertThat(got.get("big")).isEqualTo(2612240000100001L);
        assertThat(got.get("lon")).isEqualTo(118.7865);
        assertThat(got.containsKey("data")).isTrue();
        assertThat(got.get("list")).isEqualTo(List.of(1));
    }
}
