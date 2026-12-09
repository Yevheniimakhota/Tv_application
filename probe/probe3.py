"""Раунд 3: встраиваемость эфиров YouTube, потоки TVP, Puls 2, id каналов телепрограммы."""
import json, re, sys, concurrent.futures as cf
sys.path.insert(0, "probe")
from probe import get, text, stream_probe

OUT = sys.argv[1]
res = {}
YT_H = {"Cookie": "CONSENT=YES+cb; SOCS=CAI", "Accept-Language": "uk,pl;q=0.9,en;q=0.8"}
CHANNELS = {
  "ICTV": "UCa85JIfBxZgcrsd8Ar7Z9nw", "Факти ICTV": "UCG26bSkEjJc7SqGsxoHNnbA", "1+1": "UCVEaAWKfv7fE1c-ZuBs7TKQ", "ТСН": "UCXoJ8kY9zpLBEz-8saaT3ew",
  "Подробиці": "UC9SqppNMkijU0fCJRDDg9YA", "Ми-Україна": "UCEduOt4TK8TtOaznB45TrhA", "Суспільне Новини": "UCPY6gj8G7dqwPxg9KwHrj5Q",
  "Рада": "UC5V8mErVFOpcQXEb3y9IMZw", "5 канал": "UCkyrSWEcjZKpIwMxiPfOcgg", "Прямий": "UCH9H_b9oJtSHBovh94yB5HA", "Еспресо": "UCMEiyV8N2J93GdPNltPYM6w",
  "24 Канал": "UCja992VI_u2e52c9FHQXw5A", "FREEДОМ": "UCt3igz3aIXfS108KV_jZsMA", "FREEДОМ LIVE": "UCOqFkpNwNLPGOb8EC-mwZYg", "Новини.LIVE": "UC_q55Ow2RZ_vd0Q_Fa0ky3Q",
  "Київ24": "UCT8m5Ltxs5tkhRzvHeAPrtA", "Апостроф": "UC0lnIB2qcArjFJPtq79WGZA", "Дім": "UC1RFIiqw8xaYyVXq3zc6hPw", "ATR": "UC_FR3B7aW2Ke2acWi54PWTA",
  "Republika": "UCc282c_TN8xIba_Z6GaDnQw", "wPolsce24": "UCPiu4CZlknkTworskK79CPg", "Polsat News": "UCkNOjcTcgLaNL0-XNoe4gtw", "TVP Info": "UCzQZbOb86WvhOPoR7jgAfsA",
}
def live(item):
    name, cid = item
    r = get(f"https://www.youtube.com/channel/{cid}/live", headers=YT_H)
    b = text(r["body"])
    canon = (re.search(r'<link rel="canonical" href="https://www\.youtube\.com/watch\?v=([\w-]{11})"', b) or [None, ""])[1]
    is_live = '"isLiveNow":true' in b or '"isLive":true' in b
    title = (re.search(r'<meta name="title" content="([^"]*)"', b) or [None, ""])[1]
    oe = get(f"https://www.youtube.com/oembed?url=https://www.youtube.com/watch?v={canon}&format=json") if canon else {"status": 0, "body": b""}
    playable = (re.search(r'"playabilityStatus":\{"status":"(\w+)"', b) or [None, ""])[1]
    embed_ok = '"playableInEmbed":true' in b
    return name, {"channel": cid, "status": r["status"], "video": canon, "live": is_live, "title": title[:100], "oembed": oe["status"],
                  "playability": playable, "playableInEmbed": embed_ok}
with cf.ThreadPoolExecutor(8) as ex:
    res["youtube_live"] = dict(ex.map(live, CHANNELS.items()))

# TVP: ссылка на поток и его проверка (из США — проверка геоблокировки)
TVP = {"TVP 1": 399697, "TVP 2": 399698, "TVP INFO": 399699, "TVP 3 WARSZAWA": 399754, "TVP SERIALE": 957438, "TVP SPORT": 3606260,
       "TVP HISTORIA": 399703, "TVP ABC": 399704, "TVP KULTURA": 399700, "TVP ROZRYWKA": 399724, "TVP POLONIA": 399723, "TVP WORLD": 399731}
def tvp(item):
    name, pid = item
    r = get(f"https://vod.tvp.pl/api/products/{pid}/videos/playlist?platform=SMART_TV&videoType=LIVE")
    try:
        j = json.loads(r["body"])
        hls = j["sources"]["HLS"][0]["src"]
    except Exception:
        return name, {"api": r["status"], "body": text(r["body"])[:300]}
    s = stream_probe(name, hls)
    return name, {"api": r["status"], "drm": j.get("drm"), "keys": list(j.keys()), "hls_status": s["status"], "variants": s.get("variants"),
                  "segment": s.get("segment_status"), "bytes": s.get("segment_bytes"), "err": s.get("error", "")[:150]}
with cf.ThreadPoolExecutor(6) as ex:
    res["tvp"] = dict(ex.map(tvp, TVP.items()))
# Программа TVP: формат
r = get("https://stream.tvp.pl/api/tvp-stream/program-tv/index?station_code=INF")
try:
    items = json.loads(r["body"])["data"]
    res["tvp_epg"] = {"count": len(items), "first": [(i["title"], i["date_start"], i["date_end"]) for i in items[:5]], "last": [(i["title"], i["date_start"]) for i in items[-2:]]}
except Exception as e:
    res["tvp_epg"] = str(e)

# Puls 2: все варианты
m = get("https://edge01.cdn.emitel.pl/bpk-tv/Puls2_HD/hbbtv-hls/index.m3u8")
res["puls2_master"] = text(m["body"])[:1500]
res["puls2_alt"] = stream_probe("Puls 2 edge06", "https://edge06.cdn.emitel.pl/bpk-tv/Puls2_HD/hbbtv-hls/index.m3u8")

# Телепрограмма Украины и Польши
import gzip
def gz(body):
    try:
        return gzip.decompress(body).decode("utf-8", "replace")
    except Exception:
        return text(body)
for code in ("UA1", "PL1"):
    try:
        r = get(f"https://epgshare01.online/epgshare01/epg_ripper_{code}.xml.gz", limit=80_000_000)
        b = gz(r["body"])
        res[f"{code}_status"] = [r["status"], len(r["body"]), b[:300]]
        res[f"{code}_channels"] = re.findall(r'<channel id="([^"]+)"', b)
        starts = re.findall(r'<programme start="(\d{8})', b)
        res[f"{code}_range"] = [starts[0], starts[-1]] if starts else None
        m = re.search(r'<programme start="([^"]+)" stop="([^"]+)" channel="([^"]+)">\s*<title[^>]*>([^<]+)<', b)
        res[f"{code}_sample"] = m.groups() if m else None
    except Exception as e:
        res[f"{code}_error"] = repr(e)
json.dump(res, open(OUT, "w"), ensure_ascii=False, indent=1)
print("done")
