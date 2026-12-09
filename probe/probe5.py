"""Раунд 5: зеркала Jacred, ответы Rutracker (Cloudflare?), подсказки Wikidata."""
import json, sys, time, gzip, urllib.request, urllib.parse, urllib.error, concurrent.futures as cf, re
OUT = sys.argv[1]
APP_UA = "Mozilla/5.0 (Linux; Android 11; Android TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36"
NEW_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"

def req(url, ua=APP_UA, data=None, headers=None, limit=2_000_000):
    h = {"User-Agent": ua, "Accept": "text/html,application/json,*/*", "Accept-Language": "ru-RU,ru;q=0.9,en;q=0.6"}
    if headers: h.update(headers)
    t = time.time()
    r0 = urllib.request.Request(url, headers=h, data=data)
    try:
        r = urllib.request.urlopen(r0, timeout=25)
        code, hdr, body, final = r.status, r.headers, r.read(limit), r.geturl()
    except urllib.error.HTTPError as e:
        code, hdr, body, final = e.code, e.headers, e.read(limit), url
    except Exception as e:
        return {"error": f"{type(e).__name__}: {e}"[:200], "ms": int((time.time()-t)*1000)}
    if hdr.get("Content-Encoding") == "gzip":
        try: body = gzip.decompress(body)
        except Exception: pass
    text = body.decode("utf-8", "replace")
    cookies = [c.split("=")[0] for c in hdr.get_all("Set-Cookie") or []]
    return {"code": code, "final": final, "ms": int((time.time()-t)*1000), "len": len(body), "type": hdr.get("Content-Type", ""),
            "server": hdr.get("Server", ""), "cf_ray": bool(hdr.get("CF-RAY")), "cf_mitigated": hdr.get("cf-mitigated", ""),
            "cookies": cookies, "markers": [m for m in ("Just a moment", "cf-chl", "challenge-platform", "Checking your browser", "ddos-guard", "DDoS-Guard", "captcha", "cap_code") if m in text],
            "title": (re.search(r"<title>([^<]*)", text) or [None, ""])[1][:100], "text": text}

res = {}
JACRED = ["https://jac.red", "https://jacred.su", "https://jacred.stream", "https://jac-red.ru", "https://ru.jacred.pro", "https://jacred.pro",
          "https://freebie.tom.ru", "https://jacred.xyz", "https://jacred.viewbox.dev", "https://jr.maxvol.pro", "https://jacred.ru", "https://redapi.cfhttp.top"]
def jac(base):
    out = {}
    for q in ("matrix", "Матрица"):
        r = req(base + "/api/v2.0/indexers/all/results?apikey=&Query=" + urllib.parse.quote(q))
        t = r.pop("text", "")
        try:
            j = json.loads(t); rows = j.get("Results") or []
            r["results"] = len(rows); r["first"] = rows[0].get("Title", "")[:80] if rows else ""
            r["trackers"] = sorted({x.get("Tracker", "") for x in rows})[:12]
        except Exception:
            r["body"] = t[:200]
        out[q] = r
    return base, out
with cf.ThreadPoolExecutor(6) as ex:
    res["jacred"] = dict(ex.map(jac, JACRED))

rt = {}
for base in ("https://rutracker.org", "https://rutracker.net"):
    for ua_name, ua in (("app", APP_UA), ("new", NEW_UA)):
        k = f"{base} {ua_name}"
        o = {}
        for name, path, data in (("index", "/forum/index.php", None), ("login_get", "/forum/login.php", None),
                                 ("login_post", "/forum/login.php", urllib.parse.urlencode({"login_username": "probe_user_x1", "login_password": "wrong", "login": "вход"}, encoding="cp1251").encode()),
                                 ("search", "/forum/tracker.php?nm=matrix", None)):
            r = req(base + path, ua=ua, data=data, headers={"Referer": base + "/forum/login.php"} if data else None)
            t = r.pop("text", "")
            if name == "login_post":
                r["snippet"] = re.sub(r"\s+", " ", re.sub(r"<[^>]+>", " ", t))[:400]
            o[name] = r
        rt[k] = o
res["rutracker"] = rt

sug = {}
for q in ("Агенты А", "Мстит", "Интерстел", "Дюна", "Breaking Ba"):
    r = req("https://www.wikidata.org/w/api.php?action=wbsearchentities&format=json&type=item&limit=20&language=ru&uselang=ru&search=" + urllib.parse.quote(q),
            ua="TorrKino-TV/1.0 (Android TV media app)")
    t = r.pop("text", "")
    try:
        sug[q] = [(x.get("label"), x.get("description")) for x in json.loads(t).get("search", [])]
    except Exception:
        sug[q] = r
    r = req("https://ru.wikipedia.org/w/api.php?action=opensearch&format=json&namespace=0&limit=10&search=" + urllib.parse.quote(q),
            ua="TorrKino-TV/1.0 (Android TV media app)")
    t = r.pop("text", "")
    try: sug[q + " (wiki)"] = json.loads(t)[1]
    except Exception: sug[q + " (wiki)"] = r
res["suggest"] = sug
json.dump(res, open(OUT, "w"), ensure_ascii=False, indent=1)
print("done")
