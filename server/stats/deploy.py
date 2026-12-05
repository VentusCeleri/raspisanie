"""Deploy the stats functions to Yandex Cloud with the yc CLI (run on Max's PC after `yc init`).

    python deploy.py            — roles, three functions (new versions), public ping

No secrets go to the cloud: the weekly summary is fetched and sent to Telegram by the PC
(C:\\claude-daily\\pary_stats.ps1, task "Pary Stats Weekly").
"""
from __future__ import annotations

import json
import os
import shutil
import subprocess
import tempfile
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
YC = shutil.which("yc") or os.path.expandvars(r"%USERPROFILE%\yandex-cloud\bin\yc.exe")
DB_NAME = "pary-stats"
SA_NAME = "pary-stats-sa"
PING_KEY = "pary-stats-v1"
RUNTIME = "python312"
FUNCS = {  # name -> (entrypoint, memory, timeout)
    "pary-ping": ("index.ping", "128m", "5s"),
    "pary-report": ("index.report", "256m", "30s"),
    "pary-setup": ("index.setup", "128m", "30s"),
}
TRIGGER = "pary-report-weekly"


def yc(*args: str, parse: bool = True):
    out = subprocess.run([YC, *args, *(["--format", "json"] if parse else [])],
                         capture_output=True, text=True, encoding="utf-8")
    if out.returncode != 0:
        raise SystemExit(f"yc {' '.join(args[:3])}: {out.stderr.strip()[:400]}")
    return json.loads(out.stdout) if parse and out.stdout.strip() else out.stdout



def package() -> str:
    path = os.path.join(tempfile.mkdtemp(), "stats.zip")
    with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as z:
        for f in ("index.py", "requirements.txt"):
            z.write(os.path.join(HERE, f), f)
    return path


def main() -> None:
    cfg = yc("config", "list", parse=False)
    folder = next(l.split(":", 1)[1].strip() for l in cfg.splitlines() if l.startswith("folder-id:"))
    db = yc("ydb", "database", "get", DB_NAME)
    sa = next(s for s in yc("iam", "service-account", "list") if s["name"] == SA_NAME)
    for role in ("ydb.editor", "functions.functionInvoker"):
        yc("resource-manager", "folder", "add-access-binding", folder, "--role", role,
           "--service-account-id", sa["id"], parse=False)
    print("roles ok")

    env = {
        "YDB_ENDPOINT": db["endpoint"].split("/?")[0],
        "YDB_DATABASE": db["endpoint"].split("database=")[1],
        "PING_KEY": PING_KEY,
    }

    existing = {f["name"]: f for f in yc("serverless", "function", "list")}
    zip_path = package()
    for name, (entry, mem, timeout) in FUNCS.items():
        if name not in existing:
            existing[name] = yc("serverless", "function", "create", "--name", name)
        yc("serverless", "function", "version", "create", "--function-name", name, "--runtime", RUNTIME,
           "--entrypoint", entry, "--memory", mem, "--execution-timeout", timeout,
           "--service-account-id", sa["id"], "--source-path", zip_path,
           "--environment", ",".join(f"{k}={v}" for k, v in env.items()), parse=False)
        print(f"{name}: version deployed")
    yc("serverless", "function", "allow-unauthenticated-invoke", "pary-ping", parse=False)
    print("ping url:", existing["pary-ping"]["http_invoke_url"])

    # Weekly send runs on the PC (C:\claude-daily\pary_stats.ps1, task "Pary Stats Weekly"):
    # a cloud timer would have no way to reach Telegram.
    if TRIGGER in {t["name"] for t in yc("serverless", "trigger", "list")}:
        yc("serverless", "trigger", "delete", TRIGGER, parse=False)
        print("old cloud trigger removed")


if __name__ == "__main__":
    main()
