CREATE TABLE IF NOT EXISTS rescue_case (
    id                   BIGSERIAL PRIMARY KEY,
    case_id              VARCHAR(50)   NOT NULL UNIQUE,
    case_status          INT           NOT NULL DEFAULT 10,
    case_status_name     VARCHAR(100),
    veh_no               VARCHAR(50),
    veh_identi_no        VARCHAR(100),
    rescue_type          INT,
    rescue_type_name     VARCHAR(50),
    rescue_category      INT,
    rescue_category_name VARCHAR(100),
    user_name            VARCHAR(100),
    user_phone           VARCHAR(20),
    rescue_address       VARCHAR(500),
    rescue_lon           DECIMAL(12, 8),
    rescue_lat           DECIMAL(12, 8),
    rescue_province_name VARCHAR(50),
    rescue_city_name     VARCHAR(50),
    rescue_county_name   VARCHAR(50),
    case_rept_time       TIMESTAMP,
    accept_time          TIMESTAMP,
    case_to_org_id       BIGINT,
    case_to_org_name     VARCHAR(100),
    case_to_org_sign_time TIMESTAMP,
    task_id              VARCHAR(50),
    rescue_js_id         VARCHAR(50),
    rescue_veh_id        INT,
    raw_data             TEXT,
    created_at           TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at           TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

COMMENT ON TABLE rescue_case IS '救援案例表';
COMMENT ON COLUMN rescue_case.case_status IS '案例状态: 10=已派单, 20=已签收, 30=已调度技师, 40=技师已签收, 50=技师已到达, 60=技师已开始, 70=已完成';
CREATE TABLE IF NOT EXISTS rescue_task (
    id                   BIGSERIAL PRIMARY KEY,
    task_id              VARCHAR(50)   NOT NULL UNIQUE,
    case_id              VARCHAR(50)   NOT NULL,
    work_id              VARCHAR(50),
    status               VARCHAR(20)   NOT NULL DEFAULT 'idle', -- idle, running, paused, stopped, completed
    current_point_index  INT           NOT NULL DEFAULT 0,
    interval_seconds     INT           NOT NULL DEFAULT 5,
    route_points_json    TEXT          NOT NULL,
    logs_json            TEXT,
    auto_technician_flow BOOLEAN       DEFAULT FALSE,
    upload_photos        BOOLEAN       DEFAULT FALSE,
    signed               BOOLEAN       DEFAULT FALSE,
    arrived              BOOLEAN       DEFAULT FALSE,
    started              BOOLEAN       DEFAULT FALSE,
    completed            BOOLEAN       DEFAULT FALSE,
    
    jis_id               VARCHAR(50),
    jis_name             VARCHAR(100),
    veh_id               VARCHAR(50),
    veh_no               VARCHAR(50),
    company_name         VARCHAR(100),
    company_id           INT,
    app_version          VARCHAR(50),
    esb_token            TEXT,
    
    created_at           TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at           TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

COMMENT ON TABLE rescue_task IS '模拟位置上报任务表';
