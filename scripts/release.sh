#!/usr/bin/env bash
# =============================================================================
# 星河TV 一键发布
#
#   ./scripts/release.sh "本次更新说明"
#   ./scripts/release.sh "本次更新说明" --skip-build   # 复用已有 APK，只做发布动作
#
# 依次完成：
#   1. 构建 normal + python 两个变体（正式签名）
#   2. 归档到 release/ 和 im/deliverables/
#   3. 上传到自建服务器 http://8.137.59.94/apk/（过渡渠道：≤ v2.3.10 的旧客户端仍从这里读清单）
#   4. 重建服务端 update.json（应用内更新用，旧客户端清单）
#   5. 更新下载页 index.html（版本/大小/SHA-256/更新记录）
#   6. git 提交并推送到 GitHub（origin 上游 + srtv；srtv 必须推成功，否则第 7 步的 tag 会落在旧提交上）
#   7. 建 SRTV GitHub Release 并上传两个 APK（新渠道的安装包位置）
#   8. 生成并提交 SRTV 仓库根目录的 update.json（新渠道清单，apkUrl 指向 SRTV Release 资产）
#   9. 刷新 jsDelivr 缓存（清单走 @main 分支，CDN 缓存 12 小时，不 purge 会延迟生效）
#   10. 校验所有对外地址（服务器 + jsDelivr 清单 + SRTV Release 资产）
#
# 依赖：gradle/jdk/sdk 走 .buildenv；GitHub token 从 ~/.git-credentials 或
#       GITHUB_TOKEN 环境变量读取（不写进仓库），且须有 Xboy1101/SRTV 的 Release 写权限
#       （公开仓库用 public_repo 权限即可）。
#
# 更新渠道（U1，2026-12-11）：v2.3.11 起 App 从
#   https://cdn.jsdelivr.net/gh/Xboy1101/SRTV@main/update.json 读清单（HTTPS），
#   APK 从 SRTV GitHub Release 下载。v2.3.10 及更早的客户端仍读自建服务器
#   （http://8.137.59.94/apk/update.json），所以第 3/4 步的服务端发布必须保留，
#   直到旧版本自然淘汰。v2.3.10 的清单已先提交到 SRTV 仓库根目录，其 apkUrl
#   指向当时已存在的上游 Release 资产；自 v2.3.11 起由本脚本第 8 步生成。
# =============================================================================
set -euo pipefail

REPO="$(cd "$(dirname "$0")/.." && pwd)"
NOTE="${1:-}"
SKIP_BUILD=0
[ "${2:-}" = "--skip-build" ] && SKIP_BUILD=1

SERVER="root@8.137.59.94"
SSH_PORT=52659
SSH_KEY="/vol2/@apphome/fn-deepseek-harness/im/interfaces/keys/dsh.pem"
APK_DIR="/www/wwwroot/8.137.59.94/apk"
PUBLIC="http://8.137.59.94/apk"
# Release 建在 SRTV（新渠道清单的 apkUrl 指向这里的资产）；代码仍按原流程推到 origin 上游。
GH_RELEASE_REPO="Xboy1101/SRTV"
DELIVER="/vol2/@apphome/fn-deepseek-harness/im/deliverables"

BUILD_ENV=(
  "JAVA_HOME=/vol2/@appshare/fn-deepseek-harness/deepseek/.buildenv/jdk"
  "ANDROID_HOME=/vol2/@appshare/fn-deepseek-harness/deepseek/.buildenv/sdk"
  "GRADLE_USER_HOME=/vol2/@appshare/fn-deepseek-harness/deepseek/.buildenv/ghome"
)
GRADLE=/vol2/@appshare/fn-deepseek-harness/deepseek/.buildenv/gradle/bin/gradle

say()  { printf "\n\033[1;34m==> %s\033[0m\n" "$*"; }
ok()   { printf "    \033[32m✓\033[0m %s\n" "$*"; }
warn() { printf "    \033[33m!\033[0m %s\n" "$*"; }
die()  { printf "\n\033[31m✗ %s\033[0m\n" "$*" >&2; exit 1; }

# ---------------------------------------------------------------- 0. 前置检查
cd "$REPO"
[ -n "$NOTE" ] || die "用法：./scripts/release.sh \"本次更新说明\""

VERSION=$(grep -oP 'appVersionName = "\K[0-9.]+' app/build.gradle | head -1)
CODE=$(grep -oP 'appVersionCode = \K[0-9]+' app/build.gradle | head -1)
[ -n "$VERSION" ] && [ -n "$CODE" ] || die "读不到版本号（app/build.gradle）"

say "发布星河TV v$VERSION（versionCode $CODE）"

if [ -n "$(git status --porcelain)" ]; then
  warn "工作区有未提交改动，发布后会把它们一起提交"
fi

# GitHub token
TOKEN="${GITHUB_TOKEN:-}"
if [ -z "$TOKEN" ] && [ -f "$HOME/.git-credentials" ]; then
  TOKEN=$(grep -oP 'https://[^:]+:\K[^@]+(?=@github\.com)' "$HOME/.git-credentials" | head -1 || true)
fi
[ -n "$TOKEN" ] || warn "没找到 GitHub token，跳过第 7 步（GitHub Release）"

# ---------------------------------------------------------------- 1. 构建
if [ "$SKIP_BUILD" = "0" ]; then
  say "构建两个变体（正式签名）"
  export YIWANTV_RELEASE_STORE_FILE="$REPO/keystore/starriver-release.jks"
  export YIWANTV_RELEASE_STORE_PASSWORD=5S4yB7Hq7XHu9NgALaNAhLnX
  export YIWANTV_RELEASE_KEY_ALIAS=starriver
  export YIWANTV_RELEASE_KEY_PASSWORD=5S4yB7Hq7XHu9NgALaNAhLnX
  for kv in "${BUILD_ENV[@]}"; do export "${kv?}"; done

  "$GRADLE" -p . assembleUniversalGenericNormalRelease assembleUniversalGenericPythonRelease \
      --no-daemon > /tmp/release-build.log 2>&1 || {
        tail -25 /tmp/release-build.log; die "构建失败（完整日志 /tmp/release-build.log）"; }
  ok "构建完成"
else
  warn "跳过构建，复用已有产物"
fi

NORMAL_SRC="app/build/outputs/apk/universalGenericNormal/release/StarRiverTV-v$VERSION-release-universal-signed.apk"
PYTHON_SRC="app/build/outputs/apk/universalGenericPython/release/StarRiverTV-v$VERSION-release-universal-generic-python.apk"
NORMAL="release/StarRiverTV-v$VERSION-release-universal.apk"
PYTHON="release/StarRiverTV-v$VERSION-release-universal-python.apk"

[ -f "$NORMAL_SRC" ] || die "缺少标准版产物：$NORMAL_SRC"
[ -f "$PYTHON_SRC" ] || die "缺少 Python 版产物：$PYTHON_SRC"

mkdir -p release
cp -f "$NORMAL_SRC" "$NORMAL"
cp -f "$PYTHON_SRC" "$PYTHON"
cp -f "$NORMAL" "$PYTHON" "$DELIVER" 2>/dev/null || warn "复制到 deliverables 失败"
ok "已归档到 release/ 与 im/deliverables/"

SHA_NORMAL=$(sha256sum "$NORMAL" | cut -d' ' -f1)
SHA_PYTHON=$(sha256sum "$PYTHON" | cut -d' ' -f1)
SIZE_NORMAL=$(stat -c %s "$NORMAL")

# ---------------------------------------------------------------- 2. 上传服务器
say "上传到自建服务器（过渡渠道：旧客户端）"
SSH_OPTS=(-i "$SSH_KEY" -P "$SSH_PORT" -o StrictHostKeyChecking=no -o UserKnownHostsFile=/dev/null)
SSH_CMD=(ssh -i "$SSH_KEY" -p "$SSH_PORT" -o StrictHostKeyChecking=no -o UserKnownHostsFile=/dev/null "$SERVER")
scp "${SSH_OPTS[@]}" "$NORMAL" "$PYTHON" "$SERVER:$APK_DIR/" >/dev/null
"${SSH_CMD[@]}" "cd $APK_DIR && chown www:www * && chmod a+r *" >/dev/null
ok "两个 APK 已上传"

say "重建服务端 update.json（旧客户端清单）"
"${SSH_CMD[@]}" "python3 /root/apk-update-json.py '$NOTE' --code $CODE" > /tmp/release-update.json
grep -q "\"versionCode\": $CODE" /tmp/release-update.json || die "update.json 生成异常"
ok "update.json 已更新（versionCode $CODE）"

# ---------------------------------------------------------------- 3. 下载页
say "更新下载页"
python3 - "$VERSION" "$SIZE_NORMAL" "$SHA_NORMAL" "$NOTE" "$CODE" <<'PY'
import re, sys
version, size, sha, note, code = sys.argv[1], sys.argv[2], sys.argv[3], sys.argv[4], sys.argv[5]
p = "/vol2/@apphome/fn-deepseek-harness/im/interfaces/apk_index.html"
s = open(p, encoding="utf-8").read()
prev = re.search(r"StarRiverTV-v(\d+\.\d+\.\d+)-release-universal\.apk", s)
if prev and prev.group(1) != version:
    s = s.replace("StarRiverTV-v%s-release-universal.apk" % prev.group(1),
                  "StarRiverTV-v%s-release-universal.apk" % version)
    s = s.replace("StarRiverTV-v%s-release-universal-python.apk" % prev.group(1),
                  "StarRiverTV-v%s-release-universal-python.apk" % version)
    s = re.sub(r"Star River TV · v[\d.]+", "Star River TV · v" + version, s)
    s = re.sub(r"版本 <b>[\d.]+</b>（versionCode \d+）",
               "版本 <b>%s</b>（versionCode %s）" % (version, code), s)
    s = re.sub(r"大小 <b>[\d,]+ 字节</b>", "大小 <b>{:,} 字节</b>".format(int(size)), s)
    s = re.sub(r"[0-9a-f]{64}", sha, s, count=1)
    marker = "<!-- NEW-ENTRY -->"
    if marker in s:
        s = s.replace(marker, marker + "\n    <b>v%s</b> %s<br>" % (version, note), 1)
    else:
        s = s.replace("<h2>更新记录</h2>\n",
                      "<h2>更新记录</h2>\n    <b>v%s</b> %s<br>\n" % (version, note), 1)
    open(p, "w", encoding="utf-8").write(s)
    print("    已更新为 v%s" % version)
else:
    print("    下载页已是 v%s，跳过" % version)
PY
scp "${SSH_OPTS[@]}" /vol2/@apphome/fn-deepseek-harness/im/interfaces/apk_index.html "$SERVER:$APK_DIR/index.html" >/dev/null
"${SSH_CMD[@]}" "chown www:www $APK_DIR/index.html && chmod a+r $APK_DIR/index.html" >/dev/null
ok "下载页已更新"

# ---------------------------------------------------------------- 4. 提交推送
say "提交并推送到 GitHub"
git add -A
if [ -n "$(git status --porcelain)" ]; then
  git -c user.name=opt -c user.email=opt@local commit -q -m "release: v$VERSION

$NOTE"
  ok "已提交 $(git log --oneline -1)"
else
  warn "没有需要提交的改动"
fi
# 推送：先默认协议，失败退回 HTTP/1.1 再试（GitHub 偶发 "Error in the HTTP2 framing layer"）
push_ok=0
push_log=$(mktemp)
for attempt in 1 2 3; do
  if git push origin main >"$push_log" 2>&1; then push_ok=1; break; fi
  if git -c http.version=HTTP/1.1 push origin main >"$push_log" 2>&1; then push_ok=1; break; fi
  [ "$attempt" -lt 3 ] && sleep 5
done
if [ "$push_ok" = 1 ]; then
  ok "已推送 main"
  PUSHED=1
else
  PUSHED=0
  warn "推送失败，最后一次错误："
  tail -5 "$push_log" | sed 's/^/    /'
  warn "网络类错误（HTTP2 framing / connection reset）直接重跑 git push origin main 即可；凭据失效才需要换 token"
fi

# SRTV 也要推上去：第 7 步的 Release 以 SRTV main 为目标，清单也要提交到 SRTV。
PUSHED_SRTV=0
if git remote get-url srtv >/dev/null 2>&1; then
  if git push srtv main >"$push_log" 2>&1 || git -c http.version=HTTP/1.1 push srtv main >"$push_log" 2>&1; then
    ok "已推送 srtv main"
    PUSHED_SRTV=1
  else
    warn "推送 srtv 失败，最后一次错误："
    tail -5 "$push_log" | sed 's/^/    /'
  fi
else
  warn "没有 srtv remote，先执行：git remote add srtv git@github.com:Xboy1101/SRTV.git"
  warn "然后重跑：./scripts/release.sh --skip-build"
fi
rm -f "$push_log"

# ---------------------------------------------------------------- 5. GitHub Release
if [ "${PUSHED_SRTV:-0}" != 1 ]; then
  # 代码没推到 SRTV 就建 Release，tag 会落在 SRTV 远端当时还停着的旧 HEAD 上
  #（v2.3.4 踩过：tag 指到了 v2.3.3 的提交）
  warn "代码未推送到 SRTV，跳过创建 GitHub Release（否则 tag 会指向旧提交）"
  warn "补推后手动执行：./scripts/release.sh --skip-build  或在 GitHub 上手工建 Release"
elif [ -n "$TOKEN" ]; then
  say "创建 SRTV GitHub Release v$VERSION"
  python3 - "$TOKEN" "$GH_RELEASE_REPO" "$VERSION" "$NOTE" "$NORMAL" "$PYTHON" <<'PY'
import json, os, socket, sys, time, urllib.error, urllib.parse, urllib.request

token, repo, version, note, normal, python_apk = sys.argv[1:7]
api = "https://api.github.com/repos/%s" % repo
hdr = {"Authorization": "Bearer " + token, "Accept": "application/vnd.github+json"}
RETRIES = 5


def retry(fn, what):
    """网络层错误重试：GitHub 从这台机器经常 SSL EOF / RemoteDisconnected / DNS 抖动。"""
    last = None
    for i in range(RETRIES):
        try:
            return fn()
        except urllib.error.HTTPError:
            # 确定性错误（404/422 等）：重试不可能成功，立即重抛
            raise
        except Exception as e:                      # URLError / ssl / socket 都吃
            last = e
            print("    %s 第 %d/%d 次失败：%s" % (what, i + 1, RETRIES, str(e)[:80]))
            time.sleep(5 * (i + 1))
    raise last


def call(url, data=None, method="GET"):
    def go():
        req = urllib.request.Request(
            url, data=data, method=method,
            headers=dict(hdr, **({"Content-Type": "application/json"} if data else {})))
        with urllib.request.urlopen(req, timeout=120) as r:
            return json.load(r)
    try:
        return retry(go, "API")
    except urllib.error.HTTPError as e:
        return {"__error__": e.code, "body": e.read()[:200].decode("utf-8", "ignore")}


tag = "v" + version
rel = call(api + "/releases/tags/" + tag)
if "__error__" in rel:
    payload = json.dumps({"tag_name": tag, "target_commitish": "main",
                          "name": "星河TV v" + version, "body": note,
                          "draft": False, "prerelease": False}, ensure_ascii=False).encode()
    rel = call(api + "/releases", payload, "POST")
    if "__error__" in rel:
        print("    创建 Release 失败:", rel)
        print("    可稍后重试：./scripts/release.sh --skip-build")
        sys.exit(1)
    print("    已创建 Release", rel["html_url"])
else:
    print("    Release 已存在，补传缺失的资源")

have = {a["name"] for a in rel.get("assets", [])}
failed = []
for path in (normal, python_apk):
    name = os.path.basename(path)
    if name in have:
        print("    已存在，跳过:", name)
        continue
    data = open(path, "rb").read()
    url = "https://uploads.github.com/repos/%s/releases/%s/assets?name=%s" % (
        repo, rel["id"], urllib.parse.quote(name))

    def upload():
        req = urllib.request.Request(url, data=data, method="POST", headers={
            "Authorization": "Bearer " + token,
            "Content-Type": "application/vnd.android.package-archive",
            "Content-Length": str(len(data))})
        with urllib.request.urlopen(req, timeout=900) as r:
            return json.load(r)

    try:
        d = retry(upload, "上传 " + name)
        print("    已上传:", d["name"], "%.1f MB" % (d["size"] / 1048576))
    except Exception as e:
        print("    上传失败:", name, str(e)[:120])
        failed.append(name)

if failed:
    print("    有资产未上传成功：", ", ".join(failed))
    print("    重试：./scripts/release.sh --skip-build（已上传的会自动跳过）")
    sys.exit(1)
PY
  RELEASED=1
else
  warn "跳过 GitHub Release（无 token）"
fi

# ---------------------------------------------------------------- 6. 仓库清单 update.json（新渠道）
# 只有 Release 建成功才生成清单：apkUrl 指向本次 Release 的资产。
if [ "${RELEASED:-0}" = 1 ]; then
  say "生成仓库清单 update.json（新渠道）"
  python3 - "$VERSION" "$CODE" "$NOTE" "$SHA_NORMAL" "$SHA_PYTHON" <<'PY'
import json, sys
version, code, note, sha_normal, sha_python = sys.argv[1], sys.argv[2], sys.argv[3], sys.argv[4], sys.argv[5]
base = "https://github.com/Xboy1101/SRTV/releases/download/v%s" % version
manifest = {
    "versionCode": int(code),
    "versionName": version,
    "forceUpdate": False,
    "releaseNote": note,
    "apkUrl": base + "/StarRiverTV-v%s-release-universal.apk" % version,
    "sha256": sha_normal,
    "apks": {
        "universalGenericNormal": {
            "url": base + "/StarRiverTV-v%s-release-universal.apk" % version,
            "sha256": sha_normal,
        },
        "universalGenericPython": {
            "url": base + "/StarRiverTV-v%s-release-universal-python.apk" % version,
            "sha256": sha_python,
        },
    },
}
with open("update.json", "w", encoding="utf-8") as f:
    json.dump(manifest, f, ensure_ascii=False, indent=1)
    f.write("\n")
print("    已生成 update.json（versionCode %s）" % code)
PY
  grep -q "\"versionCode\": $CODE" update.json || die "update.json 生成异常"
  grep -q "https://github.com/Xboy1101/SRTV/releases/download/v$VERSION/" update.json || die "update.json 的 apkUrl 不是 SRTV Release 地址"
  git add update.json
  if [ -n "$(git status --porcelain -- update.json)" ]; then
    git -c user.name=opt -c user.email=opt@local commit -q -m "chore(update): update.json for v$VERSION" || die "update.json 提交失败"
    git push srtv main || die "update.json 推送到 srtv 失败，手动执行：git push srtv main，然后刷新 jsDelivr 缓存"
    ok "清单已提交并推送到 SRTV"
  else
    warn "update.json 无变化，跳过提交（重跑同版本会走到这里）"
  fi
else
  warn "Release 未创建，跳过生成仓库清单 update.json"
  warn "补建 Release 后手动执行：./scripts/release.sh --skip-build"
fi

# ---------------------------------------------------------------- 7. 刷新 jsDelivr 缓存
# 清单走 @main 分支，jsDelivr 对分支文件缓存 12 小时；不 purge 的话客户端最多 12 小时
# 后才看到新清单。purge 失败只影响生效速度（旧清单仍合法），只警告不中断。
say "刷新 jsDelivr 缓存（清单）"
purged=0
for i in 1 2 3; do
  if curl -sS --max-time 30 "https://purge.jsdelivr.net/gh/Xboy1101/SRTV@main/update.json" | grep -q '"status": "finished"'; then
    purged=1
    break
  fi
  sleep 5
done
[ "$purged" = 1 ] && ok "jsDelivr 缓存已刷新" || warn "jsDelivr purge 失败（限流或网络），新清单最多 12 小时后生效；可手动访问 https://www.jsdelivr.com/tools/purge 再试"

# ---------------------------------------------------------------- 8. 校验
say "校验对外地址"
for u in "$PUBLIC/StarRiverTV-v$VERSION-release-universal.apk" \
         "$PUBLIC/StarRiverTV-v$VERSION-release-universal-python.apk" \
         "$PUBLIC/update.json" ; do
  code=$(curl -sS -o /dev/null -L --max-time 120 -w '%{http_code}' "$u" 2>/dev/null || echo 000)
  [ "$code" = "200" ] && ok "$code  $u" || die "$code  $u"
done
code=$(curl -sS -o /dev/null -L --max-time 120 -w '%{http_code}' "$PUBLIC/" 2>/dev/null || echo 000)
[ "$code" = "200" ] && ok "$code  $PUBLIC/" || warn "$code  $PUBLIC/"

# 新渠道：jsDelivr 清单（允许 purge 后短暂延迟，最多等 1 分钟）与 SRTV Release 资产
manifest_ok=0
for i in 1 2 3; do
  code=$(curl -sS -o /tmp/release-manifest.json -L --max-time 60 -w '%{http_code}' "https://cdn.jsdelivr.net/gh/Xboy1101/SRTV@main/update.json" 2>/dev/null || echo 000)
  if [ "$code" = "200" ] && grep -q "\"versionCode\": $CODE" /tmp/release-manifest.json; then
    manifest_ok=1
    break
  fi
  [ "$i" -lt 3 ] && sleep 20
done
[ "$manifest_ok" = 1 ] && ok "200  jsDelivr update.json（versionCode $CODE）" || warn "jsDelivr 清单仍未更新（缓存未刷新），最多 12 小时后生效"
for u in "https://github.com/Xboy1101/SRTV/releases/download/v$VERSION/StarRiverTV-v$VERSION-release-universal.apk" \
         "https://github.com/Xboy1101/SRTV/releases/download/v$VERSION/StarRiverTV-v$VERSION-release-universal-python.apk" ; do
  code=$(curl -sS -o /dev/null -I --max-time 60 -w '%{http_code}' "$u" 2>/dev/null || echo 000)
  [ "$code" = "302" ] && ok "$code  $u" || die "$code  $u"
done

printf "\n\033[1;32m发布完成：v%s（versionCode %s）\033[0m\n" "$VERSION" "$CODE"
printf "  下载页   %s/\n" "$PUBLIC"
printf "  清单     https://cdn.jsdelivr.net/gh/Xboy1101/SRTV@main/update.json\n"
printf "  Release  https://github.com/%s/releases/tag/v%s\n" "$GH_RELEASE_REPO" "$VERSION"
printf "  标准版   %s  %s 字节  %s\n" "$NORMAL" "$SIZE_NORMAL" "${SHA_NORMAL:0:16}…"
printf "  Python版 %s  %s\n" "$PYTHON" "${SHA_PYTHON:0:16}…"
