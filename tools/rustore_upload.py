"""Загрузка pary.apk в RuStore: токен по ключу API → черновик версии → APK → отправка на модерацию.
Секреты: RUSTORE_KEY_ID, RUSTORE_PRIVATE_KEY (base64 PKCS8, как выдаёт консоль RuStore).
Запуск: python tools/rustore_upload.py pary.apk "Что нового"   (--no-commit — только черновик)."""
import base64, json, os, subprocess, sys, tempfile, time, urllib.request, urllib.error, uuid
from datetime import datetime, timezone

PKG = "ru.ventusceleri.pary"
API = "https://public-api.rustore.ru"


def call(method, path, token=None, body=None, raw=None, ctype="application/json"):
    data = raw if raw is not None else (json.dumps(body).encode() if body is not None else None)
    req = urllib.request.Request(API + path, data=data, method=method)
    if data is not None:
        req.add_header("Content-Type", ctype)
    if token:
        req.add_header("Public-Token", token)
    try:
        with urllib.request.urlopen(req, timeout=300) as r:
            out = json.loads(r.read() or b"{}")
    except urllib.error.HTTPError as e:
        raise SystemExit(f"{method} {path} → HTTP {e.code}: {e.read().decode()[:800]}")
    if out.get("code") not in (None, "OK"):
        raise SystemExit(f"{method} {path} → {out}")
    return out.get("body")


def token():
    key_id = os.environ["RUSTORE_KEY_ID"].strip().rstrip(".")
    key_b64 = "".join(os.environ["RUSTORE_PRIVATE_KEY"].split())
    ts = datetime.now(timezone.utc).astimezone().isoformat(timespec="milliseconds")
    with tempfile.TemporaryDirectory() as d:
        pem = os.path.join(d, "k.pem")
        with open(pem, "w") as f:
            f.write("-----BEGIN PRIVATE KEY-----\n")
            f.write("\n".join(key_b64[i:i + 64] for i in range(0, len(key_b64), 64)))
            f.write("\n-----END PRIVATE KEY-----\n")
        sig = subprocess.run(["openssl", "dgst", "-sha512", "-sign", pem], input=(key_id + ts).encode(),
                             capture_output=True, check=True).stdout
    body = call("POST", "/public/auth", body={"keyId": key_id, "timestamp": ts,
                                               "signature": base64.b64encode(sig).decode()})
    return body["jwe"]


def multipart(path):
    b = uuid.uuid4().hex
    with open(path, "rb") as f:
        content = f.read()
    head = (f'--{b}\r\nContent-Disposition: form-data; name="file"; filename="{os.path.basename(path)}"\r\n'
            f"Content-Type: application/vnd.android.package-archive\r\n\r\n").encode()
    return head + content + f"\r\n--{b}--\r\n".encode(), f"multipart/form-data; boundary={b}"


def main():
    apk = sys.argv[1]
    whats_new = sys.argv[2] if len(sys.argv) > 2 and sys.argv[2] else "Исправления и улучшения."
    commit = "--no-commit" not in sys.argv
    t = token()
    print("токен получен")
    vid = call("POST", f"/public/v1/application/{PKG}/version", t,
               body={"whatsNew": whats_new[:5000], "publishType": "INSTANTLY"})
    print("черновик версии:", vid)
    raw, ctype = multipart(apk)
    call("POST", f"/public/v1/application/{PKG}/version/{vid}/apk?isMainApk=true&servicesType=Unknown", t,
         raw=raw, ctype=ctype)
    print("APK загружен")
    if commit:
        call("POST", f"/public/v1/application/{PKG}/version/{vid}/commit", t)
        print("отправлено на модерацию")


if __name__ == "__main__":
    main()
