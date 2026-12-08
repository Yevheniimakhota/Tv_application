#!/usr/bin/env bash
# Временная проверка источников: сохраняет ответы сайтов
set -u
mkdir -p out
UA="Mozilla/5.0 (Linux; Android 12; Smart TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36"
get() {
  local name="$1" url="$2"; shift 2
  local code
  code=$(curl -s -L -m 40 -A "$UA" -H "Accept-Language: ru,en;q=0.8" "$@" -o "out/$name.body" -D "out/$name.headers" -w "%{http_code} %{size_download} %{url_effective}" "$url")
  echo "$name: $code" | tee -a out/summary.txt
  head -c 600000 "out/$name.body" > "out/$name.tmp" && mv "out/$name.tmp" "out/$name.body"
}
Q="%D0%94%D1%8E%D0%BD%D0%B0"
get rutor_top "https://rutor.info/top"
first=$(grep -o 'href="/torrent/[0-9]*[^"]*"' out/rutor_top.body | head -1 | sed 's/href="//;s/"$//')
second=$(grep -o 'href="/torrent/[0-9]*[^"]*"' out/rutor_top.body | sed -n '40p' | sed 's/href="//;s/"$//')
echo "first=$first second=$second" | tee -a out/summary.txt
get rutor_details1 "https://rutor.info$first"
get rutor_details2 "https://rutor.info$second"
get rutor_cat_films "https://rutor.info/top/1"
get bitru_search2 "https://bitru.org/browse.php?s=$Q&sort=&tmp=&cat=&subcat=&year=&country=&sound=&soundtrack=&subtitles=#content"
get bitru_api "https://bitru.org/api.php?act=search&query=$Q"
get torrentscsv "https://torrents-csv.com/service/search?q=dune&size=20"
get yts "https://yts.mx/api/v2/list_movies.json?query_term=dune&limit=10"
get yts_lt "https://yts.lt/api/v2/list_movies.json?query_term=dune&limit=10"
get knaben "https://api.knaben.org/v1" -X POST -H "Content-Type: application/json" --data '{"search_type":"100%","search_field":"title","query":"dune","order_by":"seeders","order_direction":"desc","from":0,"size":20,"hide_unsafe":true,"hide_xxx":true}'
get knaben_ru "https://api.knaben.org/v1" -X POST -H "Content-Type: application/json" --data '{"search_type":"100%","search_field":"title","query":"Дюна","order_by":"seeders","order_direction":"desc","from":0,"size":20,"hide_unsafe":true,"hide_xxx":true}'
get nnm_top "https://nnmclub.to/forum/portal.php?c=10"
get toloka "https://toloka.to/tracker.php?nm=$Q"
get selezen "https://open.selezen.org/index.php?do=search&subaction=search&story=$Q"
