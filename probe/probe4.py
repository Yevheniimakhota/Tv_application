"""Раунд 4: id эфира YouTube и его название через oEmbed (разрешено ли встраивание)."""
import json, re, sys, concurrent.futures as cf
sys.path.insert(0, "probe")
from probe import get, text
_src = open('probe/probe3.py', encoding='utf-8').read()
exec(_src[_src.index('YT_H ='):_src.index('def live')])
OUT = sys.argv[1]
res = {}
def one(item):
    name, cid = item
    r = get(f"https://www.youtube.com/channel/{cid}/live", headers=YT_H)
    b = text(r["body"])
    ids = []
    for pat in (r'<link rel="canonical" href="https://www\.youtube\.com/watch\?v=([\w-]{11})"', r'"videoDetails":\{"videoId":"([\w-]{11})"',
                r'"videoId":"([\w-]{11})"', r'<meta itemprop="identifier" content="([\w-]{11})"'):
        m = re.search(pat, b)
        ids.append(m.group(1) if m else "")
    vid = next((i for i in ids if i), "")
    oe = get(f"https://www.youtube.com/oembed?url=https://www.youtube.com/watch?v={vid}&format=json") if vid else {"status": 0, "body": b""}
    try:
        j = json.loads(oe["body"]); title = j.get("title"); author = j.get("author_name")
    except Exception:
        title = author = None
    emb = get(f"https://www.youtube.com/embed/live_stream?channel={cid}")
    eb = text(emb["body"])
    return name, {"ids": ids, "oembed": oe["status"], "title": title, "author": author, "live_dur": '"isLiveContent":true' in b,
                  "embed_status": emb["status"], "embed_vid": (re.search(r'"video_id":"([\w-]{11})"', eb) or re.search(r'"videoId":"([\w-]{11})"', eb) or [None, ""])[1],
                  "embed_err": (re.search(r'"errorCode":"?(\w+)', eb) or [None, ""])[1]}
with cf.ThreadPoolExecutor(8) as ex:
    res["yt"] = dict(ex.map(one, CHANNELS.items()))
json.dump(res, open(OUT, "w"), ensure_ascii=False, indent=1)
print("done")
