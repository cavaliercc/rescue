package com.rescue.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.http.converter.ByteArrayHttpMessageConverter;
import org.springframework.http.converter.FormHttpMessageConverter;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.ResourceHttpMessageConverter;
import org.springframework.http.converter.StringHttpMessageConverter;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.web.client.RestTemplate;

import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.Proxy;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

@Configuration
public class RestTemplateConfig {

    @Value("${http.proxy.host:}")
    private String proxyHost;

    @Value("${http.proxy.port:0}")
    private int proxyPort;

    @Bean
    @Primary
    public RestTemplate restTemplate() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(10_000);
        factory.setReadTimeout(30_000);
        if (!proxyHost.isBlank() && proxyPort > 0) {
            factory.setProxy(new Proxy(Proxy.Type.HTTP, new InetSocketAddress(proxyHost, proxyPort)));
        }
        RestTemplate rt = new RestTemplate(factory);
        // multipart/form-data 中的字符串字段默认走 ISO-8859-1，中文会变乱码；统一改 UTF-8
        for (HttpMessageConverter<?> c : rt.getMessageConverters()) {
            if (c instanceof FormHttpMessageConverter form) {
                form.setCharset(StandardCharsets.UTF_8);
                form.setMultipartCharset(StandardCharsets.UTF_8);
                List<HttpMessageConverter<?>> parts = new ArrayList<>();
                parts.add(new ByteArrayHttpMessageConverter());
                parts.add(new StringHttpMessageConverter(StandardCharsets.UTF_8));
                parts.add(new ResourceHttpMessageConverter());
                parts.add(new MappingJackson2HttpMessageConverter());
                form.setPartConverters(parts);
            }
        }
        return rt;
    }

    /**
     * PATCH 专用：上面那个走 JDK 的 HttpURLConnection，它不认 PATCH
     * （{@code java.net.ProtocolException: Invalid HTTP method: PATCH}），
     * 而平台的客户分支启停（{@code problem/detail/enable|disable/{detailId}}）只有 PATCH。
     * 这里换成 java.net.http.HttpClient，超时与代理与主 RestTemplate 保持一致。
     */
    @Bean
    public RestTemplate patchRestTemplate() {
        HttpClient.Builder client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10));
        if (!proxyHost.isBlank() && proxyPort > 0) {
            client.proxy(ProxySelector.of(new InetSocketAddress(proxyHost, proxyPort)));
        }
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(client.build());
        factory.setReadTimeout(Duration.ofSeconds(30));
        return new RestTemplate(factory);
    }
}
