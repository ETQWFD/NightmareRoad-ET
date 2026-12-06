#!/usr/bin/env bash
# Local Dream ET Server 启动脚本 (Copyright (C) 2026 etc)
cd "$(dirname "$0")"

# 控制台、日志、/admin 页面统一 UTF-8；如果用户显式使用 UTF-8 locale 就保留。
case "${LC_ALL:-${LANG:-}}" in
  *UTF-8*|*utf8*|*UTF8*) ;;
  *) export LC_ALL=C.UTF-8; export LANG=C.UTF-8 ;;
esac

# headless 守护模式： nohup ./bin/etserver > logs/server.log 2>&1 &
exec ./etserver "$@"
