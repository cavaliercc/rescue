# 救援辅助管理系统

配合 SOS 救援平台（`sos.jsecode.com`）使用的后台：建单、派单、模拟技师作业和 GPS 轨迹、提交报备、管理供应商车辆，
也可以在「AI助手」里用一句话完成这些操作。

> 页面上的大部分操作会**真实写入平台**，平台订单删不掉，测试单用完要取消。

## 技术栈

| 层 | 技术 |
|---|---|
| 前端 | Vue 3 + TypeScript + Vite + Element Plus + Pinia + Tailwind CSS |
| 后端 | Java 17 + Spring Boot 4 + Spring Security（JWT）+ MyBatis-Plus |
| 数据库 | PostgreSQL 16 |
| 部署 | Docker Compose，外网访问走 Cloudflare 隧道 |

## 目录

```
backend/              后端
frontend/             前端
deploy/               数据库备份脚本
photo/                模拟时上传用的照片
docs/dev/             开发文档：接口、平台对接、各功能的细节
docker-compose.yml    数据库 + 每日备份 + 后端 + 前端
CLAUDE.md             开发约定和必须记住的规则，改代码前先看
```

## 部署（Docker）

```bash
cp .env.example .env                       # 数据库密码、JWT_SECRET、平台账号等，按文件里的说明填
cp frontend/.env.example frontend/.env     # 高德地图的 key；VITE_API_BASE_URL 留空
docker compose up -d --build
```

- `JWT_SECRET` 必填，至少 32 个字符，可以用 `openssl rand -base64 48` 生成。
- 打开 http://localhost:5173 。前端（5173）和后端（8080）只监听本机，外网要另配隧道或反向代理。
- 数据库第一次启动时自动建表。

**设置登录密码**：新库里有一个账号 `admin`，第一次部署要自己给它设密码：

```bash
HASH=$(docker run --rm httpd:2-alpine htpasswd -nbBC 10 '' '你的密码' | tr -d ':\n')
docker compose exec -T postgres psql -U postgres -d rescue -c "update users set password = '$HASH' where username = 'admin'"
```

（`.env` 里改过 `DB_USERNAME` 的，把 `-U postgres` 换成对应的用户名。）以后在页面上改：点右上角的头像。

更新到新版本：

```bash
git pull
docker compose exec backup sh /backup.sh once     # 先备份一次
docker compose up -d --build backend frontend
```

备份与恢复、改平台账号的密码、看日志：见 [docs/dev/operations.md](docs/dev/operations.md)。

## 本地开发

需要 JDK 17、Maven、Node 22，以及一个本机的 PostgreSQL（compose 里的数据库不对外开放端口）。

```bash
# 建库建表（只需一次）
createdb -U postgres rescue
for f in backend/src/main/resources/db/*.sql; do psql -U postgres -d rescue -f "$f"; done

# 后端 :8080
cd backend
export DB_USERNAME=postgres DB_PASSWORD=你的数据库密码 JWT_SECRET=至少32个字符的随机串
mvn spring-boot:run

# 前端 :5173，/api 自动转到 8080
cd frontend
npm ci
npm run dev
```

平台账号、大模型等其他配置也从环境变量读，名字和 `.env.example` 里一样。

## 测试

```bash
cd backend && mvn test                      # 不需要数据库和网络
cd frontend && npm test && npm run build    # build 同时做类型检查
```

每个 PR 会自动跑这两项，都通过才合并。

## 接口

除了登录、健康检查（`GET /api/health`）和平台回调，所有接口都要带 `Authorization: Bearer <token>`，否则返回 401。

```bash
curl -X POST http://localhost:8080/api/auth/login \
  -H 'Content-Type: application/json' -d '{"username":"admin","password":"你的密码"}'
```

统一返回 `{"code": 200, "msg": "…", "data": …}`，`code` 不是 200 就是失败，原因在 `msg`。完整列表见 [docs/dev/api-routes.md](docs/dev/api-routes.md)。
