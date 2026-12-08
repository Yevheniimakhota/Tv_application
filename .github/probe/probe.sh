#!/usr/bin/env bash
# Временная диагностика вёрстки трекеров (удалить после настройки)
UA="Mozilla/5.0 (Linux; Android 11; Android TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36"
QUTF=$(printf 'Дюна' | xxd -p | sed 's/../%&/g' | tr a-f A-F)
Q1251=$(printf 'Дюна' | iconv -f utf-8 -t cp1251 | xxd -p | sed 's/../%&/g' | tr a-f A-F)
for host in kinozal.tv kinozal.me kinozal.guru; do
  echo "=== $host"; getent hosts $host; curl -sS -m 20 -A "$UA" -o /tmp/k.html -w "code=%{http_code} size=%{size_download}\n" "https://$host/browse.php?s=$Q1251" 2>&1 | tail -2
done
echo "=== NNM: строка результата"
curl -sL -A "$UA" "https://nnmclub.to/forum/tracker.php?nm=$QUTF" | iconv -f cp1251 -t utf-8 > /tmp/n.txt
ln=$(grep -n -m1 'class="prow1"' /tmp/n.txt | cut -d: -f1); sed -n "$ln,$((ln+30))p" /tmp/n.txt | cut -c1-300
t=$(grep -o 'viewtopic.php?t=[0-9]*' /tmp/n.txt | head -1)
echo "=== NNM: страница раздачи $t (гость)"
curl -sL -A "$UA" "https://nnmclub.to/forum/$t" | iconv -f cp1251 -t utf-8 > /tmp/t.txt
grep -o '<a[^>]*href="magnet:[^"]\{0,80\}' /tmp/t.txt | head -2
grep -o '<a[^>]*download.php?id=[0-9]*[^>]*>' /tmp/t.txt | head -2
