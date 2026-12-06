#!/bin/sh
# 每次调用只做一轮。脚本位置决定默认工作目录，调度器可以从任意目录启动。
set -eu
umask 077
project=$(CDPATH='' cd -P -- "$(dirname -- "$0")/.." && pwd)
work=${RADAR_WORK_DIR:-"$project"}
jar="$project/target/research-radar-0.4.10.1-all.jar"
case "$work" in /*) ;; *) echo 'RADAR_WORK_DIR 需要绝对路径' >&2; exit 2 ;; esac
# 显式参数只决定 CLI 命令。数据库连接沿用 Web 使用的 RADAR_DB_* 环境。
case "$#:${1-}" in
    0:|1:--json) command=--scan-sources ;;
    1:--db) command=--scan-sources-db ;;
    *) echo '用法：run-daily.sh [--json | --db]' >&2; exit 2 ;;
esac
cd -- "$work"
# macOS 可直接定位已注册的 JDK 21；Linux 或手选 JDK 时传入绝对的 JAVA_HOME。
jdk=${JAVA_HOME:-}
if [ -z "$jdk" ] && [ -x /usr/libexec/java_home ]; then
    jdk=$(/usr/libexec/java_home -v 21)
fi
case "$jdk" in /*) ;; *) echo '请将 JAVA_HOME 设为 JDK 21 的绝对路径' >&2; exit 2 ;; esac
if [ ! -x "$jdk/bin/java" ] || [ ! -r "$jar" ]; then
    echo "请检查 JDK 启动器 $jdk/bin/java 和已构建的 $jar" >&2
    exit 2
fi
# mkdir 操作是互斥点。竞争者立即返回，避免排队补跑一串相同查询。
mkdir -p logs/daily
lock=logs/daily/active
if ! mkdir "$lock"; then
    echo "无法取得扫描锁，请检查 $PWD/$lock 和正在运行的进程" >&2
    exit 1
fi
trap 'rmdir "$lock"' EXIT
trap 'exit 129' HUP
trap 'exit 130' INT
trap 'exit 143' TERM
# 每轮独立保存两个流。Java 命令是最后一条命令，退出码原样交回调度器。
logs=$(mktemp -d "$PWD/logs/daily/$(date -u +%Y%m%dT%H%M%SZ)-XXXXXX")
echo "标准输出 $logs/stdout.log"
echo "错误诊断 $logs/stderr.log" >&2
exec >"$logs/stdout.log" 2>"$logs/stderr.log"
if ! "$jdk/bin/java" -version 2>&1 | grep -Eq '^(openjdk|java) version "21([.+-]|")'; then
    echo "需要 Java 21，实际启动器为 $jdk/bin/java" >&2
    exit 2
fi
"$jdk/bin/java" -Djava.net.useSystemProxies=true -jar "$jar" "$command"
