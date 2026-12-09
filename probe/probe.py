"""Разведка бесплатных официальных трансляций (запускается в GitHub Actions)."""
import gzip, json, re, sys, time, urllib.request, urllib.error, urllib.parse, concurrent.futures as cf

UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36"
OUT = sys.argv[1] if len(sys.argv) > 1 else ""

def get(url, limit=3_000_000, headers=None, data=None):
    h = {"User-Agent": UA, "Accept": "*/*", "Accept-Language": "pl,uk;q=0.9,en;q=0.8"}
    if headers: h.update(headers)
    req = urllib.request.Request(url, headers=h, data=data)
    t = time.time()
    try:
        with urllib.request.urlopen(req, timeout=20) as r:
            body = r.read(limit)
            if r.headers.get("Content-Encoding") == "gzip" or url.endswith(".gz"):
                try: body = gzip.decompress(body)
                except Exception: pass
            return {"status": r.status, "url": r.geturl(), "type": r.headers.get("Content-Type", ""), "body": body, "ms": int((time.time()-t)*1000)}
    except urllib.error.HTTPError as e:
        return {"status": e.code, "url": url, "type": "", "body": e.read(2000) if e.fp else b"", "ms": int((time.time()-t)*1000)}
    except Exception as e:
        return {"status": 0, "url": url, "type": "", "body": str(e).encode(), "ms": int((time.time()-t)*1000)}

STREAM_RE = re.compile(r"""https?:(?:\\?/){2}[^"'\s<>()\\]+?\.(?:m3u8|mpd)(?:\?[^"'\s<>\\]*)?""")
IFRAME_RE = re.compile(r"""<iframe[^>]+src=["']([^"']+)["']""", re.I)
YT_RE = re.compile(r"""youtube(?:-nocookie)?\.com/(?:embed/|watch\?v=|live/)([\w-]{11})|youtube\.com/(@[\w.-]+|channel/[\w-]+)(?:/live)?""")
SCRIPT_RE = re.compile(r"""<script[^>]+src=["']([^"']+)["']""", re.I)

PAGES = {
  # Украина
  "ua:Суспільне": ["https://suspilne.media/online/", "https://suspilne.media/live/", "https://tv.suspilne.media/"],
  "ua:1+1 Марафон": ["https://1plus1.video/tvguide/1plus1marafon/online", "https://1plus1.ua/marafon"],
  "ua:1+1 Україна": ["https://1plus1.video/tvguide/1plus1/online"],
  "ua:ТЕТ": ["https://1plus1.video/tvguide/tet/online"],
  "ua:2+2": ["https://1plus1.video/tvguide/2plus2/online"],
  "ua:ICTV": ["https://teleportal.ua/online/ictv", "https://ictv.ua/online/"],
  "ua:СТБ": ["https://teleportal.ua/online/stb"],
  "ua:Новий": ["https://teleportal.ua/online/novyi"],
  "ua:Інтер": ["https://inter.ua/uk/live", "https://inter.ua/live"],
  "ua:Рада": ["https://www.rada.tv/online", "https://rada.tv/", "https://www.rada.tv/"],
  "ua:5 канал": ["https://www.5.ua/live", "https://www.5.ua/onlajn", "https://www.5.ua/"],
  "ua:Прямий": ["https://prm.ua/online/", "https://prm.ua/live/", "https://prm.ua/"],
  "ua:Еспресо": ["https://espreso.tv/online", "https://espreso.tv/"],
  "ua:24 Канал": ["https://24tv.ua/online/", "https://24tv.ua/"],
  "ua:Новини.LIVE": ["https://novyny.live/live", "https://novyny.live/tv", "https://novyny.live/"],
  "ua:Київ": ["https://kyivtv.com.ua/", "https://tvkyiv.ua/online", "https://kyiv.media/live"],
  "ua:FREEДОМ": ["https://uatv.ua/uk/online/", "https://uatv.ua/online/", "https://uatv.ua/"],
  "ua:Дім": ["https://kanaldim.tv/online/", "https://kanaldim.tv/"],
  "ua:Армія TV": ["https://armytv.com.ua/live", "https://armytv.com.ua/"],
  "ua:ATR": ["https://atr.ua/live", "https://atr.ua/"],
  "ua:Апостроф TV": ["https://apostrophe.ua/tv", "https://apostrophe.ua/"],
  "ua:I-UA.tv": ["https://i-ua.tv/", "https://i-ua.tv/online"],
  "ua:Обозреватель TV": ["https://www.obozrevatel.com/tv/", "https://tv.obozrevatel.com/"],
  # Польша
  "pl:TVP Stream": ["https://stream.tvp.pl/", "https://tvpstream.vod.tvp.pl/"],
  "pl:Republika": ["https://tvrepublika.pl/live", "https://tvrepublika.pl/", "https://tvrepublika.pl/na-zywo"],
  "pl:Polsat News": ["https://www.polsatnews.pl/na-zywo/", "https://www.polsatnews.pl/"],
  "pl:Polsat Box Go": ["https://polsatboxgo.pl/", "https://polsatboxgo.pl/kanaly-tv"],
  "pl:Player TVN": ["https://player.pl/kanaly-tv", "https://tvn24.pl/na-zywo"],
  "pl:wPolsce24": ["https://wpolsce24.tv/", "https://wpolsce24.tv/live"],
  "pl:TV Puls": ["https://tv.puls.pl/", "https://pulstv.pl/", "https://tvpuls.pl/"],
  "pl:TV Trwam": ["https://tv-trwam.pl/na-zywo", "https://tv-trwam.pl/"],
  "pl:Nowa TV": ["https://nowatv.pl/", "https://nowatv.pl/na-zywo"],
  "pl:Eska TV": ["https://www.eskago.pl/tv", "https://eskatv.pl/"],
  "pl:Super Express TV": ["https://www.se.pl/tv/"],
}

STREAMS = {
  "ua:24 Канал luxnet": "https://streamvideol1.luxnet.ua/news24/smil:news24.stream.smil/playlist.m3u8",
  "ua:24 Канал live-tv.cloud": "https://cdn15.live-tv.cloud/ua_infinitas_tv/news24-abr/playlist.m3u8",
  "ua:FREEДОМ cosmonova": "https://freedom.cdn-01.cosmonova.net.ua/mobile-app/main/freedom/master.m3u8",
  "ua:ATR cosmonova": "https://atr-live.cdn-01.cosmonova.net.ua/hls/atr_ua_hi/index.m3u8",
  "ua:I-UA.tv": "https://kie2.cdn.i-ua.tv/hlsme/iuatv.m3u8",
  "ua:Апостроф nashnet": "https://ext.cdn.nashnet.tv/228.0.2.165/index.m3u8",
  "ua:Обозреватель nashnet": "https://ext.cdn.nashnet.tv/228.0.0.148/index.m3u8",
  "ua:Перший ipnet": "https://api-tv.ipnet.ua/api/v1/manifest/2118742505.m3u8",
  "ua:5 канал ipnet": "https://api-tv.ipnet.ua/api/v1/manifest/2118742539.m3u8",
  "ua:Еспресо ipnet": "https://api-tv.ipnet.ua/api/v1/manifest/2118742594.m3u8",
  "ua:Київ ipnet": "https://api-tv.ipnet.ua/api/v1/manifest/1293296300.m3u8",
  "ua:Армія ipnet": "https://api-tv.ipnet.ua/api/v1/manifest/2118742632.m3u8",
  "ua:Рада live-tv.cloud": "https://cdn15.live-tv.cloud/ua_infinitas_tv/rada-abr/playlist.m3u8",
  "ua:Суспільне Культура": "https://cdn15.live-tv.cloud/suspilne/kultura-abr/playlist.m3u8",
  "pl:TV Puls emitel": "https://edge01.cdn.emitel.pl/bpk-tv/Puls_HD/hbbtv-hls/index.m3u8",
  "pl:Puls 2 emitel": "https://edge01.cdn.emitel.pl/bpk-tv/Puls2_HD/hbbtv-hls/index.m3u8",
  "pl:Polsat News pluscdn": "https://cdn-s-lb2.pluscdn.pl/lv/1517830/349/hls/f03a76f3/masterlist.m3u8",
  "pl:Polsat pluscdn": "https://cdn-s-playnow-live.pluscdn.pl/ch/1502600/308/dash/20a18c30/live.mpd",
  "pl:TV4 pluscdn": "https://cdn-s-playnow-live.pluscdn.pl/ch/1502601/309/dash/e25c2c93/live.mpd",
  "pl:TVP Polonia redge": "https://n-5-2.eu.cdn-redge.media/livehls/oeu/mt/live/tvp_polonia/live.livx/playlist.m3u8",
  "pl:wPolsce24 onnetwork": "https://str.onnetwork.tv/hls/onnet-358726_hi/index.m3u8",
  "pl:TV Trwam insys": "https://live-ch1.trwam.cf.insyscd.net/out/v1/b99041a282774d4a8fe84a54243af5de/trwamtv-live-ch1.mpd",
  "pl:Euronews PL": "https://cdn-euronews.akamaized.net/live/eds/euronews-pl/26382/index.m3u8",
  "pl:Super Express TV": "https://prx-y5cf8.mediatool.tv/playout/sepl-abr67/index.m3u8",
}

EPG = {
  "epgshare01 PL1": "https://epgshare01.online/epgshare01/epg_ripper_PL1.xml.gz",
  "epgshare01 UA1": "https://epgshare01.online/epgshare01/epg_ripper_UA1.xml.gz",
  "open-epg poland1": "https://www.open-epg.com/files/poland1.xml",
  "open-epg poland2": "https://www.open-epg.com/files/poland2.xml",
  "open-epg ukraine1": "https://www.open-epg.com/files/ukraine1.xml",
  "open-epg ukraine2": "https://www.open-epg.com/files/ukraine2.xml",
  "iptvx.one": "https://iptvx.one/EPG_LITE",
}

def text(b): return b.decode("utf-8", "replace")

def page_probe(name, url):
    r = get(url)
    body = text(r["body"])
    res = {"name": name, "url": url, "status": r["status"], "final": r["url"], "ms": r["ms"],
           "title": (re.search(r"<title[^>]*>(.*?)</title>", body, re.S | re.I) or [None, ""])[1].strip()[:120],
           "streams": sorted(set(s.replace("\\/", "/") for s in STREAM_RE.findall(body)))[:20],
           "youtube": sorted(set("".join(m) for m in YT_RE.findall(body)))[:10],
           "iframes": [], "keywords": {}}
    for kw in ["hls", "m3u8", "player", "darmow", "bezpłat", "geoblock", "jwplayer", "videojs", "video.js", "clappr", "plyr", "streamUrl", "stream_url", "live.mpd"]:
        c = body.lower().count(kw.lower())
        if c: res["keywords"][kw] = c
    for src in IFRAME_RE.findall(body)[:6]:
        full = urllib.parse.urljoin(r["url"], src.replace("&amp;", "&"))
        if not full.startswith("http") or "googletagmanager" in full or "facebook" in full: continue
        ir = get(full)
        ib = text(ir["body"])
        res["iframes"].append({"src": full, "status": ir["status"],
                               "streams": sorted(set(s.replace("\\/", "/") for s in STREAM_RE.findall(ib)))[:10],
                               "youtube": sorted(set("".join(m) for m in YT_RE.findall(ib)))[:5]})
    # Внешние скрипты плеера: ищем ссылки на поток в них (только с того же сайта)
    host = urllib.parse.urlparse(r["url"]).netloc
    found = []
    for src in SCRIPT_RE.findall(body)[:40]:
        full = urllib.parse.urljoin(r["url"], src)
        if urllib.parse.urlparse(full).netloc != host or not re.search(r"player|live|stream|video", full, re.I): continue
        sr = get(full, limit=2_000_000)
        found += STREAM_RE.findall(text(sr["body"]))
    res["script_streams"] = sorted(set(found))[:10]
    return res

def stream_probe(name, url, headers=None):
    r = get(url, limit=200_000, headers=headers)
    res = {"name": name, "url": url, "status": r["status"], "final": r["url"], "ms": r["ms"], "type": r["type"]}
    body = text(r["body"])
    if r["status"] != 200:
        res["error"] = body[:200]
        return res
    if url.split("?")[0].endswith(".mpd") or "<MPD" in body[:500]:
        res["kind"] = "dash"
        res["drm"] = ("ContentProtection" in body)
        res["reps"] = re.findall(r'height="(\d+)"', body)[:8]
        return res
    res["kind"] = "hls"
    lines = [l.strip() for l in body.splitlines() if l.strip()]
    variants = [(lines[i], lines[i+1]) for i, l in enumerate(lines[:-1]) if l.startswith("#EXT-X-STREAM-INF")]
    res["variants"] = [re.search(r"RESOLUTION=(\d+x\d+)", v[0]).group(1) if "RESOLUTION=" in v[0] else "?" for v in variants][:8]
    res["drm"] = "#EXT-X-KEY" in body and "METHOD=NONE" not in body
    media = body
    murl = r["url"]
    if variants:
        murl = urllib.parse.urljoin(r["url"], variants[0][1])
        mr = get(murl, limit=200_000, headers=headers)
        res["variant_status"] = mr["status"]
        media = text(mr["body"])
        res["drm"] = res["drm"] or ("#EXT-X-KEY" in media and "METHOD=NONE" not in media)
    segs = [l for l in media.splitlines() if l.strip() and not l.startswith("#")]
    if segs:
        sr = get(urllib.parse.urljoin(murl, segs[-1].strip()), limit=400_000, headers=headers)
        res["segment_status"] = sr["status"]
        res["segment_bytes"] = len(sr["body"])
        res["segment_ms"] = sr["ms"]
    return res

def tvp_probe():
    out = {}
    for u in ["https://stream.tvp.pl/api/tvp-stream/program-tv/stations", "https://tvpstream.vod.tvp.pl/api/tvp-stream/program-tv/stations",
              "https://stream.tvp.pl/api/tvp-stream/stations", "https://vod.tvp.pl/api/products/lives?platform=BROWSER&lang=pl"]:
        r = get(u)
        out[u] = {"status": r["status"], "body": text(r["body"])[:6000]}
    # Токенайзер для нескольких известных id эфиров (если найдутся в ответе)
    ids = []
    for v in out.values():
        ids += re.findall(r'"(?:video_id|id|code)"\s*:\s*"?(\w+)"?', v["body"])[:200]
    out["ids"] = ids[:80]
    tok = {}
    for vid in [i for i in ids if i.isdigit()][:12]:
        r = get(f"https://api.tvp.pl/tokenizer/token/{vid}")
        tok[vid] = {"status": r["status"], "body": text(r["body"])[:1500]}
    out["tokenizer"] = tok
    return out

def epg_probe(name, url):
    r = get(url, limit=80_000_000)
    body = text(r["body"])
    chans = re.findall(r'<channel id="([^"]+)">\s*<display-name[^>]*>([^<]+)<', body)
    progs = body.count("<programme ")
    return {"name": name, "url": url, "status": r["status"], "bytes": len(r["body"]), "channels": len(chans), "programmes": progs,
            "sample": [c for c in chans if re.search(r"tvp|polsat|tvn|puls|republika|trwam|polsce|1\+1|1plus1|ictv|стб|stb|інтер|inter|суспіл|suspil|rada|рада|espreso|еспресо|прям|pryam|5 канал|channel ?5|24 канал|24kanal|novyny|новини|freedom|марафон|marafon", c[0] + " " + c[1], re.I)][:120],
            "head": body[:300] if not chans else ""}

if __name__ == "__main__":
    with cf.ThreadPoolExecutor(12) as ex:
        pages = list(ex.map(lambda a: page_probe(*a), [(n, u) for n, us in PAGES.items() for u in us]))
        streams = list(ex.map(lambda a: stream_probe(*a), STREAMS.items()))
        epg = list(ex.map(lambda a: epg_probe(*a), EPG.items()))
    found = {}
    for p in pages:
        for s in p["streams"] + p.get("script_streams", []) + [x for f in p["iframes"] for x in f["streams"]]:
            found.setdefault(s, p["name"])
    with cf.ThreadPoolExecutor(12) as ex:
        found_res = list(ex.map(lambda a: stream_probe(a[1] + " (со страницы)", a[0], {"Referer": "https://" + urllib.parse.urlparse(a[0]).netloc + "/"}), list(found.items())[:60]))
    tvp = tvp_probe()
    ip = get("https://ipinfo.io/json")
    json.dump({"runner": text(ip["body"])[:400], "pages": pages, "streams": streams, "found": found_res, "tvp": tvp, "epg": epg},
              open(OUT, "w"), ensure_ascii=False, indent=1)
    print("done")
