#!/usr/bin/env python3
"""APK 出厂自检：只用标准库，CI 和本地都能跑。

    python3 tools/check_apk.py out/apk-builder-studio-1.7-debug.apk

查四件事：
1. 末 22 字节是 EOCD 签名 —— 防止上传/拼接把包尾弄坏（之前踩过「下回来装不上」）；
2. zip 能打开，且 AndroidManifest.xml / classes.dex / resources.arsc 都在；
3. APK 里的 lib/arm64-v8a/*.so 每个 DT_NEEDED 都能被解析到
   （系统库 / 同目录同名文件 / $PREFIX/lib 里 exec-map 建立的软链），
   换过 git / 加过依赖库之后，这一步能拦住「少带一个 .so、装上去直接闪退」；
4. 有 libgit.so 就必须有 libgit_remote_http.so（https 靠它，缺了只能走 git://）。
"""

import io
import json
import os
import struct
import sys
import zipfile

EOCD = b"PK\x05\x06"
REQUIRED = ("AndroidManifest.xml", "classes.dex", "resources.arsc")

# Android 系统自带、不用我们打包的库
SYSTEM_LIBS = {
    "libc.so", "libm.so", "libdl.so", "liblog.so", "libandroid.so",
    "libstdc++.so.6", "libunwind.so", "libGLESv2.so", "libEGL.so",
    "libOpenSLES.so", "libmediandk.so", "libjnigraphics.so",
}

LIB_DIR = "lib/arm64-v8a/"


def elf_needed(blob):
    """返回 ELF64 小端二进制的 DT_NEEDED 列表；不是 ELF 就返回 None。"""
    if blob[:4] != b"\x7fELF":
        return None
    if blob[4] != 2 or blob[5] != 1:
        raise ValueError("只支持 ELF64 little-endian")
    e_shoff = struct.unpack_from("<Q", blob, 0x28)[0]
    e_shentsize, e_shnum = struct.unpack_from("<HH", blob, 0x3A)
    secs = []
    for i in range(e_shnum):
        o = e_shoff + i * e_shentsize
        _, sh_type, _, _, sh_off, sh_size, sh_link, _, _, _ = struct.unpack_from(
            "<IIQQQQIIQQ", blob, o)
        secs.append((sh_type, sh_off, sh_size, sh_link))
    dyn = next((s for s in secs if s[0] == 6), None)  # SHT_DYNAMIC
    if dyn is None:
        return []
    _, d_off, d_size, d_link = dyn
    _, st_off, st_size, _ = secs[d_link]
    strtab = blob[st_off:st_off + st_size]
    out = []
    for i in range(0, d_size, 16):
        tag, val = struct.unpack_from("<qQ", blob, d_off + i)
        if tag == 0:
            break
        if tag == 1:  # DT_NEEDED
            end = strtab.find(b"\0", val)
            out.append(strtab[val:end].decode("utf-8", "replace"))
    return out


def exec_map_from_apk(z):
    """从 assets/termux.zip 里读 exec-map.json → {rel: lib}；没有就返回 {}。"""
    try:
        blob = z.read("assets/termux.zip")
    except KeyError:
        return {}
    with zipfile.ZipFile(io.BytesIO(blob)) as tz:
        try:
            raw = tz.read("exec-map.json")
        except KeyError:
            return {}
    return json.loads(raw.decode("utf-8")).get("exec", {})


def check_native_libs(z, names):
    """校验每个 .so 的 DT_NEEDED 都有落点，返回 (问题列表, 检查了多少个)。"""
    problems = []
    if LIB_DIR + "libgit.so" in names and LIB_DIR + "libgit_remote_http.so" not in names:
        problems.append("有 libgit.so 但没有 libgit_remote_http.so，git 走 https 会失败")

    provided = set()
    for n in names:
        if n.startswith(LIB_DIR) and n.endswith(".so"):
            provided.add(n[len(LIB_DIR):])
    # $PREFIX/lib/* 这些软链也算落点（libz.so.1 → libz_so_1.so 这种）
    # 注意：软链目标必须真的在包里，否则等于没提供
    for rel, target in exec_map_from_apk(z).items():
        if rel.startswith("lib/") and (LIB_DIR + target) in names:
            provided.add(rel[len("lib/"):])
        elif rel.startswith("lib/"):
            problems.append("exec-map 把 %s 指到 %s，但 APK 里没有这个文件" % (rel, target))

    checked = 0
    for n in sorted(names):
        if not (n.startswith(LIB_DIR) and n.endswith(".so")):
            continue
        blob = z.read(n)
        need = elf_needed(blob)
        if need is None:
            problems.append("%s 不是 ELF" % n)
            continue
        checked += 1
        for dep in need:
            if dep in provided or dep in SYSTEM_LIBS:
                continue
            problems.append("%s 需要 %s，但 APK 里没有（也没有 exec-map 软链）"
                            % (n[len(LIB_DIR):], dep))
    return problems, checked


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
        problems, checked = check_native_libs(z, names)

    if problems:
        print("原生库依赖有问题：")
        for p in problems:
            print("  - " + p)
        sys.exit(1)

    print("APK ok: %.1f MB, %d 个条目, manifest/dex/arsc 齐全, %d 个 .so 依赖闭合"
          % (size / 1048576.0, len(names), checked))


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit("用法: python3 tools/check_apk.py <apk>")
    main(sys.argv[1])
