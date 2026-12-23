# 运维

## 数据库备份

`docker-compose.yml` 的 `backup` 服务运行 `deploy/backup.sh`：每天一次 `pg_dump -Fc`，存到 `./backups/rescue-<北京时间>.dump`，保留 14 天。
写完会用 `pg_restore -l` 校验，通过才算数；失败每小时重试。超过 26 小时没有新备份，`docker compose ps` 里显示 `unhealthy`。

备份里有密码哈希和订单数据，目录不进 git，别外传。它和数据库在同一块磁盘上，**防误删、防改坏，不防磁盘损坏或整机丢失**；要防这个得再同步一份到别处。

```bash
docker compose exec backup sh /backup.sh once      # 立刻备份一次（发版、改表之前）
docker compose logs --tail 5 backup
```

恢复：先恢复到新库核对，再决定是否替换。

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
