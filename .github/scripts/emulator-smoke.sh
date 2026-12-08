#!/usr/bin/env bash
# Проверка приложения на эмуляторе: запуск, движок, поиск, воспроизведение свободного фильма
# Big Buck Bunny (CC BY 3.0, Blender Foundation), продолжение просмотра.
# Скриншоты и логи складываются в папку screens/.
set -uo pipefail

APK=app/build/outputs/apk/debug/app-debug.apk
PKG=com.torrkino.tv
OUT=screens
mkdir -p "$OUT"
FAIL=0
BBB_HASH=dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c
BBB_MAGNET="magnet:?xt=urn:btih:${BBB_HASH}&dn=Big+Buck+Bunny&tr=udp%3A%2F%2Fexplodie.org%3A6969&tr=udp%3A%2F%2Ftracker.opentrackr.org%3A1337&tr=udp%3A%2F%2Ftracker.openbittorrent.com%3A6969&tr=wss%3A%2F%2Ftracker.webtorrent.dev&ws=https%3A%2F%2Fwebtorrent.io%2Ftorrents%2F"

shot() { adb exec-out screencap -p > "$OUT/$1.png"; echo "screenshot $1"; }
log() { echo "=== $*" | tee -a "$OUT/steps.txt"; }

adb root >/dev/null 2>&1 || true
adb wait-for-device
adb shell settings put system screen_off_timeout 1800000
adb shell svc power stayon true

log "Установка"
adb install -r "$APK" || { echo "install failed"; exit 1; }

log "Запуск"
adb logcat -c
adb shell am start -W -n "$PKG/.ui.MainActivity"
sleep 12
shot 01-start

log "Движок"
PORT=""
for i in $(seq 1 40); do
  for p in $(seq 18090 18099); do
    adb forward tcp:$p tcp:$p >/dev/null 2>&1
    if v=$(curl -s -m 2 "http://127.0.0.1:$p/echo") && [ -n "$v" ]; then PORT=$p; break 2; fi
    adb forward --remove tcp:$p >/dev/null 2>&1
  done
  sleep 2
done
if [ -z "$PORT" ]; then
  log "ОШИБКА: движок не отвечает"
  FAIL=1
else
  log "Движок на порту $PORT, версия $v"
fi
API="http://127.0.0.1:$PORT"

log "Поиск"
adb shell input text "Interstellar"
sleep 1
shot 02-typed
adb shell input keyevent KEYCODE_ENTER
sleep 25
shot 03-results
for k in 1 2 3 4; do adb shell input keyevent KEYCODE_DPAD_DOWN; sleep 0.6; done
sleep 1
shot 04-results-focus
log "Назад из списка — к строке поиска"
adb shell input keyevent KEYCODE_BACK
sleep 2
shot 05-back-to-search

log "Поиск свободного фильма и открытие из результатов"
adb shell input keyevent KEYCODE_MOVE_END
adb shell input keyevent $(printf 'KEYCODE_DEL %.0s' $(seq 1 20))
adb shell input text "Big%sBuck%sBunny"
adb shell input keyevent KEYCODE_ENTER
sleep 25
shot 06-bbb-results
adb shell input keyevent KEYCODE_DPAD_CENTER
sleep 20
shot 07-bbb-open-20s
sleep 40
shot 08-bbb-open-60s
adb shell input keyevent KEYCODE_BACK
sleep 1
adb shell input keyevent KEYCODE_BACK
sleep 3
shot 09-bbb-closed
adb shell input keyevent KEYCODE_BACK
sleep 2

if [ -n "$PORT" ]; then
  log "Добавляем Big Buck Bunny"
  curl -s -m 30 -X POST "$API/torrents" -H 'Content-Type: application/json' \
    -d "{\"action\":\"add\",\"link\":\"${BBB_MAGNET}\",\"title\":\"Big Buck Bunny\",\"save_to_db\":false}" > /dev/null
  FILE_ID=""
  for i in $(seq 1 60); do
    curl -s -m 10 -X POST "$API/torrents" -H 'Content-Type: application/json' \
      -d "{\"action\":\"get\",\"hash\":\"${BBB_HASH}\"}" > "$OUT/bbb.json"
    FILE_ID=$(python3 -c "
import json,sys
d=json.load(open('$OUT/bbb.json'))
for f in d.get('file_stats') or []:
    if f['path'].endswith('.mp4'): print(f['id']); break
" 2>/dev/null)
    [ -n "$FILE_ID" ] && break
    sleep 3
  done
  if [ -z "$FILE_ID" ]; then
    log "ОШИБКА: не получили список файлов Big Buck Bunny"
    FAIL=1
  else
    log "Файл mp4: id=$FILE_ID"
    adb shell "am start -n $PKG/.player.PlayerActivity --es hash $BBB_HASH --ei file_id $FILE_ID --es file_name 'Big Buck Bunny.mp4' --es title 'Big Buck Bunny'"
    for t in 8 25 50 80; do
      sleep $(( t - ${prev:-0} )); prev=$t
      shot "10-player-${t}s"
      curl -s -m 10 -X POST "$API/torrents" -H 'Content-Type: application/json' \
        -d "{\"action\":\"get\",\"hash\":\"${BBB_HASH}\"}" | python3 -c "
import json,sys
d=json.load(sys.stdin)
print('stat=%s speed=%.0f KB/s peers=%s/%s preloaded=%s/%s loaded=%s' % (d.get('stat_string'), (d.get('download_speed') or 0)/1024, d.get('active_peers'), d.get('total_peers'), d.get('preloaded_bytes'), d.get('preload_size'), d.get('loaded_size')))
" | tee -a "$OUT/steps.txt"
    done
    log "Перемотка вперёд"
    adb shell input keyevent KEYCODE_DPAD_RIGHT
    sleep 2
    shot 11-seek
    sleep 15
    shot 12-after-seek
    log "Выход и продолжение"
    adb shell input keyevent KEYCODE_BACK
    sleep 1
    adb shell input keyevent KEYCODE_BACK
    sleep 4
    shot 13-after-exit
    adb shell "am start -n $PKG/.player.PlayerActivity --es hash $BBB_HASH --ei file_id $FILE_ID --es file_name 'Big Buck Bunny.mp4' --es title 'Big Buck Bunny'"
    sleep 3
    shot 14-resume-info
    sleep 15
    shot 15-resume-playing
  fi
fi

log "Навигация пультом и настройки"
adb shell am force-stop "$PKG"
sleep 1
adb shell am start -W -n "$PKG/.ui.MainActivity"
sleep 6
adb shell input keyevent KEYCODE_BACK   # спрятать экранную клавиатуру
sleep 1
adb shell input keyevent KEYCODE_DPAD_RIGHT
sleep 1
shot 16-focus-find-button
adb shell input keyevent KEYCODE_DPAD_RIGHT
sleep 0.5
adb shell input keyevent KEYCODE_DPAD_RIGHT
sleep 1
adb shell input keyevent KEYCODE_DPAD_CENTER
sleep 3
shot 17-settings
for k in $(seq 1 6); do adb shell input keyevent KEYCODE_DPAD_DOWN; sleep 0.4; done
sleep 1
shot 18-settings-down
for k in $(seq 1 10); do adb shell input keyevent KEYCODE_DPAD_DOWN; sleep 0.4; done
sleep 1
shot 19-settings-bottom
adb shell input keyevent KEYCODE_BACK
sleep 2
shot 20-back-from-settings

log "Логи"
adb logcat -d > "$OUT/logcat-full.txt"
grep -E "AndroidRuntime|FATAL|TorrKino|torrkino|ExoPlayer|MediaCodec.*error|Engine" "$OUT/logcat-full.txt" | tail -n 400 > "$OUT/logcat-app.txt" || true
for f in $(adb shell "find /data/data/$PKG -name '*.log'" 2>/dev/null | tr -d '\r'); do
  adb shell "tail -c 20000 $f" > "$OUT/$(basename "$f")" 2>/dev/null || true
done
if grep -q "FATAL EXCEPTION" "$OUT/logcat-full.txt"; then
  log "ОШИБКА: приложение упало"
  grep -A 30 "FATAL EXCEPTION" "$OUT/logcat-full.txt" | head -n 80
  FAIL=1
fi
if adb shell pidof "$PKG" >/dev/null; then log "Процесс приложения жив"; else log "Процесса приложения нет"; fi
exit $FAIL
