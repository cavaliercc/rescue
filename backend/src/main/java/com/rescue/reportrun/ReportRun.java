package com.rescue.reportrun;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.rescue.reportrun.TrialOrder.Attempt;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 一次报备运行：「报备用例批量」传一张表是一次，「新增报备」点一次是一次。
 * 每个来源建一单 → 派给救援公司 → 逐条报备。整份存成 JSON（表 {@code report_run}），来源原样给页面。
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class ReportRun {

    /** kind：报备用例批量 / 新增报备 */
    static final String CASES = "cases";
    static final String ADD = "add";

    // 来源和报备共用的状态
    static final String PENDING = "pending";
    static final String RUNNING = "running";
    static final String OK = "ok";
    static final String FAIL = "fail";
    /** 来源：表里本来就有订单号；报备：本地没有这个场景 */
    static final String SKIP = "skip";
    /** 只有来源有：单建好了，报备还没报完（叫停了、没派出去…） */
    static final String PART = "part";
    /** 只有取消有：等着取消 */
    static final String TODO = "todo";

    private String id;
    private String owner;
    private String kind;
    /** 报备用例批量：表格的文件名 */
    private String fileName;
    private String createdAt;
    /** 派给哪家救援公司 */
    private int rescueOrgId;
    private boolean syncPlatform = true;
    /** 新增报备：报备说明、报几条、指定的场景（空 = 从平台适用的场景里随机） */
    private String remark;
    private int count;
    private List<Pick> picks = new ArrayList<>();
    /** 每改一次就变大（见 {@link #bump}）；来源上也记着自己最后一次改动的版本，页面只取变了的 */
    private long rev;
    private Job job;
    /** 正在提交、还没收到结果的建单；单独一列存，试一次写一次 */
    @JsonIgnore
    private Attempt attempt;
    private List<Source> sources = new ArrayList<>();

    /** 用时间打底：中间的进度不都存库，重启后要是接着旧版本往上加，会比页面手上的还小，页面就收不到变化了 */
    long bump() {
        rev = Math.max(rev + 1, System.currentTimeMillis());
        return rev;
    }

    boolean active() {
        return job != null && job.finishedAt == null;
    }

    /** 新增报备指定的一个平台场景 */
    public record Pick(String first, String scene, String typeDesc) {
    }

    /** 一次后台任务：跑用例，或者取消测试单 */
    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Job {
        static final String RUN = "run";
        static final String CANCEL = "cancel";

        private String type;
        /** 来源数 / 要取消的单数 */
        private int total;
        private int done;
        private boolean stop;
        /** 没做完就停的原因 */
        private String message;
        private String startedAt;
        private String finishedAt;

        /** 给页面的：running / stopping / finished */
        public String getState() {
            return finishedAt != null ? "finished" : stop ? "stopping" : "running";
        }
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Source {
        private int seq;
        /** 汇总表里的行号，回写用 */
        private int rowNo;
        private int orgId;
        private String orgName = "";
        private String state = PENDING;
        private String caseId = "";
        private String createResult = "";
        /** 建单实际用的组合（见 {@link Attempt#what}），报备要带同样的服务类型 */
        private String what;
        private Integer rescueType;
        private String categoryName;
        private String vehNo;
        /** 派给了哪家救援公司；空 = 还没派出去 */
        private Integer assignedTo;
        /** 算作建单失败、但其实没收到平台结果的那次提交：重试时先到平台上找它，找不到才重建 */
        private Attempt unsure;
        /** 这一次后台任务做过它没有，跑完写总结用；每次开始时清掉 */
        private boolean handled;
        /** 取消测试单：空 = 没取消过；todo / ok / skip / fail */
        private String cancelState = "";
        private String cancelResult = "";
        private long rev;
        private List<Detail> details = new ArrayList<>();
    }

    /** 一条报备 */
    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Detail {
        /** 明细表里的行号，回写用 */
        private int rowNo;
        private String first = "";
        private String second = "";
        private String scene = "";
        private String inputType = "";
        private String state = PENDING;
        private String localResult = "";
        private String platformResult = "";
    }
}
