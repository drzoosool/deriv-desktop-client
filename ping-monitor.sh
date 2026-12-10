#!/bin/bash
# Параллельный монитор доступности: 1.1.1.1 (общий интернет, не Deriv) и api.derivws.com
# (инфраструктура Deriv) — чтобы отличить "рвётся весь интернет" от "рвётся конкретно Deriv".
# Не часть приложения. Запуск: ./ping-monitor.sh, останов: Ctrl+C.
# Пишет в ping-monitor.log.

OUT="ping-monitor.log"

while true; do
    TS=$(date "+%Y-%m-%d %H:%M:%S")
    R1=$(ping -c 1 -W 2000 1.1.1.1 2>&1 | grep "time=" | sed 's/.*time=/1.1.1.1 time=/')
    if [ -z "$R1" ]; then R1="1.1.1.1 TIMEOUT/LOSS"; fi

    R2=$(ping -c 1 -W 2000 api.derivws.com 2>&1 | grep "time=" | sed 's/.*time=/deriv time=/')
    if [ -z "$R2" ]; then R2="deriv TIMEOUT/LOSS"; fi

    echo "[$TS] $R1 | $R2" | tee -a "$OUT"
    sleep 2
done
