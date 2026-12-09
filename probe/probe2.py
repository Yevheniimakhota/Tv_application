"""Раунд 2: API TVP, живые эфиры YouTube официальных каналов, Polsat News, каналы в телепрограмме."""
import json, re, sys, urllib.parse, concurrent.futures as cf
sys.path.insert(0, "probe")
from probe import get, text, stream_probe

OUT = sys.argv[1]
res = {}
YT_H = {"Cookie": "CONSENT=YES+cb; SOCS=CAI", "Accept-Language": "uk,pl;q=0.9,en;q=0.8"}

# ---------- TVP
tvp = {}
page = get("https://stream.tvp.pl/")
html = text(page["body"])
scripts = re.findall(r"""<script[^>]+src=["']([^"']+)["']""", html)
tvp["scripts"] = scripts
apis = set()
for s in scripts:
    u = urllib.parse.urljoin("https://stream.tvp.pl/", s)
    b = text(get(u, limit=6_000_000)["body"])
    apis |= set(re.findall(r"""["'`](/?api/[A-Za-z0-9_./{}$:-]+|https?://[a-z.]*tvp\.pl/[A-Za-z0-9_./{}$:-]*(?:api|token|stream)[A-Za-z0-9_./{}$:-]*)""", b))
tvp["apis"] = sorted(apis)[:200]
probe_urls = [
  "https://stream.tvp.pl/api/tvp-stream/stream/data?station_code=T1D",
  "https://stream.tvp.pl/api/tvp-stream/stream/data?stationCode=T1D",
  "https://stream.tvp.pl/api/tvp-stream/stream/data?station_id=5d1dccc1fa06f9682b0f9922",
  "https://stream.tvp.pl/api/tvp-stream/program-tv/index?station_code=T1D",
  "https://stream.tvp.pl/api/tvp-stream/program-tv/index?station_code=T1D&date=2026-12-09",
  "https://vod.tvp.pl/api/products/399699/videos/playlist?platform=BROWSER&videoType=LIVE",
  "https://vod.tvp.pl/api/products/399699/videos/playlist?platform=SMART_TV&videoType=LIVE",
  "https://vod.tvp.pl/api/products/lives/399699?lang=pl&platform=BROWSER",
]
tvp["calls"] = {u: (lambda r: {"status": r["status"], "body": text(r["body"])[:2500]})(get(u)) for u in probe_urls}
lives = get("https://vod.tvp.pl/api/products/lives?platform=BROWSER&lang=pl&maxResults=100")
try:
    tvp["lives"] = [(i["id"], i["title"], i.get("externalUid")) for i in json.loads(lives["body"])["items"]]
except Exception as e:
    tvp["lives"] = str(e)
st = get("https://stream.tvp.pl/api/tvp-stream/program-tv/stations")
try:
    tvp["stations"] = [(i["id"], i["name"], i["code"]) for i in json.loads(st["body"])["data"]]
except Exception as e:
    tvp["stations"] = str(e)
res["tvp"] = tvp

# ---------- YouTube: официальные каналы и их живые эфиры
QUERIES = {
  "ua:1+1 Марафон": "1+1 Марафон наживо", "ua:Суспільне": "Суспільне Новини наживо", "ua:Рада": "телеканал Рада наживо",
  "ua:5 канал": "5 канал наживо", "ua:Прямий": "Прямий наживо", "ua:Еспресо": "Еспресо наживо", "ua:24 Канал": "24 Канал наживо",
  "ua:Новини.LIVE": "Новини.LIVE наживо", "ua:Київ": "телеканал Київ наживо", "ua:FREEДОМ": "FREEДОМ наживо",
  "ua:Дім": "телеканал Дім наживо", "ua:Апостроф TV": "Апостроф TV наживо", "ua:I-UA.tv": "I-UA.tv наживо", "ua:ATR": "ATR наживо",
  "ua:Армія TV": "Армія TV наживо", "ua:Обозреватель TV": "OBOZ TV наживо", "ua:ICTV": "ICTV Факти наживо", "ua:Інтер": "Інтер Подробиці наживо",
  "ua:Ми Україна": "Ми Україна наживо", "ua:Kyiv24": "Київ24 наживо",
  "pl:Republika": "Telewizja Republika na żywo", "pl:wPolsce24": "wPolsce24 na żywo", "pl:Polsat News": "Polsat News na żywo",
  "pl:TVN24": "TVN24 na żywo", "pl:TVP Info": "TVP Info na żywo", "pl:Polsat": "Polsat na żywo",
}
def yt_search(item):
    name, q = item
    r = get("https://www.youtube.com/results?search_query=" + urllib.parse.quote(q) + "&sp=EgJAAQ%253D%253D", headers=YT_H)
    b = text(r["body"])
    out = []
    for m in re.finditer(r'"videoRenderer":\{"videoId":"([\w-]{11})"', b):
        seg = b[m.start(): m.start() + 6000]
        title = (re.search(r'"title":\{"runs":\[\{"text":"([^"]+)"', seg) or [None, ""])[1]
        owner = (re.search(r'"ownerText":\{"runs":\[\{"text":"([^"]+)"', seg) or [None, ""])[1]
        cid = (re.search(r'"browseId":"(UC[\w-]{22})"', seg) or [None, ""])[1]
        verified = "BADGE_STYLE_TYPE_VERIFIED" in seg
        live = "BADGE_STYLE_TYPE_LIVE_NOW" in seg or '"style":"LIVE"' in seg
        out.append({"video": m.group(1), "title": title[:90], "owner": owner, "channel": cid, "verified": verified, "live": live})
        if len(out) >= 6: break
    return name, {"status": r["status"], "results": out}
with cf.ThreadPoolExecutor(8) as ex:
    res["youtube_search"] = dict(ex.map(yt_search, QUERIES.items()))

HANDLES = ["@SuspilneNews", "@kanalDIM", "@ApostropheTV", "@novynylive", "@TelewizjawPolsce24", "@polsatnewsplofc", "@FREEDOM_TV", "@Telewizja_Republika", "@espresotv", "@5kanal", "@24kanal", "@radatvchannel", "@tsnua", "@kyivtv"]
def yt_channel(h):
    r = get("https://www.youtube.com/" + h, headers=YT_H)
    b = text(r["body"])
    cid = (re.search(r'"channelId":"(UC[\w-]{22})"', b) or re.search(r'<meta itemprop="identifier" content="(UC[\w-]{22})"', b) or [None, ""])[1]
    title = (re.search(r'<meta property="og:title" content="([^"]+)"', b) or [None, ""])[1]
    return h, {"status": r["status"], "channel": cid, "title": title}
with cf.ThreadPoolExecutor(8) as ex:
    res["youtube_handles"] = dict(ex.map(yt_channel, HANDLES))

# Встраиваемость живого эфира по каналу
chans = set()
for v in res["youtube_search"].values():
    for x in v["results"]:
        if x["live"] and x["channel"]: chans.add(x["channel"])
for v in res["youtube_handles"].values():
    if v["channel"]: chans.add(v["channel"])
def yt_embed(cid):
    r = get(f"https://www.youtube.com/embed/live_stream?channel={cid}", headers=dict(YT_H, Referer="https://torrkino.app/"))
    b = text(r["body"])
    vid = (re.search(r'"videoId":"([\w-]{11})"', b) or [None, ""])[1]
    status = (re.search(r'"playabilityStatus":\{"status":"(\w+)"', b) or [None, ""])[1]
    reason = (re.search(r'"reason":"([^"]{0,120})', b) or [None, ""])[1]
    oe = get(f"https://www.youtube.com/oembed?url=https://www.youtube.com/watch?v={vid}&format=json") if vid else {"status": 0}
    return cid, {"status": r["status"], "video": vid, "playability": status, "reason": reason, "oembed": oe["status"], "len": len(b)}
with cf.ThreadPoolExecutor(8) as ex:
    res["youtube_embed"] = dict(ex.map(yt_embed, sorted(chans)))

# ---------- Polsat News: страница эфира
pn = get("https://www.polsatnews.pl/")
links = sorted(set(re.findall(r'href="(https?://[^"]*polsatnews\.pl[^"]*(?:zywo|live|transmisj)[^"]*)"', text(pn["body"]))))[:10]
res["polsatnews"] = {"links": links, "pages": {}}
for l in links[:5]:
    r = get(l)
    b = text(r["body"])
    res["polsatnews"]["pages"][l] = {"status": r["status"], "pluscdn": sorted(set(re.findall(r'https?:[\\/]+[a-z0-9.-]*pluscdn\.pl[^"\'\s<>]+', b)))[:5],
                                     "yt": sorted(set(re.findall(r'youtube\.com/embed/([\w-]{11})', b)))[:5], "player": b.count("player")}

# ---------- Телепрограмма: id каналов
def epg_ids(url):
    r = get(url, limit=80_000_000)
    b = text(r["body"])
    ids = re.findall(r'<channel id="([^"]+)"', b)
    return [i for i in ids if re.search(r"tvp|polsat|tvn|puls|republika|trwam|polsce|1\+1|1plus1|plus1|ictv|stb|inter|suspil|pershyi|rada|espreso|pryamyi|pryamiy|5kanal|channel5|5\.ua|24kanal|novyny|freedom|marafon|kyiv|dim|apostrof|atr|army|i-ua|oboz", i, re.I)]
res["epg_ids"] = {"PL1": epg_ids("https://epgshare01.online/epgshare01/epg_ripper_PL1.xml.gz"),
                  "UA1": epg_ids("https://epgshare01.online/epgshare01/epg_ripper_UA1.xml.gz")}

# ---------- Повтор Puls 2 (в прошлый раз сегмент 400)
res["puls2"] = stream_probe("Puls 2", "https://edge01.cdn.emitel.pl/bpk-tv/Puls2_HD/hbbtv-hls/index.m3u8")
json.dump(res, open(OUT, "w"), ensure_ascii=False, indent=1)
print("done")
