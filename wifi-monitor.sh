#!/bin/bash
# Параллельный монитор качества Wi-Fi (Signal/Noise/Transmit Rate) для сопоставления
# с diag-logs/app-*.log (в частности с событиями WS_SOCKET_SILENCE) по времени.
# Не часть приложения, чистая диагностика. Запуск: ./wifi-monitor.sh
# Останов: Ctrl+C. Пишет в wifi-monitor.log в текущей директории.

OUT="wifi-monitor.log"

while true; do
    TS=$(date "+%Y-%m-%d %H:%M:%S")
    LINE=$(system_profiler SPAirPortDataType 2>/dev/null \
        | awk '/Current Network Information:/{f=1} f && /Signal \/ Noise/{sn=$0} f && /Transmit Rate/{tr=$0; print sn, "|", tr; exit}')
    echo "[$TS] $LINE" | tee -a "$OUT"
    sleep 5
done
