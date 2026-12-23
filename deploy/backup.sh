#!/bin/sh
# 每天给 rescue 库做一次备份，放在 /backups（宿主机的 ./backups），保留 KEEP_DAYS 天。
# 由 docker-compose 的 backup 服务运行。恢复方法见 docs/dev/operations.md。
set -u
umask 077
DIR=${BACKUP_DIR:-/backups}
KEEP_DAYS=${KEEP_DAYS:-14}

backup_once() {
  out="$DIR/rescue-$(date +%Y%m%d-%H%M%S).dump"
  # 先写临时文件（固定名字，失败了下次覆盖），确认能读出目录才改名，半截的文件不会被当成备份
  tmp="$DIR/.rescue.partial"
  if pg_dump -Fc -f "$tmp" && pg_restore -l "$tmp" >/dev/null; then
    mv "$tmp" "$out"
    echo "备份完成 $(basename "$out") $(du -h "$out" | cut -f1)"
    # 只有新备份成功了才清旧的
    find "$DIR" -name 'rescue-*.dump' -mtime +"$KEEP_DAYS" -delete
  else
    echo "备份失败，1 小时后重试" >&2
    return 1
  fi
}

[ "${1:-}" = once ] && { backup_once; exit $?; }

while true; do
  # 重启容器不重复备份：23 小时内有过就等
  [ -n "$(find "$DIR" -name 'rescue-*.dump' -mmin -1380 | head -1)" ] || backup_once
  sleep 3600
done
