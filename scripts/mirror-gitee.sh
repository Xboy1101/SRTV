#!/usr/bin/env bash
# =============================================================================
# 把当前仓库的 main 与全部 tag 镜像到 Gitee（一次性同步 / 发版后补救用）
#
#   ./scripts/mirror-gitee.sh            # 常规推送（Gitee 落后时用）
#   ./scripts/mirror-gitee.sh --force    # 强推（首次同步、或两边历史毫无关系时）
#
# 前置：远程已配置且凭据可用（Gitee 私人令牌写进 ~/.git-credentials，见 AGENTS.md）
#   git remote add gitee https://gitee.com/<用户名>/<仓库>.git
# =============================================================================
set -euo pipefail

cd "$(cd "$(dirname "$0")/.." && pwd)"
REMOTE="${GITEE_REMOTE:-gitee}"
MODE="${1:-}"

if ! git remote get-url "$REMOTE" >/dev/null 2>&1; then
  echo "✗ 没有配置远程 $REMOTE。先执行：" >&2
  echo "    git remote add $REMOTE https://gitee.com/<用户名>/<仓库>.git" >&2
  exit 1
fi

echo "==> 源   : $(git remote get-url origin 2>/dev/null || echo '(未配置)')"
echo "==> 目标 : $(git remote get-url "$REMOTE")"
echo "==> HEAD : $(git rev-parse --short HEAD)  $(git log --oneline -1 --format=%s)"

# tag 由 GitHub Release API 在远端创建，先取回本地
git fetch -q origin --tags 2>/dev/null || true

# 提示：两边历史若无共同祖先（例如目标是另建的仓库），普通推送会被拒，需 --force
if git ls-remote --exit-code "$REMOTE" HEAD >/dev/null 2>&1; then
  echo "==> 目标仓库已有内容；若推送被拒（历史不同），改用：$0 --force"
else
  echo "==> 目标仓库为空"
fi

if [ "$MODE" = "--force" ]; then
  echo "==> 强制推送 main 与 tag"
  git push --force "$REMOTE" main --tags
else
  echo "==> 推送 main 与 tag（被拒说明历史不同，改用 --force）"
  git push "$REMOTE" main --tags
fi

echo
echo "✓ 完成。检查："
echo "    git ls-remote $(git remote get-url "$REMOTE") | head"
