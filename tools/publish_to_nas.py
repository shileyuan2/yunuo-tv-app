"""把 1.9.10 的 APK 发到 NAS apphub（8090）：上传 APK + 写 latest.json。"""
import hashlib
import json
import os
import posixpath
import sys
import time

import paramiko

HOST = os.environ["FN_HOST"]
USER = os.environ["FN_USER"]
PASS = os.environ["FN_PASS"]

APK_LOCAL = r"C:\AndroidDev\yono\app\build\outputs\apk\release\app-release.apk"
REMOTE_DIR = "/vol1/apphub/yunuo"
VERSION_NAME = "1.9.12"
VERSION_CODE = 179
APK_NAME = "yunuo-v1.9.12.apk"
NOTES = (
    "门铃提示改版：横幅缩到右上角小卡片，字号收紧、加了铃铛图标和淡入淡出，"
    "不再占大半个屏幕；播报音换成简短版。"
)


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def main():
    size = os.path.getsize(APK_LOCAL)
    digest = sha256(APK_LOCAL)

    transport = paramiko.Transport((HOST, 22))
    transport.connect(username=USER, password=PASS)
    sftp = paramiko.SFTPClient.from_transport(transport)

    remote_apk = posixpath.join(REMOTE_DIR, APK_NAME)
    sftp.put(APK_LOCAL, remote_apk)
    print("uploaded %s (%d bytes)" % (remote_apk, size))

    manifest = {
        "appName": "yunuo",
        "versionName": VERSION_NAME,
        "versionCode": VERSION_CODE,
        "url": "http://2kh4790031.wicp.vip:8090/yunuo/" + APK_NAME,
        "size": size,
        "sha256": digest,
        "notes": NOTES,
        "releaseAt": time.strftime("%Y-%m-%d %H:%M:%S"),
    }
    text = json.dumps(manifest, ensure_ascii=False, indent=2)
    with sftp.open(posixpath.join(REMOTE_DIR, "latest.json"), "w") as f:
        f.write(text)
    print(text)

    sftp.close()
    transport.close()
    return 0


if __name__ == "__main__":
    sys.exit(main())
