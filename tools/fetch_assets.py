#!/usr/bin/env python3
"""生成 app/src/main/assets 下那 8 个体积很大的资产包。

仓库里只放源码，这些包一律在构建时从上游重新生成：

  termux.zip        Termux 用户态里真正需要的那点东西：terminfo 库、CA 证书、
                    以及告诉 Bootstrap 哪个可执行文件对应哪个 lib*.so 的 exec-map
  jdk.zip           Termux 的 openjdk-17（aarch64 / bionic），剥掉 jmods/man/include
  sdk.zip           platforms/android-35 骨架 + build-tools 占位（真正的 aapt2/d8
                    在 Termux 用户态里，占位只为让 AGP 的版本检查过得去）
  gradle.part1.zip  Gradle 8.11.1 发行版，按体积切成两卷（单文件太大不好处理）
  gradle.part2.zip
  m2agp.part1.zip   离线 Maven 仓库：AGP 8.7.2 及其传递依赖
  m2agp.part2.zip
  m2.zip            androidx 那一坨

用法：
    python3 tools/fetch_assets.py              # 全量
    python3 tools/fetch_assets.py --only jdk   # 只做某一个
    python3 tools/fetch_assets.py --list       # 看有哪些

环境变量：
    ANDROID_SDK_ROOT / ANDROID_HOME   sdk.zip 的来源，缺省时按常见路径找
    TERMINFO_DIR                      terminfo 库位置，默认 /usr/share/terminfo
    CA_BUNDLE                         CA 证书，默认 /etc/ssl/certs/ca-certificates.crt
"""

import argparse
import io
import json
import lzma
import os
import shutil
import subprocess
import sys
import tarfile
import tempfile
import time
import urllib.request
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ASSETS = os.path.join(ROOT, "app", "src", "main", "assets")
HELPERS = os.path.join(ROOT, "tools", "assets")

GRADLE_VERSION = "8.11.1"
GRADLE_URL = (
    "https://services.gradle.org/distributions/gradle-%s-bin.zip" % GRADLE_VERSION
)
TERMUX_REPO = "https://packages-cf.termux.dev/apt/termux-main/pool/main"
TERMUX_JDK_DIR = "o/openjdk-17"
SDK_PLATFORM = "android-35"
SDK_BUILD_TOOLS = "34.0.0"

# platforms/android-35 里需要带上的 7 个文件（其余 data/、skins/、templates/ 用不到）
PLATFORM_FILES = [
    "android.jar",
    "build.prop",
    "package.xml",
    "sdk.properties",
    "source.properties",
    "core-for-system-modules.jar",
    "framework.aidl",
]

# 老式 SDK 才有，新 SDK 已经不带；AGP 只在读 sdk.ant.templates.revision 时用到
SDK_PROPERTIES = (
    "# SDK properties\n"
    "# This file is copied in the root folder of each platform component.\n"
    "# If it used by various tools to figure out what the platform can do.\n"
    "sdk.ant.templates.revision=1\n"
    "sdk.skin.default=WVGA800\n"
)

# build-tools 里这三个是真内容，其余全是 0 字节占位
# lib/apksigner.jar 也是真的：构建后 APK 优化器改完条目要重新签名，用户态 JDK 跑这个纯 Java 的 CLI。
BUILD_TOOLS_REAL = {"core-lambda-stubs.jar", "package.xml", "source.properties", "apksigner.jar"}

JDK_STRIP = ("jmods/", "man/", "include/", "demo/", "sample/")


def log(msg):
    print(msg, flush=True)


def fetch(url, dest, min_size=0, retries=3):
    """带重试的下载；已存在且大小对得上就跳过。"""
    if os.path.exists(dest) and os.path.getsize(dest) >= min_size > 0:
        log("  已存在，跳过下载：%s（%.1f MB）" % (os.path.basename(dest), os.path.getsize(dest) / 1048576))
        return dest
    last = None
    for attempt in range(1, retries + 1):
        try:
            log("  下载 %s（第 %d 次）" % (url, attempt))
            req = urllib.request.Request(url, headers={"User-Agent": "apk-builder-studio-ci"})
            tmp = dest + ".part"
            with urllib.request.urlopen(req, timeout=120) as r, open(tmp, "wb") as f:
                total = int(r.headers.get("Content-Length") or 0)
                got = 0
                while True:
                    chunk = r.read(1 << 20)
                    if not chunk:
                        break
                    f.write(chunk)
                    got += len(chunk)
                    if total and got % (8 << 20) < (1 << 20):
                        log("    %5.1f / %5.1f MB" % (got / 1048576, total / 1048576))
            os.replace(tmp, dest)
            if min_size and os.path.getsize(dest) < min_size:
                raise IOError("下载不完整：%d 字节" % os.path.getsize(dest))
            return dest
        except Exception as e:  # noqa: BLE001
            last = e
            log("  失败：%s" % e)
    raise SystemExit("下载失败：%s（%s）" % (url, last))


def zip_store(out_path, items):
    """items: [(arcname, bytes)]。一律 deflate —— JDK 的 lib/modules 能压掉三分之二，
    不压的话 APK 会大出近 100 MB。"""
    os.makedirs(os.path.dirname(out_path), exist_ok=True)
    tmp = out_path + ".tmp"
    with zipfile.ZipFile(tmp, "w", zipfile.ZIP_DEFLATED, compresslevel=6) as z:
        for name, data in items:
            zi = zipfile.ZipInfo(name, date_time=(2026, 1, 1, 0, 0, 0))
            zi.external_attr = (0o644 & 0xFFFF) << 16
            zi.compress_type = zipfile.ZIP_DEFLATED
            z.writestr(zi, data)
    os.replace(tmp, out_path)
    log("  写出 %s（%.1f MB，%d 个条目）" % (os.path.basename(out_path), os.path.getsize(out_path) / 1048576, len(items)))


def read_helper(name):
    with open(os.path.join(HELPERS, name), "r", encoding="utf-8") as f:
        return [l.strip() for l in f if l.strip()]


# ---------------------------------------------------------------- termux.zip


def build_termux():
    log("[termux.zip] terminfo + CA 证书 + exec-map")
    terminfo_dir = os.environ.get("TERMINFO_DIR", "/usr/share/terminfo")
    ca_bundle = os.environ.get("CA_BUNDLE", "/etc/ssl/certs/ca-certificates.crt")

    items = []
    wanted = read_helper("terminfo-list.txt")
    missing = []
    for arc in wanted:
        rel = arc[len("usr/share/terminfo/"):]
        path = os.path.join(terminfo_dir, rel)
        if os.path.exists(path):
            with open(path, "rb") as f:
                items.append((arc, f.read()))
        else:
            missing.append(rel)
    if missing:
        log("  ! 缺 %d 个 terminfo 条目（不影响启动，只是个别终端类型认不出来）：%s"
            % (len(missing), ", ".join(missing[:6]) + ("..." if len(missing) > 6 else "")))
    if not any(n.endswith("/xterm-256color") for n, _ in items):
        raise SystemExit("terminfo 里没有 xterm-256color，装一下 ncurses-term 再来")

    if os.path.exists(ca_bundle):
        with open(ca_bundle, "rb") as f:
            items.append(("usr/etc/cert.pem", f.read()))
    else:
        raise SystemExit("找不到 CA 证书：%s" % ca_bundle)

    with open(os.path.join(HELPERS, "exec-map.json"), "rb") as f:
        items.append(("exec-map.json", f.read()))

    zip_store(os.path.join(ASSETS, "termux.zip"), items)


# ------------------------------------------------------------------- jdk.zip


def _ar_members(path):
    with open(path, "rb") as f:
        magic = f.read(8)
        if magic != b"!<arch>\n":
            raise SystemExit("不是 ar 归档：%s" % path)
        while True:
            hdr = f.read(60)
            if len(hdr) < 60:
                return
            name = hdr[0:16].decode("ascii", "replace").strip().rstrip("/")
            size = int(hdr[48:58].decode("ascii").strip())
            data = f.read(size)
            if size % 2:
                f.read(1)
            yield name, data


TERMUX_ROOT = "https://packages-cf.termux.dev/apt/termux-main"

# JDK 的 lib/ 下这几个 .so 不在 openjdk 包里，是 Termux 单独打的包。
# Bootstrap 把 $JAVA_HOME/lib 放进 LD_LIBRARY_PATH，libjvm 靠它解析这些没有
# SONAME 的 shim 库，所以必须补进 jdk.zip。
AUX_LIBS = {
    "lib/libandroid-shmem.so": "libandroid-shmem",
    "lib/libandroid-spawn.so": "libandroid-spawn",
    "lib/libiconv.so": "libiconv",
    "lib/libcharset.so": "libiconv",
    "lib/libjpeg.so": "libjpeg-turbo",
    "lib/liblcms2.so": "liblcms2",
}

_INDEX = None
_DEBS = {}


def termux_index():
    """Termux 的 Packages 索引 → {包名: Filename}"""
    global _INDEX
    if _INDEX is not None:
        return _INDEX
    cache = os.path.join(ROOT, ".cache-assets", "Packages")
    fetch("%s/dists/stable/main/binary-aarch64/Packages" % TERMUX_ROOT, cache, 100000)
    _INDEX = {}
    with open(cache, "r", encoding="utf-8", errors="replace") as f:
        for block in f.read().split("\n\n"):
            d = {}
            for line in block.splitlines():
                if ": " in line:
                    k, v = line.split(": ", 1)
                    d[k] = v.strip()
            if d.get("Package") and d.get("Filename"):
                _INDEX[d["Package"]] = d["Filename"]
    return _INDEX


def termux_deb(pkg):
    """下载某个 Termux 包，返回本地 deb 路径（带缓存）"""
    if pkg in _DEBS:
        return _DEBS[pkg]
    filename = termux_index().get(pkg)
    if not filename:
        raise SystemExit("Termux 源里没有包：%s" % pkg)
    dest = os.path.join(ROOT, ".cache-assets", os.path.basename(filename))
    _DEBS[pkg] = fetch("%s/%s" % (TERMUX_ROOT, filename), dest, 4096)
    return _DEBS[pkg]


def deb_payload(deb_path):
    """deb → 解压出来的 tar 字节流"""
    for name, blob in _ar_members(deb_path):
        if name.startswith("data.tar"):
            if name.endswith(".xz"):
                return lzma.decompress(blob)
            if name.endswith(".gz"):
                import gzip

                return gzip.decompress(blob)
            raise SystemExit("不认识的压缩格式：%s（需要 zstd）" % name)
    raise SystemExit("deb 里没有 data.tar：%s" % deb_path)


def deb_read(deb_path, base):
    """从 deb 里取路径以 /<base> 结尾的那个文件的内容"""
    with tarfile.open(fileobj=io.BytesIO(deb_payload(deb_path))) as tf:
        for m in tf.getmembers():
            if m.isdir():
                continue
            name = m.name[2:] if m.name.startswith("./") else m.name
            if not name.endswith("/" + base):
                continue
            try:
                return tf.extractfile(m).read()
            except (KeyError, AttributeError):
                continue
    return None


def _aux_jdk_files(have):
    """补齐 openjdk 包没带的东西：shim 库 + cacerts"""
    out = []
    for rel, pkg in AUX_LIBS.items():
        if rel in have:
            continue
        try:
            blob = deb_read(termux_deb(pkg), os.path.basename(rel))
        except SystemExit as e:
            # liblcms2 在 termux-x11 源里，主源没有；只有 AWT 的配色管理用它，
            # 这个 IDE 全程 headless，缺了不影响
            log("  ! %s 取不到（%s），跳过" % (rel, e))
            continue
        if not blob:
            log("  ! %s 没在 %s 包里找到，跳过" % (rel, pkg))
            continue
        out.append((rel, blob))
        log("  补 %s（%.2f MB ← %s）" % (rel, len(blob) / 1048576, pkg))

    if "lib/security/cacerts" not in have:
        # Termux 里它是指向 /etc/ssl/certs/java/cacerts 的软链，包内没有实体，
        # 借当前这台机器 JDK 里那份（就是个标准 CA 信任库）
        src = ""
        jh = os.environ.get("JAVA_HOME", "")
        if jh:
            src = os.path.join(jh, "lib", "security", "cacerts")
        if not os.path.isfile(src):
            java = shutil.which("java") or ""
            if java:
                src = os.path.join(os.path.dirname(os.path.dirname(os.path.realpath(java))),
                                   "lib", "security", "cacerts")
        if not os.path.isfile(src):
            raise SystemExit("缺 lib/security/cacerts，且没找到可借用的 JDK（设一下 JAVA_HOME）")
        with open(src, "rb") as f:
            out.append(("lib/security/cacerts", f.read()))
        log("  补 lib/security/cacerts（借自 %s）" % src)
    return out


def build_jdk():
    log("[jdk.zip] Termux openjdk-17（aarch64）")
    cache = os.path.join(ROOT, ".cache-assets")
    os.makedirs(cache, exist_ok=True)
    listing = fetch(
        "%s/%s/" % (TERMUX_REPO, TERMUX_JDK_DIR), os.path.join(cache, "jdk-index.html")
    )
    import re

    with open(listing, "r", encoding="utf-8", errors="replace") as f:
        names = sorted(set(re.findall(r"openjdk-17_[0-9.]+_aarch64\.deb", f.read())))
    if not names:
        raise SystemExit("Termux 源里没找到 aarch64 的 openjdk-17")
    deb_name = names[-1]
    log("  版本：%s" % deb_name)
    deb = fetch(
        "%s/%s/%s" % (TERMUX_REPO, TERMUX_JDK_DIR, deb_name),
        os.path.join(cache, deb_name),
        min_size=40 * 1048576,
    )

    data_tar = None
    for name, blob in _ar_members(deb):
        if name.startswith("data.tar"):
            log("  解压 %s（%.1f MB）" % (name, len(blob) / 1048576))
            if name.endswith(".xz"):
                data_tar = lzma.decompress(blob)
            elif name.endswith(".gz"):
                import gzip

                data_tar = gzip.decompress(blob)
            else:
                raise SystemExit("不认识的压缩格式：%s（需要 zstd 支持）" % name)
            break
    if data_tar is None:
        raise SystemExit("deb 里没有 data.tar")

    # Termux 的 openjdk-17 装在 $PREFIX/lib/jvm/java-17-openjdk；老包在 usr/opt/openjdk
    prefixes = (
        "data/data/com.termux/files/usr/lib/jvm/java-17-openjdk/",
        "data/data/com.termux/files/usr/opt/openjdk/",
        "usr/lib/jvm/java-17-openjdk/",
        "usr/opt/openjdk/",
    )
    items = []
    with tarfile.open(fileobj=io.BytesIO(data_tar)) as tf:
        for m in tf.getmembers():
            name = m.name
            if name.startswith("./"):
                name = name[2:]
            if m.isdir():
                continue
            rel = None
            for p in prefixes:
                if name.startswith(p):
                    rel = name[len(p):]
                    break
            if rel is None:
                continue
            if any(rel.startswith(s) for s in JDK_STRIP):
                continue
            # legal/ 里那一大堆许可证是硬链接，cacerts 是指向包外的软链；
            # extractfile 会自动跟随包内的链接，指向包外的就跳过，后面单独补。
            try:
                blob = tf.extractfile(m).read()
            except (KeyError, AttributeError):
                continue
            items.append((rel, blob))
    if not items:
        raise SystemExit("openjdk 包里没解出任何文件，目录结构可能变了")

    names = {n for n, _ in items}
    for need in ("bin/java", "bin/javac", "lib/modules"):
        if need not in names:
            raise SystemExit("JDK 缺 %s —— Termux 包的布局可能变了" % need)
    libjvm = [n for n in names if n.endswith("libjvm.so")]
    if not libjvm:
        raise SystemExit("JDK 里找不到 libjvm.so")
    log("  libjvm: %s" % libjvm[0])

    items.extend(_aux_jdk_files(names))
    zip_store(os.path.join(ASSETS, "jdk.zip"), sorted(items))


# ------------------------------------------------------------------- sdk.zip


def find_sdk():
    for key in ("ANDROID_SDK_ROOT", "ANDROID_HOME"):
        v = os.environ.get(key)
        if v and os.path.isdir(v):
            return v
    for cand in (
        os.path.expanduser("~/Android/Sdk"),
        os.path.expanduser("~/Library/Android/sdk"),
        "/usr/local/lib/android/sdk",
        "/opt/android-sdk",
    ):
        if os.path.isdir(cand):
            return cand
    raise SystemExit("找不到 Android SDK，请设置 ANDROID_SDK_ROOT")


def build_sdk():
    log("[sdk.zip] platforms/%s + build-tools/%s 占位" % (SDK_PLATFORM, SDK_BUILD_TOOLS))
    sdk = find_sdk()
    plat = os.path.join(sdk, "platforms", SDK_PLATFORM)
    if not os.path.isdir(plat):
        raise SystemExit("SDK 里没有 platforms/%s" % SDK_PLATFORM)
    bt = os.path.join(sdk, "build-tools", SDK_BUILD_TOOLS)
    if not os.path.isdir(bt):
        raise SystemExit("SDK 里没有 build-tools/%s" % SDK_BUILD_TOOLS)

    items = []
    for name in PLATFORM_FILES:
        path = os.path.join(plat, name)
        if os.path.exists(path):
            with open(path, "rb") as f:
                items.append(("platforms/%s/%s" % (SDK_PLATFORM, name), f.read()))
        elif name == "sdk.properties":
            items.append(("platforms/%s/%s" % (SDK_PLATFORM, name), SDK_PROPERTIES.encode()))
        else:
            raise SystemExit("platforms/%s 里缺 %s" % (SDK_PLATFORM, name))

    bt_prefix = "build-tools/%s/" % SDK_BUILD_TOOLS
    for arc in read_helper("sdk-buildtools-list.txt"):
        base = os.path.basename(arc)
        # 真实文件按它在 build-tools/ 下的相对路径找（如 lib/apksigner.jar），
        # 老几个平铺在 build-tools 根下的文件顺手用 basename 兜底
        rel = arc[len(bt_prefix):] if arc.startswith(bt_prefix) else base
        src = os.path.join(bt, rel)
        if not os.path.exists(src):
            src = os.path.join(bt, base)
        if base in BUILD_TOOLS_REAL:
            if not os.path.exists(src):
                raise SystemExit("build-tools 里缺 %s" % arc)
            with open(src, "rb") as f:
                items.append((arc, f.read()))
        else:
            items.append((arc, b""))

    zip_store(os.path.join(ASSETS, "sdk.zip"), items)


# ---------------------------------------------------------------- gradle.zip


def build_gradle():
    log("[gradle.part1/2.zip] Gradle %s 发行版" % GRADLE_VERSION)
    cache = os.path.join(ROOT, ".cache-assets")
    os.makedirs(cache, exist_ok=True)
    dist = fetch(GRADLE_URL, os.path.join(cache, "gradle-%s-bin.zip" % GRADLE_VERSION), 100 * 1048576)

    with zipfile.ZipFile(dist) as z:
        entries = [i for i in z.infolist() if not i.is_dir()]
        total = sum(i.file_size for i in entries)
        entries.sort(key=lambda i: i.filename)
        half = total // 2
        acc, split = 0, len(entries)
        for idx, i in enumerate(entries):
            acc += i.file_size
            if acc >= half:
                split = idx + 1
                break
        parts = [entries[:split], entries[split:]]
        for n, part in enumerate(parts, 1):
            items = []
            for i in part:
                items.append((i.filename, z.read(i.filename)))
            zip_store(os.path.join(ASSETS, "gradle.part%d.zip" % n), items)


# -------------------------------------------------------------------- m2.zip


M2SEED_SETTINGS = """pluginManagement {
    repositories {
        google()
        // Maven Central 对 GitHub Actions 的共享出口会限流（429 Too Many Requests），
        // 换成镜像：阿里云最快（实测 3 MB/s，GCS 镜像只有 100 KB/s），GCS 当兜底。
        maven("https://maven.aliyun.com/repository/central")
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        maven("https://maven.aliyun.com/repository/central")
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
    }
}
rootProject.name = "m2seed"
include(":app")
"""

M2SEED_ROOT = """plugins {
    id("com.android.application") version "8.7.2" apply false
}
"""

M2SEED_APP = """plugins {
    id("com.android.application")
}

android {
    namespace = "com.m2seed"
    compileSdk = 35
    buildToolsVersion = "34.0.0"

    defaultConfig {
        applicationId = "com.m2seed"
        minSdk = 24
        targetSdk = 35
        versionCode = 1
        versionName = "1"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        dataBinding = true
    }

    // 开着 minify 跑一遍，才能把 r8 也解析下来；否则离线仓库里没有 r8，
    // 用户在 App 里打 release 包就卡在 "Could not find com.android.tools:r8"
    buildTypes {
        getByName("debug") {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
}
"""

# 第二个 seed：只把 appcompat 那一坨依赖解析下来（下载，不打包）。
# 塞进上面那个工程一起 assembleDebug 会撞上 kotlin-stdlib 的重复类检查 ——
# 那是打包阶段的事，跟「离线仓库里有没有这些 jar」无关。
M2SEED_DEPS_APP = M2SEED_APP + """
val seedExtra = configurations.create("seedExtra")
seedExtra.isCanBeResolved = true
seedExtra.isCanBeConsumed = false

dependencies {
    // 版本跟之前那份离线仓库对齐：手机上常见的这几坨都得能在离线状态下解析，
    // 少一个，用户在 App 里写个带 Material / 图片加载的工程就会卡在依赖解析上。
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.2.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.cardview:cardview:1.0.0")
    implementation("androidx.viewpager2:viewpager2:1.1.0-beta02")
    implementation("androidx.media3:media3-exoplayer:1.10.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.10.1")
    implementation("com.google.code.gson:gson:2.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // kotlin-reflect 1.9.20：sdk-common 31.7.2 直接依赖它。上面那堆 androidx 依赖会把
    // debugRuntimeClasspath 里的 kotlin-reflect 顶到 2.0.21，Gradle 缓存里就只剩 2.0.21；
    // 但纯 Java 工程（比如内置示例 hello，不带任何 androidx）解析时只会要 1.9.20，
    // 离线仓库里没有它就直接 "Could not find org.jetbrains.kotlin:kotlin-reflect:1.9.20"。
    // 所以单独建一个配置把 1.9.20 原样拉下来，保证离线仓库两个版本都有。
    add("seedExtra", "org.jetbrains.kotlin:kotlin-reflect:1.9.20")
}

tasks.register("seedDeps") {
    doLast {
        val files = configurations.getByName("debugRuntimeClasspath").files
        val extra = configurations.getByName("seedExtra").files
        println("seedDeps: " + files.size + " 个文件, extra " + extra.size + " 个")
    }
}
"""

M2SEED_MANIFEST = """<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <application android:label="m2seed" />
</manifest>
"""

M2SEED_PROPS = """android.useAndroidX=true
org.gradle.jvmargs=-Xmx2g
"""

M2SEED_LAYOUT = """<?xml version="1.0" encoding="utf-8"?>
<layout xmlns:android="http://schemas.android.com/apk/res/android">
    <TextView
        android:layout_width="wrap_content"
        android:layout_height="wrap_content"
        android:text="seed" />
</layout>
"""

# 第三个 seed：Kotlin 工程（新建项目向导里的 Kotlin 模板要用 Kotlin Gradle 插件 2.0.21）。
# 真编一个带 Activity 的 Kotlin 工程，把 KGP、kotlin-compiler-embeddable、stdlib 这些全拉进缓存。
M2SEED_KOTLIN_ROOT = """plugins {
    id("com.android.application") version "8.7.2" apply false
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
}
"""

M2SEED_KOTLIN_APP = """plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.m2seed.kotlin"
    compileSdk = 35
    buildToolsVersion = "34.0.0"

    defaultConfig {
        applicationId = "com.m2seed.kotlin"
        minSdk = 24
        targetSdk = 35
        versionCode = 1
        versionName = "1"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildTypes {
        getByName("debug") {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
}
"""

M2SEED_KOTLIN_MANIFEST = """<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <application android:label="m2seed-kotlin">
        <activity android:name=".MainActivity" android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
    </application>
</manifest>
"""

M2SEED_KOTLIN_ACTIVITY = """package com.m2seed.kotlin

import android.app.Activity
import android.os.Bundle
import android.widget.TextView

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(TextView(this).apply { text = "seed" })
    }
}
"""


def _write_seed(dst, app_gradle, root_gradle=None, manifest=None, extra=None):
    os.makedirs(os.path.join(dst, "app", "src", "main"), exist_ok=True)
    files = {
        "settings.gradle.kts": M2SEED_SETTINGS,
        "build.gradle.kts": root_gradle or M2SEED_ROOT,
        "gradle.properties": M2SEED_PROPS,
        "app/build.gradle.kts": app_gradle,
        "app/src/main/AndroidManifest.xml": manifest or M2SEED_MANIFEST,
        # dataBinding 得有个 layout 才会真的去拉 databinding-* 那几坨
        "app/src/main/res/layout/activity_main.xml": M2SEED_LAYOUT,
    }
    if extra:
        files.update(extra)
    for rel, text in files.items():
        path = os.path.join(dst, rel)
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path, "w", encoding="utf-8", newline="\n") as f:
            f.write(text)


def _gradle_launcher():
    """优先用刚下好的 Gradle 发行版跑 seed 工程 —— 跟 App 内嵌的版本一致，
    也不用再让 wrapper 去下一个 8.14.6。没有就退回仓库自带的 gradlew。"""
    cache = os.path.join(ROOT, ".cache-assets", "gradle-%s-bin.zip" % GRADLE_VERSION)
    if os.path.isfile(cache):
        dist = os.path.join(ROOT, ".cache-assets", "gradle-dist")
        home = os.path.join(dist, "gradle-%s" % GRADLE_VERSION)
        if not os.path.isdir(home):
            with zipfile.ZipFile(cache) as z:
                z.extractall(dist)
            bindir = os.path.join(home, "bin")
            if os.path.isdir(bindir):
                for f in os.listdir(bindir):
                    os.chmod(os.path.join(bindir, f), 0o755)
        exe = os.path.join(home, "bin", "gradle.bat" if os.name == "nt" else "gradle")
        if os.path.isfile(exe):
            log("  用发行版里的 gradle %s 跑 seed 工程" % GRADLE_VERSION)
            return exe
    return os.path.join(ROOT, "gradlew.bat" if os.name == "nt" else "gradlew")


def build_m2():
    log("[m2*.zip] 离线 Maven 仓库（AGP 8.7.2 + androidx.appcompat 1.7.0）")
    work = os.path.join(ROOT, ".cache-assets", "m2")
    seed = os.path.join(work, "seed")
    gh = os.path.join(work, "gradle-home")
    os.makedirs(work, exist_ok=True)

    env = dict(os.environ)
    env.setdefault("ANDROID_SDK_ROOT", find_sdk())
    env["ANDROID_HOME"] = env["ANDROID_SDK_ROOT"]

    gradle = _gradle_launcher()
    seeds = (
        ("AGP 整条链路", seed, M2SEED_APP, ":app:assembleDebug", None, None, None),
        ("androidx 依赖", os.path.join(work, "seed-deps"), M2SEED_DEPS_APP, ":app:seedDeps", None, None, None),
        (
            "Kotlin 链路",
            os.path.join(work, "seed-kotlin"),
            M2SEED_KOTLIN_APP,
            ":app:assembleDebug",
            M2SEED_KOTLIN_ROOT,
            M2SEED_KOTLIN_MANIFEST,
            {"app/src/main/java/com/m2seed/kotlin/MainActivity.kt": M2SEED_KOTLIN_ACTIVITY},
        ),
    )
    for label, proj, app_gradle, task, root_gradle, manifest, extra in seeds:
        _write_seed(proj, app_gradle, root_gradle, manifest, extra)
        cmd = [
            gradle, "-p", proj, "--no-daemon", "--console=plain", "-g", gh,
            # 上游偶发 429 / 连接抖动时让 Gradle 自己多试几次
            "-Dorg.gradle.internal.repository.max.retries=10",
            "-Dorg.gradle.internal.repository.initial.backoff=3000",
            task,
        ]
        log("  seed（%s）：%s" % (label, task))
        rc = 1
        for attempt in range(1, 4):
            rc = subprocess.run(cmd, cwd=ROOT, env=env).returncode
            if rc == 0:
                break
            if attempt < 3:
                # 429 限流一般持续一两分钟，间隔给足再试
                wait = 45 * attempt
                log("  ! seed（%s）第 %d 次失败（rc=%d），%d 秒后重试"
                    % (label, attempt, rc, wait))
                time.sleep(wait)
        if rc != 0:
            raise SystemExit("seed 工程失败（%s），没法生成离线仓库" % label)

    src = os.path.join(gh, "caches", "modules-2", "files-2.1")
    if not os.path.isdir(src):
        raise SystemExit("Gradle 缓存里没有 modules-2/files-2.1")

    repo = {}
    skipped = 0
    for group in sorted(os.listdir(src)):
        for artifact in sorted(os.listdir(os.path.join(src, group))):
            if group == "com.android.tools.build" and artifact == "aapt2":
                # aapt2 是按宿主平台发的（windows/linux jar），Android 上跑不起来；
                # App 里用 android.aapt2FromMavenOverride 指到 nativeLibraryDir，
                # 根本不会去解析这个 artifact，带进离线仓库纯属浪费
                skipped += 1
                continue
            for version in sorted(os.listdir(os.path.join(src, group, artifact))):
                vdir = os.path.join(src, group, artifact, version)
                for h in sorted(os.listdir(vdir)):
                    hdir = os.path.join(vdir, h)
                    if not os.path.isdir(hdir):
                        continue
                    for fname in sorted(os.listdir(hdir)):
                        arc = "%s/%s/%s/%s" % (group.replace(".", "/"), artifact, version, fname)
                        with open(os.path.join(hdir, fname), "rb") as f:
                            repo[arc] = f.read()
    log("  缓存里取出 %d 个文件（%.1f MB）" % (len(repo), sum(len(v) for v in repo.values()) / 1048576))
    if skipped:
        log("  跳过 aapt2 的 %d 个平台包（App 里用 aapt2FromMavenOverride）" % skipped)

    # 跟 Bootstrap.M2_SENTINELS 对齐：com/android/* 进 part1，androidx/* 进 m2，
    # 其余（org/io/net/jakarta/javax/…）进 part2。三卷目录互不重叠。
    p1 = {k: v for k, v in repo.items() if k.startswith("com/android/")}
    p3 = {k: v for k, v in repo.items() if k.startswith("androidx/")}
    p2 = {k: v for k, v in repo.items() if k not in p1 and k not in p3}

    for name, part in (("m2agp.part1.zip", p1), ("m2agp.part2.zip", p2), ("m2.zip", p3)):
        if not part:
            raise SystemExit("%s 是空的，依赖没解析全" % name)
        zip_store(os.path.join(ASSETS, name), sorted(part.items()))

    sentinels = [
        ("m2agp.part1.zip", "com/android/tools/build/gradle/8.7.2/gradle-8.7.2.jar"),
        ("m2agp.part2.zip", "org/sonatype/oss/oss-parent/9/oss-parent-9.pom"),
        ("m2agp.part2.zip", "org/jetbrains/kotlin/kotlin-gradle-plugin/2.0.21/kotlin-gradle-plugin-2.0.21-gradle85.jar"),
        ("m2.zip", "androidx/appcompat/appcompat/1.7.0/appcompat-1.7.0.pom"),
    ]
    for fname, key in sentinels:
        if key not in repo:
            raise SystemExit("哨兵缺失：%s 里应该有 %s" % (fname, key))
        log("  哨兵 OK：%s ← %s" % (fname, key))


TARGETS = {
    "termux": build_termux,
    "jdk": build_jdk,
    "sdk": build_sdk,
    "gradle": build_gradle,
    "m2": build_m2,
}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--only", default="", help="逗号分隔：%s" % ",".join(TARGETS))
    ap.add_argument("--list", action="store_true")
    args = ap.parse_args()

    if args.list:
        for k in TARGETS:
            print(k)
        return

    names = [n.strip() for n in args.only.split(",") if n.strip()] or list(TARGETS)
    for n in names:
        if n not in TARGETS:
            raise SystemExit("未知目标：%s" % n)

    os.makedirs(ASSETS, exist_ok=True)
    for n in names:
        TARGETS[n]()
    log("完成。")


if __name__ == "__main__":
    main()
