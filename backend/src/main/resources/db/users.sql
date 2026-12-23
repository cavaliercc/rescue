-- 系统登录用户表（供封面页 /api/auth/login 使用）
CREATE TABLE IF NOT EXISTS users (
    id          BIGSERIAL PRIMARY KEY,
    username    VARCHAR(64)  NOT NULL UNIQUE,
    password    VARCHAR(255) NOT NULL,   -- BCrypt 哈希
    email       VARCHAR(128),
    status      INTEGER      NOT NULL DEFAULT 1,
    created_at  TIMESTAMP    NOT NULL DEFAULT now(),
    updated_at  TIMESTAMP    NOT NULL DEFAULT now(),
    token_valid_after BIGINT NOT NULL DEFAULT 0   -- 早于这个时刻（秒）签发的登录令牌作废，改密码时更新
);
COMMENT ON TABLE users IS '系统登录用户表';

-- 种子用户 admin（密码 BCrypt 加密）。幂等：已存在就不动，不能把改过的密码又改回来。
INSERT INTO users (username, password, email, status)
VALUES ('admin', '$2b$10$u6pYEb/T2ICOa2SkGQjtTuOO90INzBPsW.7yJB4NRaIyU3xNbCVH6', NULL, 1)
ON CONFLICT (username) DO NOTHING;
