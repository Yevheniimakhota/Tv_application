"""
Телепрограмма для вкладки «ТВ».

Скрипт запускается на GitHub два раза в день (.github/workflows/epg.yml):
  1. читает список каналов из config/tv.json;
  2. скачивает телепрограмму epgshare01 (Польша, Украина) и берёт из неё каналы по полю epgId;
  3. для каналов TVP, которых там нет, спрашивает программу у самого TVP;
  4. сохраняет компактный epg.json (передачи на ближайшие полтора дня) и отчёт report.txt.
Результат публикуется в ветку epg, откуда его скачивает телевизор.

Запуск вручную:  python3 epg/build_epg.py config/tv.json out
Нужен только Python 3, без дополнительных библиотек.
"""
import gzip
import json
import os
import sys
import tempfile
import time
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET
from datetime import datetime, timezone

# Файлы телепрограммы epgshare01 (https://epgshare01.online). Добавьте сюда страну, если нужно.
EPG_FILES = [
    "https://epgshare01.online/epgshare01/epg_ripper_PL1.xml.gz",
    "https://epgshare01.online/epgshare01/epg_ripper_UA1.xml.gz",
]
# Номер эфира TVP (поле product в tv.json) -> код станции в программе TVP
TVP_STATIONS = {
    399697: "T1D", 399698: "T2D", 399699: "INF", 399700: "T5D", 399703: "TKH", 399704: "ABC",
    3606260: "KSP", 399731: "PIE", 399723: "T4D", 399724: "TRO", 399721: "DOK", 399754: "XAA",
}
TVP_EPG = "https://stream.tvp.pl/api/tvp-stream/program-tv/index?station_code={code}"
# Какой отрезок времени сохранять (часы от текущего момента)
HOURS_BEFORE = 3
HOURS_AFTER = 36
UA = "Mozilla/5.0 (X11; Linux x86_64) TorrKino-EPG"


def download(url, path=None, timeout=120):
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        if path is None:
            return r.read()
        with open(path, "wb") as f:
            while chunk := r.read(1 << 20):
                f.write(chunk)
    return None


def xmltv_time(s):
    """«20261209060000 +0100» -> секунды UTC."""
    s = s.strip()
    fmt = "%Y%m%d%H%M%S %z" if " " in s else "%Y%m%d%H%M%S"
    dt = datetime.strptime(s, fmt)
    return int(dt.timestamp())


def read_xmltv(path, wanted, start, end, out):
    """Передачи нужных каналов из файла XMLTV (.xml.gz), без загрузки всего файла в память."""
    opener = gzip.open if path.endswith(".gz") else open
    with opener(path, "rb") as f:
        for _, el in ET.iterparse(f, events=("end",)):
            if el.tag != "programme":
                if el.tag == "channel":
                    el.clear()
                continue
            ch = el.get("channel")
            ids = wanted.get(ch)
            if ids:
                try:
                    s, e = xmltv_time(el.get("start")), xmltv_time(el.get("stop"))
                except (TypeError, ValueError):
                    s = e = 0
                title = (el.findtext("title") or "").strip()
                if title and e > s and e > start and s < end:
                    for cid in ids:
                        out.setdefault(cid, []).append([s, e, title])
            el.clear()


def tvp_programme(code, start, end):
    data = json.loads(download(TVP_EPG.format(code=code), timeout=30))
    items = []
    for p in data.get("data") or []:
        s, e = int(p["date_start"]) // 1000, int(p["date_end"]) // 1000
        title = (p.get("title") or "").strip()
        if title and e > s and e > start and s < end:
            items.append([s, e, title])
    return items


def check_source(src):
    """Короткая проверка прямой ссылки (сервер GitHub в США: каналы «только для Польши» здесь не откроются)."""
    url = src.get("url")
    if not url:
        return "-"
    try:
        req = urllib.request.Request(url, headers={"User-Agent": UA})
        with urllib.request.urlopen(req, timeout=20) as r:
            return str(r.status)
    except urllib.error.HTTPError as e:
        return str(e.code)
    except Exception as e:  # noqa: BLE001 — для отчёта годится любая ошибка
        return type(e).__name__


def main():
    config_path, out_dir = sys.argv[1], sys.argv[2]
    os.makedirs(out_dir, exist_ok=True)
    with open(config_path, encoding="utf-8") as f:
        cfg = json.load(f)
    channels = [ch for g in cfg.get("groups", []) for ch in g.get("channels", []) if ch.get("enabled", True)]

    now = int(time.time())
    start, end = now - HOURS_BEFORE * 3600, now + HOURS_AFTER * 3600
    wanted = {}
    for ch in channels:
        if ch.get("epgId"):
            wanted.setdefault(ch["epgId"], []).append(ch["id"])

    result, log = {}, []
    with tempfile.TemporaryDirectory() as tmp:
        for url in EPG_FILES:
            path = os.path.join(tmp, os.path.basename(url))
            try:
                download(url, path, timeout=300)
                read_xmltv(path, wanted, start, end, result)
                log.append(f"ok    {url}")
            except Exception as e:  # noqa: BLE001
                log.append(f"ERROR {url}: {e}")

    # Программа TVP — для каналов TVP, которых не оказалось в epgshare01
    for ch in channels:
        if result.get(ch["id"]):
            continue
        product = next((s.get("product") for s in ch.get("sources", []) if s.get("type") == "tvp"), None)
        code = TVP_STATIONS.get(product)
        if code:
            try:
                items = tvp_programme(code, start, end)
                if items:
                    result[ch["id"]] = items
            except Exception as e:  # noqa: BLE001
                log.append(f"ERROR TVP {code}: {e}")

    # Убрать повторы и наложения: передачи по порядку, каждая заканчивается не позже начала следующей
    for cid, items in result.items():
        items.sort()
        clean = []
        for s, e, t in items:
            if clean and s < clean[-1][1]:
                if s == clean[-1][0]:
                    continue
                clean[-1][1] = s
            clean.append([s, e, t])
        result[cid] = clean

    with open(os.path.join(out_dir, "epg.json"), "w", encoding="utf-8") as f:
        json.dump({"generated": now, "channels": result}, f, ensure_ascii=False, separators=(",", ":"))

    lines = [f"Телепрограмма собрана {datetime.fromtimestamp(now, timezone.utc):%Y-%m-%d %H:%M} UTC", ""] + log + [""]
    lines.append("Канал                 передач  источники (код ответа; из США)")
    for ch in channels:
        checks = ", ".join(f"{s['type']}:{check_source(s)}" if s.get("url") else s["type"] for s in ch.get("sources", []))
        lines.append(f"{ch['id']:<22}{len(result.get(ch['id'], [])):>7}  {checks}")
    with open(os.path.join(out_dir, "report.txt"), "w", encoding="utf-8") as f:
        f.write("\n".join(lines) + "\n")
    print("\n".join(lines))


if __name__ == "__main__":
    main()
