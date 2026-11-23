-- 报备场景配置与模拟报备记录（多订单发起 → 批量任务模拟 → 模拟报备）
CREATE TABLE IF NOT EXISTS report_category (
    id          BIGSERIAL PRIMARY KEY,
    parent_id   BIGINT,                       -- NULL = 一级（大类），否则为二级分类
    name        VARCHAR(100) NOT NULL,
    sort_no     INT DEFAULT 0,
    created_at  TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at  TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE report_category IS '报备类型（两级）';

CREATE TABLE IF NOT EXISTS report_scene (
    id                   BIGSERIAL PRIMARY KEY,
    category_id          BIGINT NOT NULL,      -- 所属二级分类
    name                 VARCHAR(200) NOT NULL,
    source_mode          VARCHAR(10) NOT NULL DEFAULT 'all',  -- all / include / exclude
    source_org_ids_json  TEXT,                 -- 适用/排除的客户 caseFromOrgId 数组
    service_types_json   TEXT,                 -- rescueType 数组，空 = 全部
    input_type           VARCHAR(20) NOT NULL DEFAULT 'none', -- none/customer/book_time/subsidy/crane_quote/trap_bargain
    system_reply         TEXT,
    notify_customer      BOOLEAN DEFAULT FALSE,
    customer_template    TEXT,
    cs_intervene         BOOLEAN DEFAULT FALSE,
    platform_remark_type INT,
    note                 TEXT,
    sort_no              INT DEFAULT 0,
    enabled              BOOLEAN DEFAULT TRUE,
    created_at           TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at           TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE report_scene IS '报备场景：适用范围 + 录入类型 + 系统回复 + 报备客户 + 客服介入';

CREATE TABLE IF NOT EXISTS report_record (
    id                   BIGSERIAL PRIMARY KEY,
    task_id              VARCHAR(50),
    case_id              VARCHAR(50) NOT NULL,
    work_id              VARCHAR(50),
    scene_id             BIGINT,
    scene_path           VARCHAR(400),
    trigger_stage        VARCHAR(20),
    input_type           VARCHAR(20),
    input_value          VARCHAR(200),
    remark               TEXT,
    system_reply         TEXT,
    notify_customer      BOOLEAN DEFAULT FALSE,
    customer_message     TEXT,
    cs_intervene         BOOLEAN DEFAULT FALSE,
    cs_abnormal          TEXT,
    status               VARCHAR(20),          -- recorded / cs_pending / cs_handled
    platform_sync        BOOLEAN DEFAULT FALSE,
    platform_result      TEXT,
    veh_no               VARCHAR(50),
    jis_name             VARCHAR(100),
    rescue_category_name VARCHAR(100),
    case_from_org_id     INT,
    rescue_type          INT,
    created_at           TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    handled_at           TIMESTAMP
);
COMMENT ON TABLE report_record IS '模拟报备记录';

-- 任务上挂的模拟报备参数（老库执行一次即可）
ALTER TABLE rescue_task ADD COLUMN IF NOT EXISTS report_scene_id      BIGINT;
ALTER TABLE rescue_task ADD COLUMN IF NOT EXISTS report_trigger       VARCHAR(20);
ALTER TABLE rescue_task ADD COLUMN IF NOT EXISTS report_remark        TEXT;
ALTER TABLE rescue_task ADD COLUMN IF NOT EXISTS report_input_value   VARCHAR(200);
ALTER TABLE rescue_task ADD COLUMN IF NOT EXISTS report_sub_type      INT;
ALTER TABLE rescue_task ADD COLUMN IF NOT EXISTS report_mile          NUMERIC(10, 2);
ALTER TABLE rescue_task ADD COLUMN IF NOT EXISTS report_sync_platform BOOLEAN DEFAULT FALSE;
ALTER TABLE rescue_task ADD COLUMN IF NOT EXISTS report_done          BOOLEAN DEFAULT FALSE;
ALTER TABLE rescue_task ADD COLUMN IF NOT EXISTS report_record_id     BIGINT;
ALTER TABLE rescue_task ADD COLUMN IF NOT EXISTS report_message       VARCHAR(500);
ALTER TABLE rescue_task ADD COLUMN IF NOT EXISTS rescue_type          INT;
ALTER TABLE rescue_task ADD COLUMN IF NOT EXISTS rescue_category_name VARCHAR(100);

-- 平台「报备甲方消息」里对应的反馈客户记录（2026-11-09）
ALTER TABLE report_record ADD COLUMN IF NOT EXISTS customer_record_id   VARCHAR(50);
ALTER TABLE report_record ADD COLUMN IF NOT EXISTS customer_send_status VARCHAR(20);
ALTER TABLE report_record ADD COLUMN IF NOT EXISTS customer_send_msg    TEXT;
-- 本地实际走的客户分支（2026-11-10）
ALTER TABLE report_record ADD COLUMN IF NOT EXISTS branch_name VARCHAR(20);
