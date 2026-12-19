#!/usr/bin/env bash
# 编译示例扩展并打进 app/src/main/assets/extensions/<id>.zip
#
#   ANDROID_SDK_ROOT=/path/to/sdk bash tools/sample-ext/build.sh assist
#   ANDROID_SDK_ROOT=/path/to/sdk bash tools/sample-ext/build.sh hello
#
# 需要：JDK（javac / java，默认取 $JAVA_HOME，没设就用 PATH 里的）、
#       Android SDK（platforms/android-35/android.jar + build-tools/34.0.0/lib/d8.jar）。
# 产物 zip 结构：manifest.json + classes.dex（都在根目录）。
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
NAME="${1:-assist}"

SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
[ -n "$SDK" ] || { echo "请先设 ANDROID_SDK_ROOT 指向 Android SDK" >&2; exit 2; }
AJ="$SDK/platforms/android-35/android.jar"
# d8 取 SDK 里最新的一份（34.0.0 的 d8 解析 javac 21 编出的匿名内部类会 NPE，35/36 正常）
D8JAR=""
for d in "$SDK"/build-tools/*/lib/d8.jar; do
  [ -f "$d" ] && D8JAR="$d"
done
[ -n "$D8JAR" ] || { echo "找不到 build-tools/*/lib/d8.jar（$SDK）" >&2; exit 2; }
[ -f "$AJ" ] || { echo "找不到 $AJ" >&2; exit 2; }

JAVAC="javac"
JAVA="java"
if [ -n "${JAVA_HOME:-}" ]; then
  JAVAC="$JAVA_HOME/bin/javac"
  JAVA="$JAVA_HOME/bin/java"
fi

SRC="$ROOT/tools/sample-ext/src"
case "$NAME" in
  hello) MANIFEST="$ROOT/tools/sample-ext/manifest.json" ;;
  *)     MANIFEST="$ROOT/tools/sample-ext/$NAME.json" ;;
esac
[ -f "$MANIFEST" ] || { echo "找不到 manifest: $MANIFEST" >&2; exit 2; }

OUT="$ROOT/tools/sample-ext/out-$NAME"
rm -rf "$OUT"
mkdir -p "$OUT/classes"

# 编译：主 App 接口用 sample-ext/src/com/apkbuilder/studio/ext 下的同包名拷贝（只参与编译，不进 dex）
"$JAVAC" -encoding UTF-8 -source 8 -target 8 -nowarn -cp "$AJ" -d "$OUT/classes" \
  "$SRC"/com/apkbuilder/studio/ext/*.java \
  "$SRC"/com/example/"$NAME"/*.java

# d8：--min-api 24 对应 App 的 minSdk；只转扩展自己的类
CLASSES="$(find "$OUT/classes/com/example" -name '*.class')"
"$JAVA" -cp "$D8JAR" com.android.tools.r8.D8 --min-api 24 --lib "$AJ" --output "$OUT" $CLASSES

# 打包：manifest.json + classes.dex（根目录）
ZIP="$ROOT/app/src/main/assets/extensions/$NAME.zip"
python3 - "$MANIFEST" "$OUT/classes.dex" "$ZIP" "$NAME" <<'PY'
import sys, zipfile
manifest, dex, out = sys.argv[1:4]
with zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED) as z:
    z.write(manifest, 'manifest.json')
    z.write(dex, 'classes.dex')
print('wrote', out)
PY
ls -l "$ZIP"
