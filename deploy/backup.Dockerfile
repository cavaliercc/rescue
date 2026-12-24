# 备份容器：pg_dump 的版本要和数据库一致，另外装 rclone 往对象存储传
FROM postgres:16-alpine
RUN apk add --no-cache rclone
