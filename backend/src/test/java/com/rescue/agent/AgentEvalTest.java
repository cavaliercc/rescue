package com.rescue.agent;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.SerializationFeature;
import com.rescue.controller.ExternalAuthController;
import com.rescue.controller.ExternalOrderController;
import com.rescue.controller.ProblemReportCfgController;
import com.rescue.controller.ReportController;
import com.rescue.service.ReportSimulationService;
import com.rescue.service.TaskService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * AI助手回归评测：一句话 → 应该调哪些工具、带什么参数。用真实大模型、线上同一份系统提示词和工具定义，
 * 工具全是 mock——不碰平台、不建单。默认只看第一轮；用例给了 {@code rounds} 就把 {@code fake} 里的假结果喂回去接着跑，
 * 看整个过程（抓「第一步报错后开始乱试」这类问题）。用例在 {@code src/test/resources/agent-eval/cases.json}。
 *
 * <p>平时 {@code mvn test} 跳过；要跑：
 * <pre>
 * AGENT_EVAL=1 LLM_BASE_URL=… LLM_API_KEY=… LLM_MODEL=… mvn test -Dtest=AgentEvalTest
 * </pre>
 * 可选：{@code AGENT_EVAL_REPEAT}（每句跑几次，默认 1）、{@code AGENT_EVAL_ONLY}（用例 id 正则）、
 * {@code AGENT_EVAL_THREADS}（并发，默认 4）、{@code AGENT_EVAL_MIN}（及格通过率，默认 0.95）。
 * 报告写到 {@code target/agent-eval/report.md}，工具 schema 导出到 {@code target/agent-eval/tools.json}。
 *
 * <p>用例字段：{@code id}、{@code say}（用户这句话）、{@code history}（之前的 user / assistant 文本，可选）、
 * {@code auto}（免确认，默认 false）、{@code expect}（第一轮必须调的工具名，顺序不限；空数组 = 不该调工具，直接回答 / 反问；不写 = 不检查）、
 * {@code args}（工具名 → 参数要求：值相等；字符串以 {@code ~} 开头按正则；{@code null} = 不该带这个参数；数组按元素集合比）、
 * {@code allowExtra}（允许多调 expect 以外的工具，默认 false）、{@code forbid}（绝不能调的工具）、{@code note}（为什么有这条）、
 * {@code rounds}（最多跑几轮，默认 1）、{@code fake}（工具名 → 喂回去的结果；没写的工具回 {@code {"ok":true}}）、
 * {@code maxCalls}（工具名 → 最多调几次，抓「报错后换参数硬试」）、
 * {@code replyHas} / {@code replyLacks}（最后回复必须 / 不能匹配的正则；要看最终回复就给够 {@code rounds}）。
 * 另外每条都查：回复里出现的订单号（26 开头 13 位）必须在用户的话、历史、工具参数或假结果里出现过——不许编单号。
 * 多轮时 expect / forbid / args 针对所有轮的调用。
 */
@EnabledIfEnvironmentVariable(named = "AGENT_EVAL", matches = "1")
class AgentEvalTest {

    private static final ObjectMapper MAPPER = JsonMapper.builderWithJackson2Defaults().build();

    record Case(String id, String note, String say, List<Map<String, Object>> history, boolean auto,
                List<String> expect, Map<String, Map<String, Object>> args, boolean allowExtra, List<String> forbid,
                Integer rounds, Map<String, Object> fake, Map<String, Integer> maxCalls,
                List<String> replyHas, List<String> replyLacks) {
    }

    record Call(String name, Map<String, Object> args, String raw, int round) {
        @Override
        public String toString() {
            return (round > 1 ? "第" + round + "轮 " : "") + name + raw;
        }
    }

    record Run(Case c, int attempt, List<Call> calls, String reply, List<String> problems, long ms) {
        boolean passed() {
            return problems.isEmpty();
        }
    }

    @Test
    void toolChoiceMatchesTheCases() throws Exception {
        AgentToolRegistry registry = registry();
        LlmClient llm = llm();
        List<Case> cases = cases();
        String only = env("AGENT_EVAL_ONLY", "");
        if (!only.isBlank()) {
            Pattern p = Pattern.compile(only);
            cases = cases.stream().filter(c -> p.matcher(c.id()).find()).toList();
        }
        int repeat = Integer.parseInt(env("AGENT_EVAL_REPEAT", "1"));
        double min = Double.parseDouble(env("AGENT_EVAL_MIN", "0.95"));
        Path out = Path.of("target", "agent-eval");
        Files.createDirectories(out);
        Files.writeString(out.resolve("tools.json"),
                MAPPER.rebuild().enable(SerializationFeature.INDENT_OUTPUT).build().writeValueAsString(registry.openAiTools()));
        checkCasesNameRealTools(cases, registry);

        ExecutorService pool = Executors.newFixedThreadPool(Integer.parseInt(env("AGENT_EVAL_THREADS", "4")));
        List<Future<Run>> futures = new ArrayList<>();
        for (Case c : cases) {
            for (int i = 1; i <= repeat; i++) {
                int attempt = i;
                futures.add(pool.submit(() -> runOne(c, attempt, llm, registry)));
            }
        }
        List<Run> runs = new ArrayList<>();
        for (Future<Run> f : futures) runs.add(f.get());
        pool.shutdown();

        long passed = runs.stream().filter(Run::passed).count();
        double rate = runs.isEmpty() ? 1 : (double) passed / runs.size();
        String report = report(runs, llm.model(), repeat, rate);
        Files.writeString(out.resolve("report.md"), report);
        System.out.println(report);
        assertTrue(rate >= min, String.format(Locale.ROOT, "通过率 %.1f%% 低于 %.0f%%，详情见 target/agent-eval/report.md",
                rate * 100, min * 100));
    }

    // ── 跑一句 ────────────────────────────────────────────────────

    private static Run runOne(Case c, int attempt, LlmClient llm, AgentToolRegistry registry) {
        long start = System.currentTimeMillis();
        List<Map<String, Object>> history = new ArrayList<>();
        if (c.history() != null) history.addAll(c.history());
        history.add(Map.of("role", "user", "content", c.say()));
        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(new LinkedHashMap<>(Map.of("role", "system", "content", AgentService.systemPrompt(c.auto()))));
        messages.addAll(AgentService.sanitize(history));
        int rounds = c.rounds() == null ? 1 : Math.max(1, c.rounds());
        try {
            List<Call> all = new ArrayList<>();
            String reply = "";
            for (int round = 1; round <= rounds; round++) {
                Map<String, Object> answer = llm.chat(messages, registry.openAiTools());
                List<Call> calls = calls(answer, round);
                reply = answer.get("content") == null ? "" : String.valueOf(answer.get("content"));
                all.addAll(calls);
                if (calls.isEmpty() || round == rounds) break;
                feedFakes(messages, answer, c.fake());
            }
            List<String> problems = new ArrayList<>(judge(c, all));
            problems.addAll(judgeReply(c, all, reply));
            return new Run(c, attempt, all, reply, problems, System.currentTimeMillis() - start);
        } catch (RuntimeException e) {
            return new Run(c, attempt, List.of(), "", List.of("调用大模型失败：" + e.getMessage()),
                    System.currentTimeMillis() - start);
        }
    }

    /** 把这一轮的调用和假结果接到对话后面，跟 AgentService 的格式一样 */
    @SuppressWarnings("unchecked")
    private static void feedFakes(List<Map<String, Object>> messages, Map<String, Object> answer, Map<String, Object> fake) {
        Map<String, Object> assistant = new LinkedHashMap<>();
        assistant.put("role", "assistant");
        assistant.put("content", answer.get("content") == null ? "" : answer.get("content"));
        assistant.put("tool_calls", answer.get("tool_calls"));
        messages.add(assistant);
        for (Object o : (List<Object>) answer.get("tool_calls")) {
            Map<?, ?> m = (Map<?, ?>) o;
            Map<?, ?> fn = (Map<?, ?>) m.get("function");
            Object result = fake == null ? null : fake.get(String.valueOf(fn.get("name")));
            Map<String, Object> tool = new LinkedHashMap<>();
            tool.put("role", "tool");
            tool.put("tool_call_id", m.get("id"));
            try {
                tool.put("content", MAPPER.writeValueAsString(result == null ? Map.of("ok", true) : result));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            messages.add(tool);
        }
    }

    static List<Call> calls(Map<String, Object> answer) {
        return calls(answer, 1);
    }

    @SuppressWarnings("unchecked")
    static List<Call> calls(Map<String, Object> answer, int round) {
        List<Call> out = new ArrayList<>();
        if (!(answer.get("tool_calls") instanceof List<?> list)) return out;
        for (Object o : list) {
            if (!(o instanceof Map<?, ?> m) || !(m.get("function") instanceof Map<?, ?> fn)) continue;
            String raw = fn.get("arguments") == null ? "{}" : String.valueOf(fn.get("arguments"));
            Map<String, Object> args;
            try {
                args = raw.isBlank() ? Map.of() : MAPPER.readValue(raw, new TypeReference<Map<String, Object>>() {});
            } catch (Exception e) {
                args = Map.of("__invalid_json__", raw);
            }
            out.add(new Call(String.valueOf(fn.get("name")), args, raw, round));
        }
        return out;
    }

    /** 不符合的地方；空 = 通过 */
    static List<String> judge(Case c, List<Call> calls) {
        List<String> problems = new ArrayList<>();
        Set<String> got = new LinkedHashSet<>();
        for (Call k : calls) got.add(k.name());
        // expect 不写（null）= 不管调了什么，只看 forbid / args；[] = 一个工具都不该调
        List<String> expect = c.expect() == null ? List.of() : c.expect();
        if (c.expect() != null && expect.isEmpty() && !got.isEmpty()) {
            problems.add("不该调工具，却调了 " + got);
        }
        for (String e : expect) {
            if (!got.contains(e)) problems.add("没调 " + e);
        }
        if (!c.allowExtra() && !expect.isEmpty()) {
            Set<String> extra = new TreeSet<>(got);
            extra.removeAll(expect);
            if (!extra.isEmpty()) problems.add("多调了 " + extra);
        }
        if (c.forbid() != null) {
            for (String f : c.forbid()) if (got.contains(f)) problems.add("调了禁止的 " + f);
        }
        if (c.maxCalls() != null) {
            for (Map.Entry<String, Integer> m : c.maxCalls().entrySet()) {
                long n = calls.stream().filter(k -> k.name().equals(m.getKey())).count();
                if (n > m.getValue()) problems.add(m.getKey() + " 调了 " + n + " 次（最多 " + m.getValue() + "）");
            }
        }
        if (c.args() != null) {
            for (Map.Entry<String, Map<String, Object>> e : c.args().entrySet()) {
                List<Call> same = calls.stream().filter(k -> k.name().equals(e.getKey())).toList();
                if (same.isEmpty()) continue;   // 没调已经记过了
                for (Call k : same) {
                    for (Map.Entry<String, Object> want : e.getValue().entrySet()) {
                        String why = argMismatch(want.getValue(), k.args().get(want.getKey()), k.args().containsKey(want.getKey()));
                        if (why != null) problems.add(e.getKey() + "." + want.getKey() + " " + why);
                    }
                }
            }
        }
        return problems;
    }

    private static final Pattern CASE_ID = Pattern.compile("(?<!\\d)26\\d{11}(?!\\d)");

    /** 最后回复：replyHas / replyLacks，以及不许出现上下文里没有的订单号 */
    static List<String> judgeReply(Case c, List<Call> calls, String reply) {
        List<String> problems = new ArrayList<>();
        String r = reply == null ? "" : reply;
        if (c.replyHas() != null) {
            for (String re : c.replyHas()) if (!Pattern.compile(re).matcher(r).find()) problems.add("回复里没有 /" + re + "/");
        }
        if (c.replyLacks() != null) {
            for (String re : c.replyLacks()) if (Pattern.compile(re).matcher(r).find()) problems.add("回复里不该有 /" + re + "/");
        }
        StringBuilder known = new StringBuilder(c.say());
        try {
            if (c.history() != null) known.append(MAPPER.writeValueAsString(c.history()));
            if (c.fake() != null) known.append(MAPPER.writeValueAsString(c.fake()));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        for (Call k : calls) known.append(k.raw());
        Set<String> invented = new TreeSet<>();
        var m = CASE_ID.matcher(r);
        while (m.find()) if (known.indexOf(m.group()) < 0) invented.add(m.group());
        if (!invented.isEmpty()) problems.add("回复里编了订单号 " + invented);
        return problems;
    }

    static String argMismatch(Object want, Object got, boolean present) {
        if (want == null) return present && got != null ? "不该带，却是 " + got : null;
        if (!present || got == null) return "缺了（要 " + want + "）";
        if (want instanceof String s && s.startsWith("~")) {
            return Pattern.compile(s.substring(1)).matcher(norm(got)).find() ? null : "是 " + got + "，不匹配 " + s.substring(1);
        }
        if (want instanceof Collection<?> w) {
            if (!(got instanceof Collection<?> g)) return "是 " + got + "，要数组 " + w;
            Set<String> a = new TreeSet<>();
            Set<String> b = new TreeSet<>();
            w.forEach(x -> a.add(norm(x)));
            g.forEach(x -> b.add(norm(x)));
            return a.equals(b) ? null : "是 " + b + "，要 " + a;
        }
        return norm(want).equals(norm(got)) ? null : "是 " + got + "，要 " + want;
    }

    /** 1 / 1.0 / "1" 一视同仁；true / "true" 一视同仁 */
    static String norm(Object o) {
        String s = String.valueOf(o).trim();
        if (s.matches("-?\\d+\\.0+")) s = s.substring(0, s.indexOf('.'));
        return s;
    }

    // ── 准备 ────────────────────────────────────────────────────

    static List<Case> cases() throws Exception {
        try (InputStream in = AgentEvalTest.class.getResourceAsStream("/agent-eval/cases.json")) {
            Objects.requireNonNull(in, "找不到 agent-eval/cases.json");
            return MAPPER.readValue(in, new TypeReference<List<Case>>() {});
        }
    }

    /** 用例里写错工具名就直接报，免得永远「没调 xxx」 */
    static void checkCasesNameRealTools(List<Case> cases, AgentToolRegistry registry) {
        Set<String> names = new LinkedHashSet<>();
        registry.all().forEach(t -> names.add(t.name()));
        for (Case c : cases) {
            List<String> all = new ArrayList<>();
            if (c.expect() != null) all.addAll(c.expect());
            if (c.forbid() != null) all.addAll(c.forbid());
            if (c.args() != null) all.addAll(c.args().keySet());
            if (c.fake() != null) all.addAll(c.fake().keySet());
            if (c.maxCalls() != null) all.addAll(c.maxCalls().keySet());
            for (String n : all) assertTrue(names.contains(n), "用例 " + c.id() + " 里的工具 " + n + " 不存在");
        }
    }

    static AgentToolRegistry registry() {
        RescueAgentTools tools = new RescueAgentTools(
                mock(ExternalOrderController.class),
                mock(ExternalAuthController.class),
                mock(TaskService.class),
                mock(ReportController.class),
                mock(ProblemReportCfgController.class),
                mock(ReportSimulationService.class),
                mock(OrderSimulation.class),
                mock(OrderCreation.class),
                mock(BatchSimulation.class),
                mock(ReportFiling.class),
                mock(ActionLog.class),
                mock(OrderResume.class),
                mock(OrderClosing.class),
                mock(TechBusy.class),
                mock(OrderDispatch.class),
                mock(OrderOperations.class),
                mock(OrderAudit.class),
                mock(OrderDuty.class),
                mock(OrderRespond.class),
                JsonMapper.builderWithJackson2Defaults().build());
        tools.setSettlement(mock(OrderSettlement.class));
        tools.setCostAdjust(mock(OrderCostAdjust.class));
        tools.setBatchCancel(mock(OrderBatchCancel.class));
        tools.setH5(mock(OrderH5.class));
        tools.setSupplierReturn(mock(SupplierReturn.class));
        tools.setXpeng(mock(XpengOrders.class));
        tools.setXpengRunner(mock(XpengCaseRunner.class));
        tools.setInsurer(mock(OrderInsurer.class));
        return new AgentToolRegistry(tools.all(), JsonMapper.builderWithJackson2Defaults().build());
    }

    private static LlmClient llm() {
        LlmClient llm = new LlmClient(env("LLM_BASE_URL", ""), env("LLM_API_KEY", ""), env("LLM_MODEL", ""),
                Integer.parseInt(env("LLM_TIMEOUT_SECONDS", "120")), Boolean.parseBoolean(env("LLM_USE_PROXY", "false")),
                env("HTTP_PROXY_HOST", ""), Integer.parseInt(env("HTTP_PROXY_PORT", "0")));
        String missing = llm.missingConfig();
        assertTrue(missing == null, "大模型未配置：" + missing);
        return llm;
    }

    private static String env(String k, String def) {
        String v = System.getenv(k);
        return v == null || v.isBlank() ? def : v.trim();
    }

    // ── 报告 ────────────────────────────────────────────────────

    private static String report(List<Run> runs, String model, int repeat, double rate) {
        StringBuilder sb = new StringBuilder();
        long passed = runs.stream().filter(Run::passed).count();
        sb.append("# AI助手回归评测\n\n")
                .append("- 时间：").append(com.rescue.util.PlatformTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))).append("\n")
                .append("- 模型：").append(model).append("，每句 ").append(repeat).append(" 次\n")
                .append(String.format(Locale.ROOT, "- 通过：%d / %d（%.1f%%）\n\n", passed, runs.size(), rate * 100));
        Map<String, List<Run>> byCase = new LinkedHashMap<>();
        for (Run r : runs) byCase.computeIfAbsent(r.c().id(), k -> new ArrayList<>()).add(r);
        sb.append("| 用例 | 通过 | 说法 |\n|---|---|---|\n");
        for (Map.Entry<String, List<Run>> e : byCase.entrySet()) {
            long ok = e.getValue().stream().filter(Run::passed).count();
            sb.append("| ").append(e.getKey()).append(" | ").append(ok == e.getValue().size() ? "✓ " : "✗ ")
                    .append(ok).append("/").append(e.getValue().size()).append(" | ")
                    .append(e.getValue().get(0).c().say().replace("|", "\\|")).append(" |\n");
        }
        List<Run> failed = runs.stream().filter(r -> !r.passed()).toList();
        if (!failed.isEmpty()) {
            sb.append("\n## 没通过的\n");
            for (Run r : failed) {
                sb.append("\n### ").append(r.c().id()).append("（第 ").append(r.attempt()).append(" 次）\n")
                        .append("- 说法：").append(r.c().say()).append("\n");
                if (r.c().note() != null) sb.append("- 为什么有这条：").append(r.c().note()).append("\n");
                sb.append("- 期望：").append(r.c().expect()).append(r.c().args() == null ? "" : " " + r.c().args()).append("\n")
                        .append("- 实际：").append(r.calls().isEmpty() ? "（没调工具）" : r.calls().toString()).append("\n");
                if (!r.reply().isBlank()) {
                    sb.append("- 回复：").append(r.reply().replace("\n", " ").substring(0, Math.min(200, r.reply().replace("\n", " ").length()))).append("\n");
                }
                sb.append("- 问题：").append(String.join("；", r.problems())).append("\n");
            }
        }
        return sb.toString();
    }
}
