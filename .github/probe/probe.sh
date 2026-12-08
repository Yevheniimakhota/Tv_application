#!/usr/bin/env bash
# Временная диагностика вёрстки трекеров (удалить после настройки)
UA="Mozilla/5.0 (Linux; Android 11; Android TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36"
Q1251=$(printf 'Дюна' | iconv -f utf-8 -t cp1251 | xxd -p | sed 's/../%&/g' | tr a-f A-F)
QUTF=$(printf 'Дюна' | xxd -p | sed 's/../%&/g' | tr a-f A-F)
probe() {
  local name="$1" url="$2" enc="$3" pat="$4" extra="${5:-}"
  echo "=================== $name :: $url"
  curl -sL -A "$UA" -H "Accept-Language: ru-RU,ru;q=0.9" $extra -o /tmp/p.html -w "code=%{http_code} size=%{size_download} final=%{url_effective}\n" "$url"
  if [ "$enc" = "cp1251" ]; then iconv -f cp1251 -t utf-8 /tmp/p.html > /tmp/p.txt 2>/dev/null || cp /tmp/p.html /tmp/p.txt; else cp /tmp/p.html /tmp/p.txt; fi
  echo "title: $(grep -o '<title>[^<]*' /tmp/p.txt | head -1)"
  echo "charset: $(grep -oiE 'charset=[a-z0-9-]+' /tmp/p.txt | head -1)"
  echo "matches '$pat': $(grep -o "$pat" /tmp/p.txt | wc -l); 'Дюна': $(grep -o 'Дюна' /tmp/p.txt | wc -l)"
  grep -n -m1 "$pat" /tmp/p.txt | cut -c1-200
  local ln=$(grep -n -m1 "$pat" /tmp/p.txt | cut -d: -f1)
  if [ -n "$ln" ]; then sed -n "$((ln>15?ln-15:1)),$((ln+25))p" /tmp/p.txt | cut -c1-400; fi
  echo "--- forms:"; grep -oiE '<form[^>]*>' /tmp/p.txt | head -5
  grep -oiE '<input[^>]*name="[a-z_]+"[^>]*>' /tmp/p.txt | head -15
}
probe "kinozal browse" "https://kinozal.tv/browse.php?s=$Q1251&g=0&c=0&v=0&d=0&w=0&t=1&f=0" cp1251 'details.php?id='
probe "kinozal browse utf" "https://kinozal.tv/browse.php?s=$QUTF" cp1251 'details.php?id='
probe "nnm tracker nm" "https://nnmclub.to/forum/tracker.php?nm=$Q1251" cp1251 'viewtopic.php?t='
probe "nnm tracker nm f=-1" "https://nnmclub.to/forum/tracker.php?nm=$Q1251&f=-1" cp1251 'viewtopic.php?t='
probe "nnm tracker utf" "https://nnmclub.to/forum/tracker.php?nm=$QUTF" cp1251 'viewtopic.php?t='
probe "nnm tracker POST" "https://nnmclub.to/forum/tracker.php" cp1251 'viewtopic.php?t=' "--data nm=$Q1251&f=-1&submit_search=%CF%EE%E8%F1%EA"
probe "rutracker login page" "https://rutracker.org/forum/login.php" cp1251 'login_username'
probe "rutracker search guest" "https://rutracker.org/forum/tracker.php?nm=$Q1251" cp1251 'tLink'
