# 运维

## 数据库备份

`docker-compose.yml` 的 `backup` 服务运行 `deploy/backup.sh`：每天一次 `pg_dump -Fc`，存到 `./backups/rescue-<北京时间>.dump`，保留 14 天。
写完会用 `pg_restore -l` 校验，通过才算数；失败每小时重试。超过 26 小时没有新备份（或配了对象存储却没传上去），`docker compose ps` 里显示 `unhealthy`。

备份里有密码哈希和订单数据，目录不进 git，别外传。本机这份和数据库在同一块磁盘上，**防误删、防改坏，不防磁盘损坏或整机丢失**，所以要配下面的对象存储。

```bash
docker compose exec backup sh /backup.sh once      # 立刻备份并上传一次（发版、改表之前）
docker compose logs --tail 5 backup
```

### 传到对象存储

`.env` 填四项，再 `docker compose up -d backup`，启动后会马上把本机现有的备份都传上去，以后每次备份完自动传，没传上的每小时重试。

| 键 | 填什么 |
|---|---|
| `BACKUP_S3_ENDPOINT` | S3 地址。R2：`https://<账户 ID>.r2.cloudflarestorage.com`；阿里云：`https://oss-cn-hangzhou.aliyuncs.com`；腾讯云：`https://cos.ap-shanghai.myqcloud.com` |
| `BACKUP_S3_BUCKET` | 桶名，**桶要设成私有** |
| `BACKUP_S3_ACCESS_KEY` / `BACKUP_S3_SECRET_KEY` | 只给这一个桶读写权限的密钥 |
| `BACKUP_S3_REGION` / `BACKUP_S3_PREFIX` | 可选：地区（AWS 要填）、桶里的目录（默认 `rescue`） |

- 脚本**从不删除**对象存储里的文件，本机过期清掉的那边照样留着（每天约 220 KB，一年约 80 MB）。想自动清理，在桶上设生命周期规则。
- `.env` 不在备份里（里面全是密码）。整机丢了要靠它恢复，**自己另存一份**，比如放密码管理器。照片目录 `photo/` 在 git 里。

```bash
docker compose exec backup sh /backup.sh list                          # 对象存储里有哪些
docker compose exec backup sh /backup.sh fetch rescue-XXXX.dump        # 下载一份到 ./backups
```

换新机器时：拉代码、放好 `.env`，`docker compose up -d postgres backup`，再用 `list` / `fetch` 取回备份，按下面的步骤恢复。新机器上的 `backup` 也会马上备份并上传一次空库，恢复时认准文件名里的日期。

### 恢复

先恢复到新库核对，再决定是否替换。

```bash
docker compose exec postgres createdb -U postgres rescue_restore
docker compose exec -T postgres pg_restore -U postgres -d rescue_restore < backups/rescue-XXXX.dump
docker compose exec postgres psql -U postgres -d rescue_restore -c 'select count(*) from rescue_task'
```

确认要替换时：停后端 → 现库改名留底 → 恢复库改名为 `rescue` → 启动后端。

## 日志

- 前端、后端、备份容器的日志各最多 5 × 20 MB，旧的自动丢弃。
- MyBatis 的 SQL 默认不输出。排查时在 `application.yml` 设 `logging.level.com.rescue.mapper: debug`，用完去掉：查用户的结果里有密码哈希。

## 登录密码

点页面右上角的用户名即可修改。改完后之前签发的登录令牌全部作废（`users.token_valid_after`），其他设备要重新登录。

## 平台账号的密码

SOS 平台各账号的密码、App 技师的设备标识都放在仓库根目录的 `.env`（不进 git），代码里没有默认值。
在平台上改了密码要马上改这里：后端会一直拿旧密码去登录，平台可能因此锁账号。

1. 改 `.env` 里对应的那一项；
2. `docker compose up -d backend`。只改 `.env` 不用重新构建；用 `restart` 没用，它不读新的 `.env`；
3. `docker compose logs --tail 50 backend` 里没有「没有配密码，不登录」，再到「订单查询」页查一次，能查到就是通的。

| 平台账号 | `.env` 里的键 |
|---|---|
| 坐席（查单、派单、调度） | `EXTERNAL_RESCUE_LOGIN_NAME` / `_PASSWORD` |
| 客服（取消订单）、管理员（核算审核） | `EXTERNAL_RESCUE_CS_PASSWORD`、`EXTERNAL_RESCUE_ADMIN_PASSWORD`，不填就沿用坐席密码 |
| 报备账号、其他救援公司的调度 | `EXTERNAL_RESCUE_SUPPLIER_PASSWORD`、`EXTERNAL_RESCUE_SUPPLIER_ACCOUNTS` |
| 核算链 | `EXTERNAL_RESCUE_COST_ACCOUNTS` |
| App 技师 胡伟 / 陈123456 | `EXTERNAL_RESCUE_APP_PASSWORD` / `EXTERNAL_RESCUE_APP_PASSWORD_2`，直接写新密码的明文 |
| 其他 App 技师 | `EXTERNAL_RESCUE_APP_TECHS`，没单独写密码的沿用坐席密码 |

2026-12-24 以前，坐席密码和两位 App 技师的登录密文写死在代码里，**仓库的历史提交里还看得到**；在平台上改一次密码，它们才算真正作废。

`JWT_SECRET` 是签登录令牌的密钥，至少 32 个字符，换掉它会让所有人重新登录。
