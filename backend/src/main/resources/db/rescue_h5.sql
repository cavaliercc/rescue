-- H5 模拟：技师走 H5 页面接口（而非 App token）所需的任务字段。
-- 文件名排在 rescue_case.sql / rescue_report.sql 之后（initdb 按字母序跑），ALTER 依赖 rescue_task 已建。
-- 老库手工执行一次（都是 IF NOT EXISTS）。

-- 通道：APP（技师 App token，默认）/ H5（技师 H5 链接 + 设备号 + 短信验证码）
ALTER TABLE rescue_task ADD COLUMN IF NOT EXISTS channel        VARCHAR(10) DEFAULT 'APP';
-- genH5Link 返回链接里的 id，H5 全部接口都用它
ALTER TABLE rescue_task ADD COLUMN IF NOT EXISTS h5_id          VARCHAR(100);
-- 任务级设备号（签收时绑定，之后每步 checkCaseIdDeviceNumber 都用它）
ALTER TABLE rescue_task ADD COLUMN IF NOT EXISTS device_number  VARCHAR(100);
-- 技师手机号（H5 签收 / 发验证码用）
ALTER TABLE rescue_task ADD COLUMN IF NOT EXISTS jis_phone      VARCHAR(30);
