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
#   3. 上传到自建服务器（地址见 deploy.env，不在仓库里）
#   4. 重建 update.json（应用内更新用；GitHub 为兜底，若配置 GITEE_RELEASE_BASE_URL 则优先 Gitee 镜像）
#   5. 更新下载页 index.html（版本/大小/SHA-256/更新记录）
#   6. git 提交并推送到 origin（上游 starriver-tv 的 main）
#   7. 建上游 GitHub Release 并上传两个 APK + update.json（清单资产）
#   8. 镜像代码到 Gitee（main + tags，失败只警告；补推用 scripts/mirror-gitee.sh）
#   9. 同步 Gitee Release 附件（同 tag Release + 两个 APK；代码镜像未成功时另同步
#      update.json 到 Gitee main；令牌读环境变量 GITEE_TOKEN，没设或失败只警告不阻断）
#  10. 校验所有对外地址
#
# 依赖：gradle/jdk/sdk 走 .buildenv；GitHub token 从 ~/.git-credentials 或
#       GITHUB_TOKEN 环境变量读取（不写进仓库），且须有 Xboy1101/starriver-tv 的 Release 写权限
#       （公开仓库用 public_repo 权限即可）。
# 签名凭据不写进脚本：环境变量优先，否则读 keystore/signing.env（gitignore），
#       详见 docs/SIGNING.md。keystore 密码已轮换，旧密码作废。
# 部署配置（服务器地址/端口/账号/私钥路径/本机工具链路径）同样不写进脚本：
#       环境变量优先，否则读 deploy.env（gitignore，模板见 deploy.env.example）。
# =============================================================================
set -euo pipefail

REPO="$(cd "$(dirname "$0")/.." && pwd)"

# 部署配置（服务器地址/端口/账号/私钥路径/本机工具链路径）不写死在本脚本里：
# 仓库是公开的，写死等于公开自己的发版基础设施。优先级：环境变量 > deploy.env
DEPLOY_ENV="${DEPLOY_ENV:-$REPO/deploy.env}"
if [ -f "$DEPLOY_ENV" ]; then
  # 保存调用方显式传入的环境变量；deploy.env 只补缺省值，不能覆盖 CI/命令行注入值。
  declare -A _PRESET_DEPLOY_ENV=()
  _DEPLOY_ENV_KEYS=(
    DEPLOY_HOST DEPLOY_PORT DEPLOY_USER DEPLOY_KEY DEPLOY_APK_DIR DEPLOY_UPDATE_SCRIPT
    PUBLIC_BASE DELIVER_DIR APK_INDEX_HTML BUILD_JAVA_HOME BUILD_ANDROID_HOME
    BUILD_GRADLE_USER_HOME GRADLE_BIN KNOWN_HOSTS_FILE GITHUB_TOKEN GITEE_RELEASE_BASE_URL GH_REPO
    GITEE_REPO GITEE_REMOTE SYNC_GITEE GITEE_TOKEN
  )
  for _key in "${_DEPLOY_ENV_KEYS[@]}"; do
    if [[ ${!_key+x} ]]; then _PRESET_DEPLOY_ENV["$_key"]="${!_key}"; fi
  done
  set -a
  # shellcheck disable=SC1090
  . "$DEPLOY_ENV"
  set +a
  for _key in "${_DEPLOY_ENV_KEYS[@]}"; do
    if [[ ${_PRESET_DEPLOY_ENV[$_key]+x} ]]; then
      printf -v "$_key" '%s' "${_PRESET_DEPLOY_ENV[$_key]}"
      export "$_key"
    fi
  done
  unset _PRESET_DEPLOY_ENV _DEPLOY_ENV_KEYS _key
fi

require_cfg() {  # require_cfg 变量名 说明
  local name="$1" desc="$2"
  if [ -z "${!name:-}" ]; then
    printf '\n缺少部署配置 %s（%s）。\n请在 %s 里配置（模板见 deploy.env.example，该文件不进仓库），\n或直接用同名环境变量传入。\n' \
      "$name" "$desc" "$DEPLOY_ENV" >&2
    exit 1
  fi
}

require_cfg DEPLOY_HOST        '发布服务器地址'
require_cfg DEPLOY_KEY         'SSH 私钥路径'
require_cfg DEPLOY_APK_DIR     '服务器上的 APK 目录'
require_cfg PUBLIC_BASE        '对外下载页根地址'
require_cfg DELIVER_DIR        'APK 归档目录'
require_cfg APK_INDEX_HTML     '下载页源文件'

SERVER="${DEPLOY_USER:-root}@$DEPLOY_HOST"
SSH_PORT="${DEPLOY_PORT:-22}"
SSH_KEY="$DEPLOY_KEY"
APK_DIR="$DEPLOY_APK_DIR"
PUBLIC="$PUBLIC_BASE"
UPDATE_SCRIPT="${DEPLOY_UPDATE_SCRIPT:-/root/apk-update-json.py}"
GH_REPO="${GH_REPO:-Xboy1101/starriver-tv}"
DELIVER="$DELIVER_DIR"

BUILD_ENV=(
  "JAVA_HOME=${BUILD_JAVA_HOME:-}"
  "ANDROID_HOME=${BUILD_ANDROID_HOME:-}"
  "GRADLE_USER_HOME=${BUILD_GRADLE_USER_HOME:-}"
)
GRADLE="${GRADLE_BIN:-}"

say()  { printf "\n\033[1;34m==> %s\033[0m\n" "$*"; }
ok()   { printf "    \033[32m✓\033[0m %s\n" "$*"; }
warn() { printf "    \033[33m!\033[0m %s\n" "$*"; }
die()  { printf "\n\033[31m✗ %s\033[0m\n" "$*" >&2; exit 1; }

# 参数可按任意顺序传入，避免 --skip-build 被误当成发布说明。
NOTE=""
SKIP_BUILD=0
for arg in "$@"; do
  case "$arg" in
    --skip-build) SKIP_BUILD=1 ;;
    --*) die "未知参数：$arg" ;;
    *)
      [ -z "$NOTE" ] || die "只能提供一段发布说明"
      NOTE="$arg"
      ;;
  esac
done

# ---------------------------------------------------------------- 0. 前置检查
cd "$REPO"
[ -n "$NOTE" ] || die "用法：./scripts/release.sh \"本次更新说明\" [--skip-build]"

VERSION=$(grep -oP 'appVersionName = "\K[0-9.]+' app/build.gradle | head -1)
CODE=$(grep -oP 'appVersionCode = \K[0-9]+' app/build.gradle | head -1)
[ -n "$VERSION" ] && [ -n "$CODE" ] || die "读不到版本号（app/build.gradle）"

say "发布星河TV v$VERSION（versionCode $CODE）"

git rev-parse --is-inside-work-tree >/dev/null 2>&1 || die "当前目录不是 Git 工作树"
BRANCH=$(git branch --show-current)
[ "$BRANCH" = "main" ] || die "当前分支是 '$BRANCH'，发布脚本只允许从 main 分支发版。"
if [ -n "$(git status --porcelain)" ]; then
  git status --short >&2
  die "工作区不干净。请先提交/暂存/清理现有改动，再执行发布；脚本不会自动提交无关文件。"
fi

# GitHub token
TOKEN="${GITHUB_TOKEN:-}"
if [ -z "$TOKEN" ] && [ -f "$HOME/.git-credentials" ]; then
  TOKEN=$(grep -oP 'https://[^:]+:\K[^@]+(?=@github\.com)' "$HOME/.git-credentials" | head -1 || true)
fi
[ -n "$TOKEN" ] || die "缺少 GitHub token：应用内更新的清单指向 GitHub Release 资产；跳过 Release 会发布一个无法下载的更新版本。请设置 GITHUB_TOKEN 或配置 ~/.git-credentials。"

# ---------------------------------------------------------------- 1. 构建
if [ "$SKIP_BUILD" = "0" ]; then
  require_cfg BUILD_JAVA_HOME 'JDK 路径'
  require_cfg BUILD_ANDROID_HOME 'Android SDK 路径'
  require_cfg BUILD_GRADLE_USER_HOME 'Gradle 用户目录'
  require_cfg GRADLE_BIN 'gradle 可执行文件'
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

# 配置 Gitee 主源时确认同 tag、同文件名的 Release 附件最终存在，避免 update.json
# 指向 404。附件有两条到达路径，二选一即可：
#   a) 已手工预传（此处预检 200）；
#   b) 设了 GITEE_TOKEN，第 5.6 步会自动建 Release 并上传附件（预检缺失只警告）。
# 两条都没有才 die：清单会把 Gitee 写成主源却永远 404。
if [ -n "${GITEE_RELEASE_BASE_URL:-}" ]; then
  case "$GITEE_RELEASE_BASE_URL" in
    https://gitee.com/*/releases/download|https://gitee.com/*/releases/download/) ;;
    *) die "GITEE_RELEASE_BASE_URL 必须是 HTTPS Gitee Release 下载前缀，且以 /releases/download 结束" ;;
  esac
  GITEE_BASE="${GITEE_RELEASE_BASE_URL%/}/v$VERSION"
  for name in "$(basename "$NORMAL")" "$(basename "$PYTHON")"; do
    u="$GITEE_BASE/$name"
    code=$(curl -sS -o /dev/null -I -L --max-time 60 -w '%{http_code}' "$u" 2>/dev/null || echo 000)
    if [ "$code" = "200" ]; then
      ok "$code  $u"
    elif [ -n "${GITEE_TOKEN:-}" ]; then
      warn "$code  $u（附件尚不存在，第 5.6 步将用 GITEE_TOKEN 自动上传）"
    else
      die "$code  $u（未预传附件且未设 GITEE_TOKEN 自动上传：请预传、设 GITEE_TOKEN，或取消 GITEE_RELEASE_BASE_URL）"
    fi
  done
fi

# ---------------------------------------------------------------- 2. 上传服务器
say "上传到自建服务器"
# SSH 主机指纹必须在 known_hosts 中预先核验；禁用校验会允许中间人替换上传的 APK/清单。
# 主机指纹校验保持开启（不用 StrictHostKeyChecking=no）；但本机 passwd 家目录不存在，
# ssh 默认的 ~/.ssh/known_hosts 路径落空，故显式指定文件位置。
KNOWN_HOSTS_FILE="${KNOWN_HOSTS_FILE:-$HOME/.ssh/known_hosts}"
SSH_OPTS=(-i "$SSH_KEY" -P "$SSH_PORT" -o BatchMode=yes -o UserKnownHostsFile="$KNOWN_HOSTS_FILE")
SSH_CMD=(ssh -i "$SSH_KEY" -p "$SSH_PORT" -o BatchMode=yes -o UserKnownHostsFile="$KNOWN_HOSTS_FILE" "$SERVER")
scp "${SSH_OPTS[@]}" "$NORMAL" "$PYTHON" "$SERVER:$APK_DIR/" >/dev/null
# 只修改本次上传的 APK，绝不对整个目录使用通配符 chown/chmod。
REMOTE_NORMAL_PATH=$(printf '%q' "$APK_DIR/$(basename "$NORMAL")")
REMOTE_PYTHON_PATH=$(printf '%q' "$APK_DIR/$(basename "$PYTHON")")
"${SSH_CMD[@]}" "chown www:www -- $REMOTE_NORMAL_PATH $REMOTE_PYTHON_PATH && chmod a+r -- $REMOTE_NORMAL_PATH $REMOTE_PYTHON_PATH" >/dev/null
ok "两个 APK 已上传"

say "重建 update.json（应用内更新清单）"
# Base64 后再进入远端 shell，发布说明中的单引号/换行/命令符不会变成 shell 代码。
NOTE_B64=$(printf '%s' "$NOTE" | base64 | tr -d '\r\n')
REMOTE_UPDATE_SCRIPT=$(printf '%q' "$UPDATE_SCRIPT")
"${SSH_CMD[@]}" "python3 $REMOTE_UPDATE_SCRIPT \"\$(printf '%s' '$NOTE_B64' | base64 -d)\" --code $CODE" > /tmp/release-update.json
grep -q "\"versionCode\": $CODE" /tmp/release-update.json || die "update.json 生成异常"
ok "update.json 已更新（versionCode $CODE）"

# 仓库根目录的 update.json：GitHub Release 作为兜底；可用 GITEE_RELEASE_BASE_URL 配置 Gitee Release 镜像。
# GITEE_RELEASE_BASE_URL 只填到 /releases/download，不带 tag 与文件名；本脚本自动追加 /v<版本>/<APK 文件名>。
# 主渠道 jsDelivr 读取该清单，GitHub Release 的 update.json 是清单自身的兜底地址。
say "生成仓库根 update.json（HTTPS 渠道用）"
python3 - "$NORMAL" "$PYTHON" "$CODE" "$VERSION" "$NOTE" "$GH_REPO" > update.json <<'PYJSON'
import hashlib, json, os, sys

normal, python_apk, code, version, note, repo = sys.argv[1:7]
base = "https://github.com/%s/releases/download/v%s/" % (repo, version)
gitee_base = os.environ.get("GITEE_RELEASE_BASE_URL", "").strip().rstrip("/")


def sha(p):
    h = hashlib.sha256()
    with open(p, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def asset(path):
    filename = os.path.basename(path)
    github_url = base + filename
    item = {"url": github_url, "sha256": sha(path)}
    if gitee_base:
        # 配置 Gitee 后将其作为主源，GitHub 作为备用；客户端对所有来源校验同一个 SHA-256。
        item["url"] = gitee_base + "/v%s/%s" % (version, filename)
        item["mirrors"] = [github_url]
    return item


apks = {
    "universalGenericNormal": asset(normal),
    "universalGenericPython": asset(python_apk),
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
python3 - "$VERSION" "$SIZE_NORMAL" "$SHA_NORMAL" "$NOTE" "$CODE" "$APK_INDEX_HTML" <<'PY'
import html, re, sys
version, size, sha, note, code = sys.argv[1], sys.argv[2], sys.argv[3], sys.argv[4], sys.argv[5]
safe_note = html.escape(note, quote=True)
p = sys.argv[6]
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
        s = s.replace(marker, marker + "\n    <b>v%s</b> %s<br>" % (version, safe_note), 1)
    else:
        s = s.replace("<h2>更新记录</h2>\n",
                      "<h2>更新记录</h2>\n    <b>v%s</b> %s<br>\n" % (version, safe_note), 1)
    open(p, "w", encoding="utf-8").write(s)
    print("    已更新为 v%s" % version)
else:
    print("    下载页已是 v%s，跳过" % version)
PY
scp "${SSH_OPTS[@]}" "$APK_INDEX_HTML" "$SERVER:$APK_DIR/index.html" >/dev/null
"${SSH_CMD[@]}" "chown www:www $APK_DIR/index.html && chmod a+r $APK_DIR/index.html" >/dev/null
ok "下载页已更新"

# ---------------------------------------------------------------- 4. 提交推送
say "提交并推送到 GitHub"
# 仅提交本脚本生成的应用内更新清单，不把构建机上的其他新文件误带进发布提交。
git add -- update.json
if [ -n "$(git diff --cached --name-only)" ]; then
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
  warn "补推后用相同更新说明重跑：./scripts/release.sh \"本次更新说明\" --skip-build，或在 GitHub 上手工建 Release"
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
        print("    可稍后重试：./scripts/release.sh \"本次更新说明\" --skip-build")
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
    print("    重试：./scripts/release.sh \"本次更新说明\" --skip-build（已上传的会自动跳过）")
    sys.exit(1)
PY
  RELEASED=1
else
  warn "跳过 GitHub Release（无 token）"
fi

# ---------------------------------------------------------------- 5.5 镜像代码到 Gitee
# 注意：这一步镜像的是**源码与 tag**，与上面 GITEE_RELEASE_BASE_URL 的 APK 附件下载无关。
# GitHub 是权威源（jsDelivr 清单与 Release 资产都指向它），Gitee 代码镜像失败不阻断发版。
GITEE_OK=0
GITEE_REMOTE="${GITEE_REMOTE:-gitee}"
if [ "${SYNC_GITEE:-1}" = 1 ] && git remote get-url "$GITEE_REMOTE" >/dev/null 2>&1; then
  say "镜像代码到 Gitee"
  # Release 的 tag 是 GitHub API 在远端建的，先取回本地才能一起镜像
  git fetch -q origin --tags 2>/dev/null || true
  gitee_log=$(mktemp)
  for attempt in 1 2 3; do
    if git push "$GITEE_REMOTE" main --tags >"$gitee_log" 2>&1; then GITEE_OK=1; break; fi
    if git -c http.version=HTTP/1.1 push "$GITEE_REMOTE" main --tags >"$gitee_log" 2>&1; then GITEE_OK=1; break; fi
    [ "$attempt" -lt 3 ] && sleep 5
  done
  if [ "$GITEE_OK" = 1 ]; then
    ok "已镜像 Gitee（main + tags）"
  else
    warn "Gitee 代码镜像失败（不影响本次发版，GitHub 已推送）："
    tail -4 "$gitee_log" | sed 's/^/    /'
    warn "修好后补推：./scripts/mirror-gitee.sh"
  fi
  rm -f "$gitee_log"
elif [ "${SYNC_GITEE:-1}" != 1 ]; then
  warn "SYNC_GITEE=0，本次跳过 Gitee 代码镜像"
else
  warn "未配置远程 $GITEE_REMOTE，跳过 Gitee 代码镜像（见 scripts/mirror-gitee.sh）"
fi

# ---------------------------------------------------------------- 5.6 Gitee Release 附件同步
# 同步 update.json 到 Gitee 镜像仓库 main，并建同 tag Release 传两个 APK，
# App 下载候选含 Gitee 源（国内直连，顺序见 UpdateMirrors）。
# 令牌只从环境变量 GITEE_TOKEN 读（不进仓库、不进 deploy.env，须有 projects 权限）；
# 没设或任何一步失败都只警告不阻断：GitHub 主渠道已完成，Gitee 滞后/缺失时
# App 对 Gitee 地址拿到 404 会自动切 GitHub 直连/加速镜像。
say "同步 Gitee 镜像（国内下载加速）"
if [ -z "${GITEE_TOKEN:-}" ]; then
  warn "未设 GITEE_TOKEN，跳过 Gitee 同步（App 仍可走 GitHub 直连/加速镜像）"
elif [ "${RELEASED:-0}" != 1 ]; then
  warn "GitHub Release 未完成，跳过 Gitee 同步"
else
  GITEE_REPO="${GITEE_REPO:-xboy1101/starriver-tv}" GITEE_CODE_MIRRORED="${GITEE_OK:-0}" \
  python3 - "$VERSION" "$NOTE" "$NORMAL" "$PYTHON" "$REPO/update.json" <<'PY' \
    || warn "Gitee 同步失败（不阻断发布；可稍后手工同步 update.json 与 Release 附件）"
import base64, json, os, sys, urllib.error, urllib.parse, urllib.request, uuid

version, note, normal, python_apk, manifest = sys.argv[1:6]
token = os.environ["GITEE_TOKEN"]
repo = os.environ.get("GITEE_REPO", "xboy1101/starriver-tv")
api = "https://gitee.com/api/v5/repos/" + repo


def call(method, path, form=None, timeout=120):
    url = api + path + "?" + urllib.parse.urlencode({"access_token": token})
    data = urllib.parse.urlencode(form).encode() if form is not None else None
    req = urllib.request.Request(url, data=data, method=method, headers=(
        {"Content-Type": "application/x-www-form-urlencoded"} if data else {}))
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            return r.status, json.load(r)
    except urllib.error.HTTPError as e:
        return e.code, {}


# 1. update.json 同步到 main（App 的 Gitee 清单兜底渠道读 raw/main/update.json）
if os.environ.get("GITEE_CODE_MIRRORED") == "1":
    print("    Gitee 代码镜像已推送 main，update.json 随代码到达，跳过 API 同步（避免在 Gitee main 上产生分叉提交）")
else:
    content_b64 = base64.b64encode(open(manifest, "rb").read()).decode()
    status, cur = call("GET", "/contents/update.json?ref=main")
    if status == 200 and cur.get("sha"):
        status, _ = call("PUT", "/contents/update.json", {
            "content": content_b64, "sha": cur["sha"], "branch": "main",
            "message": "update.json v%s (mirror from GitHub)" % version})
    else:
        status, _ = call("POST", "/contents/update.json", {
            "content": content_b64, "branch": "main",
            "message": "update.json v%s (mirror from GitHub)" % version})
    if status not in (200, 201):
        print("    Gitee update.json 同步失败 HTTP", status)
        sys.exit(1)
    print("    Gitee update.json 已同步（v%s）" % version)

# 2. 同 tag Release（已存在则复用，只补缺失附件）
tag = "v" + version
status, rel = call("GET", "/releases/tags/" + tag)
if status != 200:
    status, rel = call("POST", "/releases", {
        "tag_name": tag, "name": "StarRiverTV " + tag, "body": note,
        "target_commitish": "main", "prerelease": "false"})
    if status not in (200, 201):
        print("    Gitee 创建 Release 失败 HTTP", status)
        sys.exit(1)
    print("    Gitee 已创建 Release", tag)
else:
    print("    Gitee Release 已存在，补传缺失的附件")

have = {a.get("name") for a in rel.get("assets", [])}
for path in (normal, python_apk):
    name = os.path.basename(path)
    if name in have:
        print("    Gitee 已存在，跳过:", name)
        continue
    boundary = "----gitee" + uuid.uuid4().hex
    payload = open(path, "rb").read()
    body = (("--%s\r\n" % boundary).encode()
            + ('Content-Disposition: form-data; name="file"; filename="%s"\r\n' % name).encode()
            + b"Content-Type: application/octet-stream\r\n\r\n" + payload
            + ("\r\n--%s--\r\n" % boundary).encode())
    url = (api + "/releases/%s/attach_files?" % rel["id"]
           + urllib.parse.urlencode({"access_token": token}))
    req = urllib.request.Request(url, data=body, method="POST", headers={
        "Content-Type": "multipart/form-data; boundary=" + boundary})
    try:
        with urllib.request.urlopen(req, timeout=900) as r:
            d = json.load(r)
        print("    Gitee 已上传:", d.get("name"), d.get("browser_download_url"))
    except Exception as e:
        print("    Gitee 上传失败:", name, str(e)[:120])
        sys.exit(1)
PY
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

# 自建站点上传成功不代表应用内更新通道完成；禁止在 GitHub push/Release 未完成时显示“发布完成”。
[ "${PUSHED:-0}" = 1 ] || die "自建下载站可能已更新，但 GitHub 代码/更新清单未推送成功；修复 origin push 后用相同发布说明和 --skip-build 重跑。"
[ "${RELEASED:-0}" = 1 ] || die "GitHub Release 未完成；修复 Release 上传问题后用相同发布说明和 --skip-build 重跑。"

printf "\n\033[1;32m发布完成：v%s（versionCode %s）\033[0m\n" "$VERSION" "$CODE"
printf "  下载页   %s/\n" "$PUBLIC"
printf "  Release  https://github.com/%s/releases/tag/v%s\n" "$GH_REPO" "$VERSION"
printf "  清单     https://cdn.jsdelivr.net/gh/%s@main/update.json\n" "$GH_REPO"
[ "${GITEE_OK:-0}" = 1 ] && printf "  代码镜像 %s\n" "$(git remote get-url "$GITEE_REMOTE" 2>/dev/null || echo '(未配置)')"
printf "  标准版   %s  %s 字节  %s\n" "$NORMAL" "$SIZE_NORMAL" "${SHA_NORMAL:0:16}…"
printf "  Python版 %s  %s\n" "$PYTHON" "${SHA_PYTHON:0:16}…"
