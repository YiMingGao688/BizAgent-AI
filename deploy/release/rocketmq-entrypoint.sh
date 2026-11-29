#!/bin/sh

# 官方启动脚本通过子 Shell 启动 JVM。将容器停止信号交给实际 JVM，再等待进程退出。
role=$1
shift
case "$role" in
    proxy) start=mqbroker ;;
    namesrv) start=mqnamesrv ;;
    *) exit 64 ;;
esac
sh "$start" "$@" &
launcher=$!

shutdown() {
    trap '' TERM INT
    if ! sh mqshutdown "$role"; then
        kill -TERM "$launcher" 2>/dev/null || true
    fi
    wait "$launcher"
    status=$?
    case "$status" in
        0|143) exit 0 ;;
        *) exit "$status" ;;
    esac
}

trap shutdown TERM INT
wait "$launcher"
