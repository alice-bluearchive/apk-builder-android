#!/usr/bin/env bash
# 一条命令发版：改版本号 -> 提交 -> 打 tag -> 推 tag（推 tag 才会触发 GitHub Actions 发 Release）
#
#   tools/release.sh 1.7 "修了 xxx"
#
# 参数：
#   $1  新版本号，不带 v（如 1.7）
#   $2  提交信息（可选）
#
# 注意：只有推 tag 才会新建 Release。手动在 Actions 里 dispatch 老 tag，
# 只会覆盖老 Release 的资产，列表里看不到新版本 —— workflow 里已加了校验拦这种情况。
set -euo pipefail

VER="${1:-}"
MSG="${2:-}"
TAG="v$VER"

if [ -z "$VER" ]; then
  echo "用法: tools/release.sh <版本号> [提交信息]     例: tools/release.sh 1.7 '修了 xxx'" >&2
  exit 2
fi
case "$VER" in
  [0-9]*.[0-9]*) : ;;
  *) echo "版本号要写成 1.7 这种形式（不要带 v）" >&2; exit 2 ;;
esac

cd "$(dirname "$0")/.."

if git rev-parse -q --verify "refs/tags/$TAG" > /dev/null; then
  echo "tag $TAG 已存在，换一个版本号" >&2
  exit 1
fi

if [ -n "$(git status --porcelain)" ]; then
  echo "工作区不干净，先提交或 stash：" >&2
  git status --short >&2
  exit 1
fi

echo "==> 升版本号"
python3 - "$VER" <<'PY'
import re, sys
ver = sys.argv[1]
path = "app/build.gradle.kts"
src = open(path, encoding="utf-8").read()
m = re.search(r"versionCode\s*=\s*(\d+)", src)
if not m:
    sys.exit("app/build.gradle.kts 里找不到 versionCode")
code = int(m.group(1)) + 1
out = re.sub(r"versionCode\s*=\s*\d+", "versionCode = %d" % code, src, count=1)
out = re.sub(r'versionName\s*=\s*"[^"]*"', 'versionName = "%s"' % ver, out, count=1)
open(path, "w", encoding="utf-8").write(out)
print("versionCode -> %d, versionName -> %s" % (code, ver))

# README 顶部的「当前版本」也顺手对齐
try:
    rp = "README.md"
    rs = open(rp, encoding="utf-8").read()
    rs2 = re.sub(r"\*\*当前版本 v[\d.]+\*\*", "**当前版本 v%s**" % ver, rs, count=1)
    if rs2 != rs:
        open(rp, "w", encoding="utf-8").write(rs2)
        print("README 当前版本已更新")
except FileNotFoundError:
    pass
PY

git add -A
git -c user.name="$(git config user.name || echo release-bot)" \
    -c user.email="$(git config user.email || echo release-bot@localhost)" \
    commit -q -m "chore(release): $VER${MSG:+ - $MSG}"
echo "==> 提交完成：$(git log --oneline -1)"

git tag -f "$TAG" HEAD
BRANCH="$(git rev-parse --abbrev-ref HEAD)"
echo "==> 推 $BRANCH 和 $TAG"
git push origin "$BRANCH"
git push origin "refs/tags/$TAG"

echo
echo "推完了。Actions 会跑约 3~4 分钟，然后新建 Release："
REPO_URL="$(git config --get remote.origin.url)"
REPO_SLUG="$(printf '%s' "$REPO_URL" | sed -E 's#\.git$##' | sed -E 's#.*[:/]([^/]+/[^/]+)$#\1#')"
echo "  https://github.com/$REPO_SLUG/releases/tag/$TAG"
