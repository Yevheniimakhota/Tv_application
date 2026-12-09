# Rutor: новые раздачи по категориям (сортировка по дате) — для вкладки «Новые фильмы»
import json, sys, urllib.request, re, os, time
UA = "Mozilla/5.0 (Linux; Android 11; Android TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36"
out = {}
os.makedirs("results/rutor", exist_ok=True)
for path in ["/browse/0/1/0/0", "/browse/1/1/0/0", "/browse/0/5/0/0", "/browse/0/7/0/0", "/browse/0/4/0/0", "/"]:
    t = time.time()
    try:
        req = urllib.request.Request("https://rutor.info" + path, headers={"User-Agent": UA, "Accept-Language": "ru"})
        html = urllib.request.urlopen(req, timeout=30).read().decode("utf-8", "replace")
        name = path.strip("/").replace("/", "_") or "index"
        open(f"results/rutor/{name}.html", "w").write(html)
        rows = re.findall(r'<tr class="(?:gai|tum)">(.*?)</tr>', html, re.S)
        items = []
        for r in rows[:100]:
            date = re.search(r'<td>([^<]+)</td>', r)
            title = re.search(r'<a href="/torrent/[^"]+">([^<]+)</a>', r)
            items.append([date.group(1) if date else None, title.group(1) if title else None])
        years = {}
        for d, ti in items:
            m = re.search(r'\((19\d\d|20\d\d)\)', ti or "")
            y = m.group(1) if m else "?"
            years[y] = years.get(y, 0) + 1
        out[path] = {"ms": int((time.time() - t) * 1000), "len": len(html), "rows": len(rows), "first": items[:12], "last": items[-3:], "years": years}
    except Exception as e:
        out[path] = {"error": repr(e)}
json.dump(out, open(sys.argv[1], "w"), ensure_ascii=False, indent=1)
