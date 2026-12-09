"""Anonymous usage stats for the «Пары» app (Yandex Cloud Functions + YDB serverless).

Entry points (one zip, three functions):
    index.ping    — HTTP: the app posts {"i": install id, "g": group id, "p": "ios"|"android", "v": version}
                    once a day. Stored as one row per (day, install) — repeats the same day are free.
    index.report  — coverage summary ({"mode": "daily"} -> daily +/- vs. the day before): returned as text (default; Max's PC sends it to Telegram —
                    api.telegram.org is unreachable from Yandex Cloud) or sent directly if TG_TOKEN is set.
    index.setup   — manual invoke once: creates the table.

Nothing personal is stored: the install id is a random UUID made by the app, not tied to a person,
the device or an advertising id. Rows expire after 400 days (TTL).

Env: YDB_ENDPOINT, YDB_DATABASE, PING_KEY (constant shared with the app — filters stray traffic,
not a secret), TG_TOKEN, TG_CHAT, TG_THREAD (optional topic) (report only), SITE (groups.json source).
"""
import base64
import datetime as dt
import html
import json
import os
import re
import urllib.request
from collections import Counter, defaultdict

import ydb
import ydb.iam

MSK = dt.timezone(dt.timedelta(hours=3))
_UUID = re.compile(r"^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
_PLATFORMS = {"ios", "android", "web"}   # web: сайт/PWA (sendBeacon, ключ в теле), с 09.12.2026
_pool = None


def _db() -> "ydb.QuerySessionPool":
    global _pool
    if _pool is None:
        driver = ydb.Driver(endpoint=os.environ["YDB_ENDPOINT"], database=os.environ["YDB_DATABASE"],
                            credentials=ydb.iam.MetadataUrlCredentials())
        driver.wait(fail_fast=True, timeout=5)
        _pool = ydb.QuerySessionPool(driver)
    return _pool


def _rows(query: str, params: dict | None = None) -> list:
    out = []
    for rs in _db().execute_with_retries(query, params or {}):
        out.extend(rs.rows)
    return out


def _today() -> dt.date:
    return dt.datetime.now(MSK).date()


def _resp(code: int, body: dict | None = None) -> dict:
    r = {"statusCode": code, "headers": {"Content-Type": "application/json"}}
    if body is not None:
        r["body"] = json.dumps(body, ensure_ascii=False)
    return r


# ---------------------------------------------------------------- setup

def setup(event, context):
    _db().execute_with_retries("""
        CREATE TABLE IF NOT EXISTS pings (
            day Date NOT NULL,
            install Utf8 NOT NULL,
            grp Int32,
            platform Utf8,
            ver Utf8,
            PRIMARY KEY (day, install)
        ) WITH (TTL = Interval("P400D") ON day);
    """)
    return _resp(200, {"ok": True})


# ---------------------------------------------------------------- ping

def _parse(event) -> dict | None:
    if (event.get("httpMethod") or "").upper() != "POST":
        return None
    headers = {k.lower(): v for k, v in (event.get("headers") or {}).items()}
    raw = event.get("body") or ""
    if event.get("isBase64Encoded"):
        raw = base64.b64decode(raw).decode("utf-8", "replace")
    if len(raw) > 512:
        return None
    try:
        b = json.loads(raw)
        if (headers.get("x-pary-key") or b.get("k")) != os.environ.get("PING_KEY"):   # сайт шлёт ключ в теле
            return None
        install, group, platform, version = str(b["i"]), int(b["g"]), str(b["p"]).lower(), str(b.get("v", ""))
    except (ValueError, KeyError, TypeError):
        return None
    if not _UUID.match(install) or platform not in _PLATFORMS or not 0 < group < 10_000_000 or len(version) > 16:
        return None
    return {"install": install.lower(), "grp": group, "platform": platform, "ver": version}


def ping(event, context):
    p = _parse(event)
    if p is None:
        return _resp(400)
    _db().execute_with_retries(
        """
        DECLARE $day AS Date; DECLARE $install AS Utf8; DECLARE $grp AS Int32;
        DECLARE $platform AS Utf8; DECLARE $ver AS Utf8;
        UPSERT INTO pings (day, install, grp, platform, ver) VALUES ($day, $install, $grp, $platform, $ver);
        """,
        {"$day": (_today(), ydb.PrimitiveType.Date), "$install": (p["install"], ydb.PrimitiveType.Utf8),
         "$grp": (p["grp"], ydb.PrimitiveType.Int32), "$platform": (p["platform"], ydb.PrimitiveType.Utf8),
         "$ver": (p["ver"], ydb.PrimitiveType.Utf8)},
    )
    return _resp(204)


# ---------------------------------------------------------------- report

def _distinct_since(since: dt.date) -> int:
    rows = _rows("DECLARE $d AS Date; SELECT COUNT(DISTINCT install) AS n FROM pings WHERE day >= $d;",
                 {"$d": (since, ydb.PrimitiveType.Date)})
    return int(rows[0].n) if rows else 0


def _groups_index() -> dict[int, dict]:
    site = os.environ.get("SITE", "https://ventusceleri.github.io/raspisanie/")
    with urllib.request.urlopen(site + "groups.json", timeout=10) as r:
        data = json.load(r)
    return {g["id"]: g for g in data.get("groups", [])}


def build_report() -> str:
    today = _today()
    d1, d7, d30 = today - dt.timedelta(days=1), today - dt.timedelta(days=7), today - dt.timedelta(days=30)

    dau = len(_rows("DECLARE $d AS Date; SELECT DISTINCT install FROM pings WHERE day = $d;",
                    {"$d": (d1, ydb.PrimitiveType.Date)}))
    wau, mau, total = _distinct_since(d7), _distinct_since(d30), _distinct_since(dt.date(2000, 1, 1))
    new = _rows("""DECLARE $d AS Date;
                   SELECT COUNT(*) AS n FROM (SELECT install, MIN(day) AS first FROM pings GROUP BY install)
                   WHERE first >= $d;""", {"$d": (d7, ydb.PrimitiveType.Date)})
    new = int(new[0].n) if new else 0

    # last group and platform of each install active in the last 7 days
    week = _rows("""DECLARE $d AS Date;
                    SELECT install, MAX_BY(grp, day) AS grp, MAX_BY(platform, day) AS platform
                    FROM pings WHERE day >= $d GROUP BY install;""", {"$d": (d7, ydb.PrimitiveType.Date)})
    platforms = Counter(r.platform for r in week)
    by_group = Counter(r.grp for r in week)

    groups = _groups_index()
    by_faculty, faculty_groups = Counter(), defaultdict(set)
    for gid, n in by_group.items():
        f = (groups.get(gid) or {}).get("f") or "Другое"
        by_faculty[f] += n
        faculty_groups[f].add(gid)
    faculty_total = Counter((g.get("f") or "Другое") for g in groups.values())

    pct = lambda a, b: f"{round(100 * a / b)}%" if b else "—"
    e = html.escape
    lines = [
        f"📊 <b>Пары РГУ — сводка на {today:%d.%m.%Y}</b>",
        "",
        f"Активные: вчера <b>{dau}</b> · 7 дней <b>{wau}</b> · 30 дней <b>{mau}</b>",
        f"Всего установок: <b>{total}</b> (новых за неделю +{new})",
        f"iOS {pct(platforms['ios'], wau)} · Android {pct(platforms['android'], wau)} · Сайт {pct(platforms['web'], wau)}",
        f"Охват групп за 7 дней: <b>{len(by_group)}</b> из {len(groups)} ({pct(len(by_group), len(groups))})",
    ]
    if by_faculty:
        lines += ["", "<b>По факультетам</b> (людей · групп с пользователями / всего групп):"]
        for f, n in by_faculty.most_common():
            lines.append(f"• {e(f)} — {n} · {len(faculty_groups[f])}/{faculty_total.get(f, 0)}")
    if by_group:
        lines += ["", "<b>Топ групп за 7 дней:</b>"]
        top = [f"{e((groups.get(g) or {}).get('code') or str(g))} — {n}" for g, n in by_group.most_common(15)]
        lines.append(", ".join(top))
    return "\n".join(lines)[:4000]


def build_daily() -> str:
    """Daily delta (Max, 09.12.2026: "сколько прибавилось, сколько убавилось").
    Window "за 7 дней" ends yesterday; vs. the same window a day earlier:
    + = active yesterday and not in the 7 days before (new installs or returned),
    - = last seen exactly 8 days ago (fell out of the window). WAU change = (+) - (-)."""
    y = _today() - dt.timedelta(days=1)
    rows = _rows("""DECLARE $a AS Date; DECLARE $b AS Date;
                    SELECT day, install, grp, platform FROM pings WHERE day >= $a AND day <= $b;""",
                 {"$a": (y - dt.timedelta(days=7), ydb.PrimitiveType.Date), "$b": (y, ydb.PrimitiveType.Date)})
    by_day = defaultdict(set)
    grp_of, plat_of = {}, {}
    for r in sorted(rows, key=lambda r: r.day):
        d = r.day if isinstance(r.day, dt.date) else dt.date(1970, 1, 1) + dt.timedelta(days=int(r.day))
        by_day[d].add(r.install)
        grp_of[(d, r.install)] = r.grp
        plat_of[r.install] = r.platform
    days = lambda a, b: set().union(*(by_day[y - dt.timedelta(days=k)] for k in range(a, b + 1)))
    w1, w0 = days(0, 6), days(1, 7)                         # window ending yesterday / the day before
    plus, minus = by_day[y] - days(1, 7), by_day[y - dt.timedelta(days=7)] - w1
    new = {r.install for r in _rows("""DECLARE $d AS Date;
                    SELECT install FROM (SELECT install, MIN(day) AS first FROM pings GROUP BY install)
                    WHERE first >= $d;""", {"$d": (y, ydb.PrimitiveType.Date)})} & by_day[y]
    total = _distinct_since(dt.date(2000, 1, 1))
    groups = _groups_index()

    def grps(ks):                                           # group of each install = its latest ping in the window
        last = {}
        for k in sorted(ks, reverse=True):
            d = y - dt.timedelta(days=k)
            for i in by_day[d]:
                last[i] = grp_of[(d, i)]
        return set(last.values())
    g1, g0 = grps(range(0, 7)), grps(range(1, 8))
    code = lambda g: html.escape((groups.get(g) or {}).get("code") or str(g))
    sign = lambda n: f"+{n}" if n > 0 else ("±0" if n == 0 else f"−{-n}")
    dau1, dau0 = len(by_day[y]), len(by_day[y - dt.timedelta(days=1)])
    np_ = Counter(plat_of.get(i) for i in new)
    pw = Counter(plat_of.get(i) for i in w1)
    wd = ["пн", "вт", "ср", "чт", "пт", "сб", "вс"][y.weekday()]
    lines = [
        f"📈 <b>Пары — за {y:%d.%m} ({wd})</b>",
        "",
        f"Открывали вчера: <b>{dau1}</b> ({sign(dau1 - dau0)} к позавчера)",
        f"Активные за 7 дней: <b>{len(w1)}</b> ({sign(len(w1) - len(w0))})",
        f"  ▲ прибавилось <b>{len(plus)}</b>: новых {len(new)}, вернулись {len(plus) - len(new)}",
        f"  ▼ убавилось <b>{len(minus)}</b>: не заходили 7 дней",
        f"Всего установок: <b>{total}</b> (+{len(new)})"
        + (f" · новые: iOS {np_['ios']}, Android {np_['android']}, сайт {np_['web']}" if new else ""),
        f"Платформы за 7 дней: iOS {pw['ios']} · Android {pw['android']} · сайт {pw['web']}",
        f"Группы за 7 дней: <b>{len(g1)}</b> из {len(groups)} ({sign(len(g1) - len(g0))})",
    ]
    if g1 - g0:
        lines.append("  ▲ " + ", ".join(sorted(code(g) for g in g1 - g0))[:600])
    if g0 - g1:
        lines.append("  ▼ " + ", ".join(sorted(code(g) for g in g0 - g1))[:600])
    return "\n".join(lines)[:4000]


def _telegram(text: str) -> None:
    payload = {"chat_id": os.environ["TG_CHAT"], "text": text, "parse_mode": "HTML",
               "disable_web_page_preview": True}
    thread = os.environ.get("TG_THREAD", "").strip()
    if thread:
        payload["message_thread_id"] = int(thread)  # topic in the bot's private chat
    body = json.dumps(payload).encode()
    req = urllib.request.Request(f"https://api.telegram.org/bot{os.environ['TG_TOKEN']}/sendMessage", data=body,
                                 headers={"Content-Type": "application/json"})
    urllib.request.urlopen(req, timeout=10).read()


def report(event, context):
    """Without TG_TOKEN the summary is returned as {"text": ...}: Telegram is not reachable from
    Yandex Cloud, so Max's PC invokes this weekly and sends the text through the edu bot."""
    mode = (event or {}).get("mode") or ((event or {}).get("queryStringParameters") or {}).get("mode")
    text = build_daily() if mode == "daily" else build_report()
    if not os.environ.get("TG_TOKEN"):
        return _resp(200, {"text": text})
    _telegram(text)
    return _resp(200, {"sent": True, "chars": len(text)})
