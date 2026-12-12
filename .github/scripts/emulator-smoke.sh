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
# Окна «Приложение не отвечает» от системных служб перехватывают нажатия пульта — не показывать их.
# Падение нашего приложения всё равно видно в журнале (FATAL EXCEPTION).
adb shell settings put global hide_error_dialogs 1
# Дать системе закончить фоновую работу после загрузки
sleep 45

log "Установка"
adb install -r "$APK" || { echo "install failed"; exit 1; }

log "Запуск"
adb logcat -c
# Образ эмулятора — телефонный (есть сенсорный экран), а проверяем интерфейс телевизора,
# как на настоящем ТВ: масштаб 960×540, прокрутка рядов к верху экрана, плеер без кнопок для пальцев.
adb shell am start -W -n "$PKG/.ui.MainActivity" --es debug_ui_mode tv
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

# Эмулятор в CI рисует программно и медленно: между нажатиями — пауза, чтобы каждое успело обработаться
key() { for k in "$@"; do adb shell input keyevent "$k"; sleep 1.2; done; }
# Эмулятор стартует в сенсорном режиме, и фокуса на экране нет: первое нажатие только включает его.
# «Вниз», затем «вверх» до упора — фокус на вкладке «Главная» при любом начальном состоянии.
wake() { key KEYCODE_DPAD_DOWN KEYCODE_DPAD_UP KEYCODE_DPAD_UP KEYCODE_DPAD_UP; sleep 1; }

log "Главная: ряды популярного"
sleep 30
wake
shot 02-home
# С вкладки «вниз» — на первую карточку первого ряда
key KEYCODE_DPAD_DOWN
sleep 1
shot 03-home-first-card
key KEYCODE_DPAD_RIGHT
sleep 2
shot 03a-right
key KEYCODE_DPAD_RIGHT
sleep 2
shot 03b-right
key KEYCODE_DPAD_DOWN
sleep 2
shot 04-home-second-row
key KEYCODE_DPAD_UP
log "Карточка фильма"
key KEYCODE_DPAD_CENTER
sleep 8
shot 05-details
log "Трейлер с YouTube: кнопка «▶ Трейлер» справа от главной"
key KEYCODE_DPAD_RIGHT
sleep 1
shot 05a-trailer-button
key KEYCODE_DPAD_CENTER
sleep 25
shot 05b-trailer
adb logcat -d -s TorrKinoTrailer:* > "$OUT/trailer.txt" || true
cat "$OUT/trailer.txt" | tail -n 8 | tee -a "$OUT/steps.txt"
if grep -q "found [1-9]" "$OUT/trailer.txt"; then
  log "Трейлер найден"
else
  # С серверов GitHub YouTube иногда просит «подтвердить, что вы не робот» — дома такого нет
  log "⚠ Трейлер не найден с сервера проверки (см. trailer.txt)"
fi
key KEYCODE_BACK
sleep 3
key KEYCODE_DPAD_LEFT
sleep 1
shot 05c-back-from-trailer
log "Выбрать раздачу: поиск по фильму"
key KEYCODE_DPAD_CENTER
sleep 35
shot 06-card-search
key KEYCODE_DPAD_DOWN KEYCODE_DPAD_DOWN
sleep 1
shot 07-card-search-focus
log "Фильтр раздач: вниз к «Качество», вправо на 4K, включить и выключить"
key KEYCODE_DPAD_DOWN
sleep 1
shot 07a-filter-focus
key KEYCODE_DPAD_RIGHT KEYCODE_DPAD_CENTER
sleep 2
shot 07b-filter-4k-on
key KEYCODE_DPAD_CENTER
sleep 2
shot 07c-filter-4k-off
log "Назад — к карточке, ещё назад — на Главную"
key KEYCODE_BACK
sleep 3
shot 08-back-to-details
key KEYCODE_BACK
sleep 3
shot 09-back-to-home

log "Вкладки: Категории, Для вас, ТВ, Поиск"
key KEYCODE_DPAD_UP KEYCODE_DPAD_UP KEYCODE_DPAD_UP KEYCODE_DPAD_UP
log "Категории: кнопки жанров, лучшие и популярное"
key KEYCODE_DPAD_RIGHT
# Подборка ищется на трекере, популярное жанра грузится при открытии
sleep 25
shot 09d-categories
key KEYCODE_DPAD_DOWN
sleep 1
shot 09e-categories-chip-focus
log "Категории: вправо на «Боевики», открыть"
key KEYCODE_DPAD_RIGHT KEYCODE_DPAD_CENTER
sleep 25
shot 09f-categories-action
key KEYCODE_DPAD_DOWN
sleep 1
shot 09g-categories-best-focus
key KEYCODE_DPAD_DOWN
sleep 2
shot 09h-categories-popular
key KEYCODE_DPAD_UP KEYCODE_DPAD_UP KEYCODE_DPAD_UP KEYCODE_DPAD_UP
last_tab=$(adb logcat -d -s TorrKinoFocus:D | grep " tab " | tail -n 1 | sed 's/.* tab //' | tr -d '\r')
if [ "$last_tab" != "Категории" ]; then
  log "ОШИБКА: вверх со вкладки «Категории» — фокус на «$last_tab»"
  FAIL=1
fi
key KEYCODE_DPAD_RIGHT
sleep 2
shot 10-foryou-empty
key KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT
sleep 2
key KEYCODE_DPAD_DOWN
sleep 1
log "Поиск свободного фильма и открытие из результатов"
# В поле остался запрос из карточки фильма — стереть
adb shell input keyevent KEYCODE_MOVE_END
adb shell input keyevent $(for i in $(seq 1 40); do printf 'KEYCODE_DEL '; done)
sleep 2
log "Поиск: подсказки названий и кнопка «Очистить»"
# Латиницей: adb не набирает кириллицу. Wikidata подскажет «Во все тяжкие (2008) · сериал»
adb shell input text "Breaking%sBa"
sleep 8
shot 10a-suggest
key KEYCODE_DPAD_DOWN
sleep 1
shot 10b-suggest-focus
# Обратно в строку и вправо до упора — на «Очистить»
key KEYCODE_DPAD_UP KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT
sleep 1
shot 10c-clear-focus
key KEYCODE_DPAD_CENTER
sleep 2
shot 10d-cleared
adb shell input text "Big%sBuck%sBunny"
key KEYCODE_ENTER
sleep 30
shot 11-bbb-results
# Быстрый набор не теряет буквы (раньше поле откатывалось: «Big Buk Bunny»)
searched=$(adb logcat -d -s TorrKinoSearch:I | grep -o 'search ".*"' | tail -n 1)
if [ "$searched" != 'search "Big Buck Bunny"' ]; then
  log "ОШИБКА: строка поиска потеряла буквы при быстром наборе: ${searched:-поиск не начался}"
  FAIL=1
fi
key KEYCODE_DPAD_CENTER
sleep 20
shot 12-bbb-open-20s
sleep 40
shot 13-bbb-open-60s
# Досмотреть дольше минуты: тогда фильм попадёт в «Продолжить просмотр»
sleep 60
shot 13b-bbb-open-120s
key KEYCODE_BACK KEYCODE_BACK
sleep 3
shot 14-bbb-closed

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
      shot "20-player-${t}s"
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
    shot 21-seek
    sleep 15
    shot 22-after-seek
    log "Выход и продолжение"
    adb shell input keyevent KEYCODE_BACK
    sleep 1
    adb shell input keyevent KEYCODE_BACK
    sleep 4
    shot 23-after-exit
    adb shell "am start -n $PKG/.player.PlayerActivity --es hash $BBB_HASH --ei file_id $FILE_ID --es file_name 'Big Buck Bunny.mp4' --es title 'Big Buck Bunny'"
    sleep 3
    shot 24-resume-info
    sleep 15
    shot 25-resume-playing
    log "Режим экрана: «Меню» на пульте — «Заполнить»"
    adb shell input keyevent KEYCODE_MENU
    sleep 1.5
    shot 26-scale-zoom
    log "Кнопка «⛶ Экран» на панели плеера: «вверх» с кнопок панели, ОК — «Растянуть», «100%», «Вписать»"
    # Снимок экрана на эмуляторе занимает несколько секунд — за это время панель может спрятаться.
    # Два «вверх»: первое при спрятанной панели только показывает её, второе — фокус на «⛶ Экран».
    up2() { adb shell input keyevent KEYCODE_DPAD_UP; sleep 0.4; adb shell input keyevent KEYCODE_DPAD_UP; sleep 0.4; }
    up2
    sleep 0.6
    shot 27-scale-button-focus
    up2
    adb shell input keyevent KEYCODE_DPAD_CENTER
    sleep 1.5
    shot 28-scale-stretch
    up2
    adb shell input keyevent KEYCODE_DPAD_CENTER
    sleep 1.5
    shot 29-scale-original
    up2
    adb shell input keyevent KEYCODE_DPAD_CENTER
    sleep 1.5
    shot 29b-scale-fit
    log "ОК на «⛶ Экран» четыре раза подряд, по 2 с (дольше, чем панель видна без нажатий)"
    up2
    for _ in 1 2 3 4; do adb shell input keyevent KEYCODE_DPAD_CENTER; sleep 2; done
    shot 29c-scale-ok-x4
    scales=$(adb logcat -d -s TorrKinoPlayer:I | grep -o "scale [a-z]*" | tail -n 8 | sed 's/scale //' | tr '\n' ' ')
    log "Режимы экрана по порядку: $scales"
    if [ "$scales" != "zoom stretch original fit zoom stretch original fit " ]; then
      log "ОШИБКА: режим экрана переключился не так: ожидали zoom → stretch → original → fit, затем ещё раз то же по ОК подряд"
      FAIL=1
    fi
    # «100%»: область видео получила размер кадра (на экране 1080p видео 1080p выглядит как «Вписать»)
    frame=$(adb logcat -d -s TorrKinoPlayer:* | grep -oE "frame [0-9]+x[0-9]+|video frame not found" | tail -n 1)
    log "100%: ${frame:-нет записи о размере области видео}"
    case "$frame" in
      "frame "[1-9]*) ;;
      *) log "ОШИБКА: режим «100%» не задал размер области видео"; FAIL=1 ;;
    esac
  fi
fi

# Текущая вкладка — по журналу фокуса
focused_tab() { adb logcat -d -s TorrKinoFocus:D | grep " tab " | tail -n 1 | sed 's/.* tab //' | tr -d '\r'; }

log "Продолжить просмотр — во вкладке «Для вас» (на Главной его нет)"
adb shell am force-stop "$PKG"
sleep 1
adb shell am start -W -n "$PKG/.ui.MainActivity"
sleep 12
wake
shot 30-home-no-resume
# Главная → Категории → Для вас; первый ряд «Для вас» — «Продолжить просмотр»
key KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT
sleep 6
shot 30a-foryou-resume-row
key KEYCODE_DPAD_DOWN
sleep 1
shot 31-resume-focus
key KEYCODE_DPAD_CENTER
sleep 25
shot 32-resumed-player
key KEYCODE_BACK KEYCODE_BACK
sleep 3
shot 33-after-resume

log "Для вас и настройки"
key KEYCODE_DPAD_UP KEYCODE_DPAD_UP KEYCODE_DPAD_UP KEYCODE_DPAD_UP KEYCODE_DPAD_UP
# «Назад» на вкладке «Для вас» возвращает на Главную — тогда снова на «Для вас»
if [ "$(focused_tab)" = "Главная" ]; then
  key KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT
fi
sleep 8
shot 34-foryou
key KEYCODE_DPAD_DOWN KEYCODE_DPAD_DOWN KEYCODE_DPAD_DOWN
sleep 1
shot 35-foryou-down
# «Вверх» — на ряд выше (сверху видна его нижняя строка), а не через ряд; приложение не падает
key KEYCODE_DPAD_UP
sleep 1
shot 35-foryou-up
if ! adb shell pidof "$PKG" >/dev/null 2>&1; then
  log "ОШИБКА: приложение упало при переходе вверх по рядам «Для вас»"
  FAIL=1
fi
key KEYCODE_DPAD_UP KEYCODE_DPAD_UP KEYCODE_DPAD_UP KEYCODE_DPAD_UP KEYCODE_DPAD_UP
# Сверху из списка фокус должен вернуться на текущую вкладку «Для вас», а не на «Главную»
last_tab=$(adb logcat -d -s TorrKinoFocus:D | grep " tab " | tail -n 1 | sed 's/.* tab //' | tr -d '\r')
if [ "$last_tab" != "Для вас" ]; then
  log "ОШИБКА: вверх со вкладки «Для вас» — фокус на «$last_tab»"
  FAIL=1
fi

log "ТВ: список каналов"
key KEYCODE_DPAD_RIGHT
sleep 8
shot 35a-tv
key KEYCODE_DPAD_DOWN
sleep 1
shot 35b-tv-first-card
# Ждём, пока плеер канала сообщит, что эфир пошёл (или покажет ошибку)
live_wait() {
  for i in $(seq 1 "$2"); do
    if adb logcat -d -s TorrKinoLive:I | grep -q "playing $1"; then return 0; fi
    sleep 1
  done
  return 1
}
log "ТВ: украинский канал (официальный эфир YouTube)"
key KEYCODE_DPAD_CENTER
sleep 25
shot 35c-tv-youtube
adb logcat -d -s TorrKinoLive:I | tail -n 8 | tee -a "$OUT/steps.txt"
key KEYCODE_BACK
sleep 3
shot 35d-tv-back
last_card=$(adb logcat -d -s TorrKinoFocus:D | grep " card " | tail -n 1 | sed 's/.* card //' | tr -d '\r')
log "Фокус после выхода из канала: $last_card"
# Встроенный YouTube с серверов GitHub не проверить: YouTube просит «подтвердить, что вы не робот»
# (ошибка 150 даже у свободного Big Buck Bunny). Дома, с обычного интернета, такого нет.
log "ТВ: TV Puls (прямой поток HLS)"
# Ряд «Польша»: TVP1, TVP2, Republika, TVP Info, TV Puls
key KEYCODE_DPAD_DOWN KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT
sleep 1
shot 35e-tv-puls-card
key KEYCODE_DPAD_CENTER
if live_wait tv_puls 40; then log "TV Puls играет"; else log "ОШИБКА: TV Puls не запустился"; FAIL=1; fi
sleep 5
shot 35f-tv-puls-playing
key KEYCODE_DPAD_CENTER
sleep 1
shot 35g-tv-puls-info
key KEYCODE_BACK
sleep 3
log "ТВ: TVP Info (эфир TVP, доступен и вне Польши)"
key KEYCODE_DPAD_LEFT
sleep 1
key KEYCODE_DPAD_CENTER
if live_wait tvp_info 40; then
  log "TVP Info играет"
elif adb logcat -d -s TorrKinoLive:I | grep -A12 "source 1/2 tvp tvp_info" | grep -q "Response code: 403"; then
  # Адрес эфира от TVP получен, но сам поток TVP закрыл для этой страны (так бывает с отдельными передачами).
  # Проверка идёт из США — в Польше канал открывается.
  log "⚠ TVP Info: TVP закрыл поток для страны проверки (ответ 403) — адрес эфира приложение получило"
else
  log "ОШИБКА: TVP Info не запустился"
  FAIL=1
fi
sleep 5
shot 35h-tvp-info
key KEYCODE_BACK
sleep 3
log "ТВ: TVP1 (из США недоступен — проверяем сообщение)"
key KEYCODE_DPAD_LEFT KEYCODE_DPAD_LEFT KEYCODE_DPAD_LEFT
sleep 1
key KEYCODE_DPAD_CENTER
sleep 12
shot 35i-tvp1-geo
adb logcat -d -s TorrKinoLive:I | tail -n 6 | tee -a "$OUT/steps.txt"
key KEYCODE_BACK
sleep 3
key KEYCODE_DPAD_UP KEYCODE_DPAD_UP KEYCODE_DPAD_UP
last_tab=$(adb logcat -d -s TorrKinoFocus:D | grep " tab " | tail -n 1 | sed 's/.* tab //' | tr -d '\r')
if [ "$last_tab" != "ТВ" ]; then
  log "ОШИБКА: вверх со вкладки «ТВ» — фокус на «$last_tab»"
  FAIL=1
fi
adb logcat -d -s TorrKinoLive:I > "$OUT/live.txt" || true

key KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT
sleep 2
shot 36-settings
log "Сеть: «Проверка связи» и «Защищённый DNS»"
key KEYCODE_DPAD_DOWN KEYCODE_DPAD_DOWN
sleep 1
shot 36a-settings-network
key KEYCODE_DPAD_RIGHT KEYCODE_DPAD_CENTER
sleep 30
shot 36b-connection-check
for k in $(seq 1 6); do adb shell input keyevent KEYCODE_DPAD_DOWN; sleep 0.5; done
sleep 1
shot 36c-connection-check-down
adb logcat -d -s TorrKinoNet:I > "$OUT/net.txt" || true
net_lines=$(grep -c "TorrKinoNet" "$OUT/net.txt" || true)
log "Проверка связи: строк результата — $net_lines"
if [ "${net_lines:-0}" -lt 3 ]; then
  log "ОШИБКА: «Проверка связи» не показала результаты"
  FAIL=1
fi
# Наверх к кнопкам окна, вправо до переключателя «Защищённый DNS» и включить (проверка запустится заново)
for k in $(seq 1 8); do adb shell input keyevent KEYCODE_DPAD_UP; sleep 0.4; done
key KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT KEYCODE_DPAD_CENTER
sleep 30
shot 36d-secure-dns-on
key KEYCODE_BACK
sleep 2
shot 36e-settings-after-check
adb logcat -d -s TorrKinoNet:I > "$OUT/net.txt" || true
if ! grep -q "secure dns = true" "$OUT/net.txt"; then
  log "ОШИБКА: «Защищённый DNS» не включился"
  FAIL=1
fi
# Дальше приложение работает через защищённый DNS: Главная, Категории и постеры ниже проверяют и его
for k in $(seq 1 8); do adb shell input keyevent KEYCODE_DPAD_DOWN; sleep 0.4; done
sleep 1
shot 37-settings-down
for k in $(seq 1 12); do adb shell input keyevent KEYCODE_DPAD_DOWN; sleep 0.4; done
sleep 1
shot 38-settings-bottom
key KEYCODE_BACK
sleep 2
shot 39-back-home
log "Назад на Главной: из рядов — к вкладкам"
key KEYCODE_DPAD_DOWN KEYCODE_DPAD_DOWN
sleep 1
shot 40-home-rows
key KEYCODE_BACK
sleep 2
shot 41-back-to-tabs
adb shell "run-as $PKG cat files/history.json" > "$OUT/history.json" 2>/dev/null || adb shell "cat /data/data/$PKG/files/history.json" > "$OUT/history.json" 2>/dev/null || true

log "Логи"
adb logcat -d > "$OUT/logcat-full.txt"
grep -E "AndroidRuntime|FATAL|TorrKino|torrkino|ExoPlayer|MediaCodec.*error|Engine" "$OUT/logcat-full.txt" | tail -n 400 > "$OUT/logcat-app.txt" || true
grep -E "TorrKinoKey|TorrKinoFocus" "$OUT/logcat-full.txt" > "$OUT/focus.txt" || true
for f in $(adb shell "find /data/data/$PKG -name '*.log'" 2>/dev/null | tr -d '\r'); do
  adb shell "tail -c 20000 $f" > "$OUT/$(basename "$f")" 2>/dev/null || true
done
# Падения только нашего приложения (системные приложения эмулятора иногда падают сами)
if grep -A1 "FATAL EXCEPTION" "$OUT/logcat-full.txt" | grep -q "Process: $PKG"; then
  log "ОШИБКА: приложение упало"
  grep -A 30 "FATAL EXCEPTION" "$OUT/logcat-full.txt" | grep -A 29 "Process: $PKG" | head -n 80
  FAIL=1
fi
if adb shell pidof "$PKG" >/dev/null; then log "Процесс приложения жив"; else log "Процесса приложения нет"; fi

log "Назад с вкладок Главной — выход"
key KEYCODE_BACK
sleep 2
if adb shell dumpsys activity activities | grep -E "mResumedActivity|topResumedActivity" | grep -q "$PKG"; then
  log "Приложение всё ещё на экране"
else
  log "Приложение закрылось"
fi

log "Rutracker: вход через встроенный браузер"
# С серверов GitHub Cloudflare, скорее всего, попросит «Я не робот» — здесь проверяем сам браузер:
# страница открывается, указатель двигается с пульта, приложение не падает.
adb logcat -c || true
adb shell am start -W -n "$PKG/.web.BrowserActivity" --es tracker rutracker
sleep 20
shot 50-browser
key KEYCODE_DPAD_DOWN KEYCODE_DPAD_DOWN KEYCODE_DPAD_LEFT KEYCODE_DPAD_LEFT KEYCODE_DPAD_LEFT
sleep 15
shot 51-browser-cursor
# Флажок никто не нажимает — через ~40 с браузер должен сам начать проверку заново
sleep 30
shot 52-browser-restart
adb logcat -d > "$OUT/logcat-browser.txt" || true
grep -E "TorrKinoWeb|chromium|cr_" "$OUT/logcat-browser.txt" | tail -n 40 > "$OUT/browser.txt" || true
if grep -q "challenge stalled" "$OUT/logcat-browser.txt"; then
  log "Браузер: зависшую проверку начал заново сам"
  grep "challenge stalled" "$OUT/logcat-browser.txt" | head -n 2 >> "$OUT/browser.txt" || true
else
  log "Браузер: проверку заново не начинал (страница прошла или не открылась — см. скриншот 52)"
fi
if grep -A1 "FATAL EXCEPTION" "$OUT/logcat-browser.txt" | grep -q "Process: $PKG"; then
  log "ОШИБКА: встроенный браузер упал"
  grep -A 30 "FATAL EXCEPTION" "$OUT/logcat-browser.txt" | head -n 60
  FAIL=1
fi

log "Українська: Головна, Категорії, Налаштування"
adb shell am force-stop "$PKG"
adb logcat -c || true
adb shell am start -W -n "$PKG/.ui.MainActivity" --es debug_lang uk
sleep 15
wake
shot 55-uk-home
key KEYCODE_DPAD_RIGHT
sleep 6
shot 56a-uk-categories
key KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT
sleep 3
shot 57-uk-settings
for k in $(seq 1 8); do adb shell input keyevent KEYCODE_DPAD_DOWN; sleep 0.4; done
sleep 1
shot 58-uk-settings-down
uk_tab=$(adb logcat -d -s TorrKinoFocus:D | grep " tab " | tail -n 1 | sed 's/.* tab //' | tr -d '\r')
log "Українська: вкладка в фокусі — «$uk_tab»"
if [ "$uk_tab" != "Налаштування" ]; then
  log "ОШИБКА: вкладки не по-украински (ожидали «Налаштування»)"
  FAIL=1
fi
adb logcat -d > "$OUT/logcat-uk.txt" || true
if grep -A1 "FATAL EXCEPTION" "$OUT/logcat-uk.txt" | grep -q "Process: $PKG"; then
  log "ОШИБКА: приложение упало на украинском"
  grep -A 30 "FATAL EXCEPTION" "$OUT/logcat-uk.txt" | head -n 60
  FAIL=1
fi
adb shell am force-stop "$PKG"
adb shell am start -W -n "$PKG/.ui.MainActivity" --es debug_lang ru >/dev/null 2>&1 || true
sleep 5

log "ТВ с крупным шрифтом и другим масштабом экрана (как бывает в настройках телевизоров)"
adb shell am force-stop "$PKG"
adb shell settings put system font_scale 1.3
adb shell wm density 360
sleep 3
adb logcat -c || true
adb shell am start -W -n "$PKG/.ui.MainActivity" --es debug_ui_mode tv
sleep 15
wake
shot 59-bigfont-home
key KEYCODE_DPAD_DOWN KEYCODE_DPAD_DOWN
sleep 2
shot 59a-bigfont-row2
key KEYCODE_DPAD_DOWN
sleep 2
shot 59b-bigfont-row3
key KEYCODE_DPAD_UP KEYCODE_DPAD_UP KEYCODE_DPAD_UP KEYCODE_DPAD_UP KEYCODE_DPAD_UP
key KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT
sleep 3
shot 59c-bigfont-settings
big_tab=$(adb logcat -d -s TorrKinoFocus:D | grep " tab " | tail -n 1 | sed 's/.* tab //' | tr -d '\r')
log "Крупный шрифт: вкладка в фокусе — «$big_tab»"
if [ "$big_tab" != "Настройки" ]; then
  log "ОШИБКА: с крупным шрифтом не дошли до вкладки «Настройки»"
  FAIL=1
fi
adb logcat -d > "$OUT/logcat-bigfont.txt" || true
if grep -A1 "FATAL EXCEPTION" "$OUT/logcat-bigfont.txt" | grep -q "Process: $PKG"; then
  log "ОШИБКА: приложение упало с крупным шрифтом"
  grep -A 30 "FATAL EXCEPTION" "$OUT/logcat-bigfont.txt" | head -n 60
  FAIL=1
fi
adb shell am force-stop "$PKG"
adb shell settings put system font_scale 1.0
adb shell wm density reset
sleep 3

log "Телефон: вид «телефон» на экране телефона, вертикально"
adb shell am force-stop "$PKG"
adb shell wm size 1080x2340
adb shell wm density 420
sleep 3
adb logcat -c || true
adb shell am start -W -n "$PKG/.ui.MainActivity" --es debug_ui_mode phone
sleep 15
shot 60-phone-home
adb shell input swipe 540 1900 540 900 500
sleep 3
shot 61-phone-home-scrolled
adb shell input swipe 540 900 540 1900 500
sleep 2
wake
# Первый ряд — новинки
key KEYCODE_DPAD_DOWN
key KEYCODE_DPAD_CENTER
sleep 6
shot 62-phone-details
adb shell input swipe 540 1900 540 700 500
sleep 2
shot 62a-phone-details-scrolled
key KEYCODE_BACK
sleep 2
log "Телефон: вкладки «Категории», «Поиск» и «Настройки» (вкладки прокручиваются)"
wake
key KEYCODE_DPAD_RIGHT
sleep 8
shot 62b-phone-categories
key KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT
sleep 2
shot 63-phone-search
key KEYCODE_DPAD_RIGHT
sleep 3
shot 64-phone-settings
key KEYCODE_DPAD_DOWN KEYCODE_DPAD_DOWN KEYCODE_DPAD_DOWN KEYCODE_DPAD_DOWN KEYCODE_DPAD_DOWN KEYCODE_DPAD_DOWN
sleep 2
shot 65-phone-settings-screen
log "Телефон: горизонтально"
adb shell wm size 2340x1080
sleep 4
shot 66-phone-landscape
if [ -n "${FILE_ID:-}" ]; then
  log "Телефон: плеер"
  adb shell "am start -n $PKG/.player.PlayerActivity --es hash $BBB_HASH --ei file_id $FILE_ID --es file_name 'Big Buck Bunny.mp4' --es title 'Big Buck Bunny'"
  sleep 15
  adb shell input tap 1170 540
  sleep 1.5
  shot 67-phone-player
  log "Телефон: кнопка «⟳ Поворот» в левом верхнем углу панели плеера"
  adb shell input tap 190 100
  sleep 4
  shot 68-phone-player-rotated
  if adb logcat -d -s TorrKinoPlayer:I | grep -q "orientation portrait"; then
    log "Поворот: вертикально"
  else
    log "⚠ Нажатие не попало на кнопку поворота (см. снимки 67, 68)"
  fi
  adb shell input tap 540 300
  sleep 1.5
  shot 68a-phone-player-portrait-controls
  adb shell input keyevent KEYCODE_BACK
  sleep 1
  adb shell input keyevent KEYCODE_BACK
  sleep 2
fi
adb logcat -d > "$OUT/logcat-phone.txt" || true
if grep -A1 "FATAL EXCEPTION" "$OUT/logcat-phone.txt" | grep -q "Process: $PKG"; then
  log "ОШИБКА: приложение упало в виде «телефон»"
  grep -A 30 "FATAL EXCEPTION" "$OUT/logcat-phone.txt" | head -n 60
  FAIL=1
fi
adb shell wm size reset
adb shell wm density reset
adb shell am force-stop "$PKG"
adb shell am start -W -n "$PKG/.ui.MainActivity" --es debug_ui_mode auto >/dev/null 2>&1 || true
sleep 2
exit $FAIL
