#!/bin/sh
# 每天给 rescue 库做一次备份，放在 /backups（宿主机的 ./backups），保留 KEEP_DAYS 天；
# 配了 BACKUP_S3_* 就再传一份到对象存储。由 docker-compose 的 backup 服务运行，用法和恢复方法见 docs/dev/operations.md。
#   sh /backup.sh              常驻：每天备份，没传上去的每小时重试
#   sh /backup.sh once         立刻备份并上传
#   sh /backup.sh list         列出对象存储里的备份
#   sh /backup.sh fetch 文件名  从对象存储下载一份到 /backups
#   sh /backup.sh health       健康检查：26 小时内有没有备份、有没有传上去
set -u
umask 077
DIR=${BACKUP_DIR:-/backups}
KEEP_DAYS=${KEEP_DAYS:-14}
RETRY_SECONDS=${RETRY_SECONDS:-3600}
MARK="$DIR/.uploaded"

S3_ENDPOINT=${BACKUP_S3_ENDPOINT:-}
S3_BUCKET=${BACKUP_S3_BUCKET:-}
S3_KEY=${BACKUP_S3_ACCESS_KEY:-}
S3_SECRET=${BACKUP_S3_SECRET_KEY:-}
S3_PATH="$S3_BUCKET/${BACKUP_S3_PREFIX:-rescue}"

# off 没配；ok 配齐了；partial 只填了一部分（多半是漏填，要报错而不是当成没配）
s3_state() {
  if [ -z "$S3_ENDPOINT$S3_BUCKET$S3_KEY$S3_SECRET" ]; then echo off
  elif [ -n "$S3_ENDPOINT" ] && [ -n "$S3_BUCKET" ] && [ -n "$S3_KEY" ] && [ -n "$S3_SECRET" ]; then echo ok
  else echo partial; fi
}

# 密钥只走环境变量，不出现在命令行和日志里
s3() {
  case "$S3_ENDPOINT" in
    *.r2.cloudflarestorage.com*) provider=Cloudflare region=auto ;;
    *.aliyuncs.com*) provider=Alibaba region= ;;
    *.myqcloud.com*) provider=TencentCOS region= ;;
    *.amazonaws.com*) provider=AWS region= ;;
    *) provider=Other region= ;;
  esac
  # no_check_bucket：密钥只有读写这一个桶的权限，不能去查、去建桶
  RCLONE_CONFIG_OFFSITE_TYPE=s3 RCLONE_CONFIG_OFFSITE_PROVIDER=$provider \
  RCLONE_CONFIG_OFFSITE_ENDPOINT=$S3_ENDPOINT RCLONE_CONFIG_OFFSITE_REGION=${BACKUP_S3_REGION:-$region} \
  RCLONE_CONFIG_OFFSITE_ACCESS_KEY_ID=$S3_KEY RCLONE_CONFIG_OFFSITE_SECRET_ACCESS_KEY=$S3_SECRET \
  RCLONE_CONFIG_OFFSITE_ACL=private RCLONE_CONFIG_OFFSITE_NO_CHECK_BUCKET=true \
    rclone -q --retries 2 --low-level-retries 3 --contimeout 15s --timeout 60s "$@"
}

need_s3() {
  [ "$(s3_state)" = ok ] || { echo "没有配齐 BACKUP_S3_ENDPOINT / _BUCKET / _ACCESS_KEY / _SECRET_KEY" >&2; exit 1; }
}

newest() { ls -1 "$DIR"/rescue-*.dump 2>/dev/null | tail -1; }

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

# 把本地有、对象存储里没有的备份都传上去（断网几天的也会补上）。
# 用 copy 不用 sync：本地过期删除的，对象存储里照样留着；脚本从不删对象存储里的文件
upload() {
  case "$(s3_state)" in
    off) return 0 ;;
    partial) echo "对象存储没有配齐，没有上传：BACKUP_S3_ENDPOINT / _BUCKET / _ACCESS_KEY / _SECRET_KEY 四项都要填" >&2; return 1 ;;
  esac
  last=$(newest)
  [ -n "$last" ] || return 0
  mark="$S3_ENDPOINT/$S3_PATH/$(basename "$last")"
  [ "$(cat "$MARK" 2>/dev/null)" = "$mark" ] && return 0
  # 路径末尾的斜杠要留：没有它 rclone 会先探测一次，密钥填错时报的是「is a file not a directory」
  if s3 copy "$DIR" "offsite:$S3_PATH/" --include 'rescue-*.dump' --size-only; then
    echo "$mark" > "$MARK"
    echo "已传到对象存储 $S3_PATH/$(basename "$last")"
  else
    echo "上传对象存储失败，1 小时后重试（本机的备份不受影响）" >&2
    return 1
  fi
}

# 26 小时内要有新备份；配了对象存储的，还要传上去过
health() {
  [ -n "$(find "$DIR" -name 'rescue-*.dump' -mmin -1560 | head -1)" ] || { echo "26 小时没有新备份"; return 1; }
  [ "$(s3_state)" = off ] || [ -n "$(find "$MARK" -mmin -1560 2>/dev/null)" ] || { echo "26 小时没有传到对象存储"; return 1; }
}

case "${1:-}" in
  once) backup_once && upload; exit $? ;;
  health) health; exit $? ;;
  list) need_s3; s3 lsf "offsite:$S3_PATH/" --include 'rescue-*.dump' --format sp --separator '  ' | sort -k2; exit $? ;;
  fetch)
    need_s3
    case "${2:-}" in rescue-*.dump) ;; *) echo "用法：fetch rescue-日期-时间.dump（文件名用 list 查）" >&2; exit 1 ;; esac
    [ ! -e "$DIR/$2" ] || { echo "本机已经有 $2，没有重新下载"; exit 0; }
    s3 copyto "offsite:$S3_PATH/$2" "$DIR/$2" && pg_restore -l "$DIR/$2" >/dev/null && echo "已下载 $2"
    exit $? ;;
  '') ;;
  *) echo "不认识的命令：$1" >&2; exit 1 ;;
esac

[ "$(s3_state)" = off ] && echo "没有配对象存储（BACKUP_S3_*），备份只存在本机"
while true; do
  # 重启容器不重复备份：23 小时内有过就等
  [ -n "$(find "$DIR" -name 'rescue-*.dump' -mmin -1380 | head -1)" ] || backup_once
  upload
  sleep "$RETRY_SECONDS"
done
