#!/usr/bin/env bash
# =============================================================================
# 星河TV 一键发布
#
#   ./scripts/release.sh "本次更新说明"
#   ./scripts/release.sh "本次更新说明" --skip-build   # 复用已有 APK，只做发布动作
#
# 依次完成（发版目标是上游 Xboy1101/starriver-tv；SRTV 仓库只作代码
#   审核与修复，发版一律走上游）：
#   1. 构建 normal + python 两个变体（正式签名）
#   2. 归档到 release/ 和 im/deliverables/
#   3. 上传到自建服务器 http://8.137.59.94/apk/
#   4. 重建 update.json（应用内更新用；apkUrl 指向上游 Release 资产）
#   5. 更新下载页 index.html（版本/大小/SHA-256/更新记录）
#   6. git 提交并推送到 origin（上游 starriver-tv 的 main）
#   7. 建上游 GitHub Release 并上传两个 APK + update.json（清单资产）
#   8. 校验所有对外地址
#
# 依赖：gradle/jdk/sdk 走 .buildenv；GitHub token 从 ~/.git-credentials 或
#       GITHUB_TOKEN 环境变量读取（不写进仓库），且须有 Xboy1101/starriver-tv 的 Release 写权限
#       （公开仓库用 public_repo 权限即可）。
# 签名凭据不写进脚本：环境变量优先，否则读 keystore/signing.env（gitignore），
#       详见 docs/SIGNING.md。keystore 密码已轮换，旧密码作废。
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
GH_REPO="Xboy1101/starriver-tv"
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
  # 签名凭据不写死在本脚本里：仓库是公开的。优先级 环境变量 > keystore/signing.env
  # （后者被 .gitignore 的 /keystore/ 忽略，绝不入库）
  if [ -z "${YIWANTV_RELEASE_STORE_PASSWORD:-}" ] && [ -f "$REPO/keystore/signing.env" ]; then
    set -a; . "$REPO/keystore/signing.env"; set +a
  fi
  [ -n "${YIWANTV_RELEASE_STORE_PASSWORD:-}" ] || die "缺少签名凭据：请在 keystore/signing.env 或环境变量里提供 YIWANTV_RELEASE_*（详见 docs/SIGNING.md）"
  export YIWANTV_RELEASE_STORE_FILE="${YIWANTV_RELEASE_STORE_FILE:-$REPO/keystore/starriver-release.jks}"
  export YIWANTV_RELEASE_KEY_ALIAS="${YIWANTV_RELEASE_KEY_ALIAS:-starriver}"
  export YIWANTV_RELEASE_KEY_PASSWORD="${YIWANTV_RELEASE_KEY_PASSWORD:-$YIWANTV_RELEASE_STORE_PASSWORD}"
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
say "上传到自建服务器"
SSH_OPTS=(-i "$SSH_KEY" -P "$SSH_PORT" -o StrictHostKeyChecking=no -o UserKnownHostsFile=/dev/null)
SSH_CMD=(ssh -i "$SSH_KEY" -p "$SSH_PORT" -o StrictHostKeyChecking=no -o UserKnownHostsFile=/dev/null "$SERVER")
scp "${SSH_OPTS[@]}" "$NORMAL" "$PYTHON" "$SERVER:$APK_DIR/" >/dev/null
"${SSH_CMD[@]}" "cd $APK_DIR && chown www:www * && chmod a+r *" >/dev/null
ok "两个 APK 已上传"

say "重建 update.json（应用内更新清单）"
"${SSH_CMD[@]}" "python3 /root/apk-update-json.py '$NOTE' --code $CODE" > /tmp/release-update.json
grep -q "\"versionCode\": $CODE" /tmp/release-update.json || die "update.json 生成异常"
ok "update.json 已更新（versionCode $CODE）"

# 仓库根目录的 update.json：APK 指向 GitHub Release 资产（HTTPS）。
# 主渠道 jsDelivr 读它（cdn.jsdelivr.net/gh/<repo>@main/update.json），
# 兜底渠道读 Release 的 latest/download/update.json（同一个文件，作为资产上传）。
# 自建服务器那份仍是 http://8.137.59.94（内网/离线可用），应用只查两条 HTTPS 渠道。
say "生成仓库根 update.json（HTTPS 渠道用）"
python3 - "$NORMAL" "$PYTHON" "$CODE" "$VERSION" "$NOTE" "$GH_REPO" > update.json <<'PYJSON'
import hashlib, json, os, sys

normal, python_apk, code, version, note, repo = sys.argv[1:7]
base = "https://github.com/%s/releases/download/v%s/" % (repo, version)


def sha(p):
    h = hashlib.sha256()
    with open(p, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


apks = {
    "universalGenericNormal": {"url": base + os.path.basename(normal), "sha256": sha(normal)},
    "universalGenericPython": {"url": base + os.path.basename(python_apk), "sha256": sha(python_apk)},
}
info = {
    "versionCode": int(code),
    "versionName": version,
    "forceUpdate": False,
    "releaseNote": note,
    "apkUrl": apks["universalGenericNormal"]["url"],
    "sha256": apks["universalGenericNormal"]["sha256"],
    "apks": apks,
}
sys.stdout.write(json.dumps(info, ensure_ascii=False, indent=1))
PYJSON
[ -s update.json ] || die "仓库根 update.json 生成失败"
ok "仓库根 update.json 已生成（versionCode $CODE）"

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
# 推送到 origin（上游）：先默认协议，失败退回 HTTP/1.1 再试（GitHub 偶发 "Error in the HTTP2 framing layer"）
push_ok=0
push_log=$(mktemp)
for attempt in 1 2 3; do
  if git push origin main >"$push_log" 2>&1; then push_ok=1; break; fi
  if git -c http.version=HTTP/1.1 push origin main >"$push_log" 2>&1; then push_ok=1; break; fi
  [ "$attempt" -lt 3 ] && sleep 5
done
if [ "$push_ok" = 1 ]; then
  ok "已推送 origin main"
  PUSHED=1
  # jsDelivr 对 @main 有缓存（可达数小时）：推完立刻请求刷新，否则应用查到的还是旧清单。
  # purge 接口返回 JSON 带 "status": "finished" 才算成功；失败只影响生效速度，只警告不中断。
  purged=0
  for i in 1 2 3; do
    if curl -fsS --max-time 25 "https://purge.jsdelivr.net/gh/$GH_REPO@main/update.json" 2>/dev/null | grep -q '"status": "finished"'; then
      purged=1
      break
    fi
    [ "$i" -lt 3 ] && sleep 5
  done
  [ "$purged" = 1 ] && ok "jsDelivr 缓存已刷新" || warn "jsDelivr 缓存刷新失败（清单可能延迟数小时才生效）"
else
  PUSHED=0
  warn "推送失败，最后一次错误："
  tail -5 "$push_log" | sed 's/^/    /'
  warn "网络类错误（HTTP2 framing / connection reset）直接重跑 git push origin main 即可；凭据失效才需要换 token"
fi
rm -f "$push_log"

# ---------------------------------------------------------------- 5. GitHub Release
if [ "${PUSHED:-1}" != 1 ]; then
  # 代码没推上去就建 Release，tag 会落在远端当时还停着的旧 HEAD 上（v2.3.4 踩过：tag 指到了 v2.3.3 的提交）
  warn "代码未推送成功，跳过创建 GitHub Release（否则 tag 会指向旧提交）"
  warn "补推后手动执行：./scripts/release.sh --skip-build  或在 GitHub 上手工建 Release"
elif [ -n "$TOKEN" ]; then
  say "创建 GitHub Release v$VERSION"
  python3 - "$TOKEN" "$GH_REPO" "$VERSION" "$NOTE" "$NORMAL" "$PYTHON" "$REPO/update.json" <<'PY'
import json, os, socket, sys, time, urllib.error, urllib.parse, urllib.request

token, repo, version, note, normal, python_apk, manifest = sys.argv[1:8]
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
            # 404/422 这类确定性错误重试不可能成功，白等 50 秒；直接抛出交给调用方判断
            raise
        except Exception as e:                      # URLError / ssl / socket / DNS 抖动才重试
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
for path in (normal, python_apk, manifest):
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
            "Content-Type": ("application/json" if name.endswith(".json")
                             else "application/vnd.android.package-archive"),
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

# ---------------------------------------------------------------- 6. 校验
say "校验对外地址"
# 自建服务器刚上传的三个文件：非 200 即失败（上传成功后 404 说明服务端有问题）
for u in "$PUBLIC/StarRiverTV-v$VERSION-release-universal.apk" \
         "$PUBLIC/StarRiverTV-v$VERSION-release-universal-python.apk" \
         "$PUBLIC/update.json" ; do
  code=$(curl -sS -o /dev/null -L --max-time 120 -w '%{http_code}' "$u" 2>/dev/null || echo 000)
  [ "$code" = "200" ] && ok "$code  $u" || die "$code  $u"
done
code=$(curl -sS -o /dev/null -L --max-time 120 -w '%{http_code}' "$PUBLIC/" 2>/dev/null || echo 000)
[ "$code" = "200" ] && ok "$code  $PUBLIC/" || warn "$code  $PUBLIC/"

# 上游渠道：代码推成功才校验 jsDelivr 清单（允许 purge 后短暂延迟，最多等 1 分钟）；
# Release 建成功才校验上游 Release 资产（GitHub 下载地址应 302 跳转到对象存储）
if [ "${PUSHED:-0}" = 1 ]; then
  manifest_ok=0
  for i in 1 2 3; do
    code=$(curl -sS -o /tmp/release-manifest.json -L --max-time 60 -w '%{http_code}' "https://cdn.jsdelivr.net/gh/$GH_REPO@main/update.json" 2>/dev/null || echo 000)
    if [ "$code" = "200" ] && grep -q "\"versionCode\": $CODE" /tmp/release-manifest.json; then
      manifest_ok=1
      break
    fi
    [ "$i" -lt 3 ] && sleep 20
  done
  [ "$manifest_ok" = 1 ] && ok "200  jsDelivr update.json（versionCode $CODE）" || warn "jsDelivr 清单仍未更新（缓存未刷新），最多 12 小时后生效"
fi
if [ "${RELEASED:-0}" = 1 ]; then
  for u in "https://github.com/$GH_REPO/releases/download/v$VERSION/StarRiverTV-v$VERSION-release-universal.apk" \
           "https://github.com/$GH_REPO/releases/download/v$VERSION/StarRiverTV-v$VERSION-release-universal-python.apk" ; do
    code=$(curl -sS -o /dev/null -I --max-time 60 -w '%{http_code}' "$u" 2>/dev/null || echo 000)
    [ "$code" = "302" ] && ok "$code  $u" || die "$code  $u"
  done
fi

printf "\n\033[1;32m发布完成：v%s（versionCode %s）\033[0m\n" "$VERSION" "$CODE"
printf "  下载页   %s/\n" "$PUBLIC"
printf "  Release  https://github.com/%s/releases/tag/v%s\n" "$GH_REPO" "$VERSION"
printf "  清单     https://cdn.jsdelivr.net/gh/%s@main/update.json\n" "$GH_REPO"
printf "  标准版   %s  %s 字节  %s\n" "$NORMAL" "$SIZE_NORMAL" "${SHA_NORMAL:0:16}…"
printf "  Python版 %s  %s\n" "$PYTHON" "${SHA_PYTHON:0:16}…"
