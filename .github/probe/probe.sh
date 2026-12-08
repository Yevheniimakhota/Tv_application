#!/usr/bin/env bash
# Временная проверка источников: сохраняет ответы сайтов
set -u
mkdir -p out
UA="Mozilla/5.0 (Linux; Android 12; Smart TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36"
get() {
  local name="$1" url="$2"
  local code
  code=$(curl -s -L -m 40 -A "$UA" -H "Accept-Language: ru,en;q=0.8" -o "out/$name.body" -D "out/$name.headers" -w "%{http_code} %{size_download} %{url_effective}" "$url")
  echo "$name: $code" | tee -a out/summary.txt
  head -c 400000 "out/$name.body" > "out/$name.tmp" && mv "out/$name.tmp" "out/$name.body"
}
Q="%D0%94%D1%8E%D0%BD%D0%B0"   # Дюна (UTF-8)
Q1251="%C4%FE%ED%E0"           # Дюна (cp1251)
get jacred_xyz_v1 "https://jacred.xyz/api/v1.0/torrents?search=$Q"
get jacred_xyz_v2 "https://jacred.xyz/api/v2.0/indexers/all/results?apikey=&Query=$Q"
get jac_red_v1 "https://jac.red/api/v1.0/torrents?search=$Q"
get jac_red_v2 "https://jac.red/api/v2.0/indexers/all/results?apikey=&Query=$Q"
get jacred_pro_v1 "https://jacred.pro/api/v1.0/torrents?search=$Q"
get jacred_viewbox_v1 "https://jacred.viewbox.dev/api/v1.0/torrents?search=$Q"
get jacred_stats "https://jacred.xyz/stats/torrents"
get apibay "https://apibay.org/q.php?q=Dune&cat=200"
get apibay_ru "https://apibay.org/q.php?q=$Q&cat=200"
get megapeer_home "https://megapeer.vip/"
get megapeer_search "https://megapeer.vip/browse.php?search=$Q1251"
get megapeer_search_utf "https://megapeer.vip/browse.php?search=$Q"
get bitru_home "https://bitru.org/"
get bitru_search "https://bitru.org/browse.php?s=$Q"
get torrentby_home "https://torrent.by/"
get torrentby_search "https://torrent.by/search/?search=$Q"
get rutor_check "https://rutor.info/search/0/0/100/2/$Q"
