#!/usr/bin/env python3
"""APK 出厂自检：只用标准库，CI 和本地都能跑。

    python3 tools/check_apk.py out/apk-builder-studio-1.6-debug.apk

查三件事：
1. 末 22 字节是 EOCD 签名 —— 防止上传/拼接把包尾弄坏（之前踩过「下回来装不上」）；
2. zip 能打开，且 AndroidManifest.xml / classes.dex / resources.arsc 都在；
3. 顺带把包大小和条目数打出来，方便对比两次构建。
"""

import os
import sys
import zipfile

EOCD = b"PK\x05\x06"
REQUIRED = ("AndroidManifest.xml", "classes.dex", "resources.arsc")


def main(path):
    size = os.path.getsize(path)
    with open(path, "rb") as f:
        head = f.read(4)
        f.seek(-22, os.SEEK_END)
        tail = f.read(4)

    if head != b"PK\x03\x04":
        sys.exit("APK 开头不是 zip local header：%r" % head)
    if tail != EOCD:
        sys.exit("APK 末尾 22 字节不是 EOCD（%r），可能被截断或尾部有垃圾" % tail)

    with zipfile.ZipFile(path) as z:
        names = set(z.namelist())
    missing = [n for n in REQUIRED if n not in names]
    if missing:
        sys.exit("APK 缺关键条目：%s" % ", ".join(missing))

    print("APK ok: %.1f MB, %d 个条目, manifest/dex/arsc 齐全" % (size / 1048576.0, len(names)))


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit("用法: python3 tools/check_apk.py <apk>")
    main(sys.argv[1])
