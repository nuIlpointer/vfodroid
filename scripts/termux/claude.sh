#!/data/data/com.termux/files/usr/bin/bash
# Termux 内の Debian で Claude Code を起動する。初回は Debian と Claude Code を入れる。
#   claude.sh              Claude Code を起動
#   claude.sh --setup      導入だけ行う
#   claude.sh --run CMD..  Debian 側でコマンドを実行 (動作確認用)
set -euo pipefail
. "$(dirname "${BASH_SOURCE[0]}")/env.sh"

in_debian() {
  # Termux のホームは同じパスで Debian からも見える。
  proot-distro login debian -- /bin/bash -lc 'cd "$1" && shift && exec "$@"' _ "$ROOT_DIR" "$@"
}

if ! proot-distro login debian -- /bin/true >/dev/null 2>&1; then
  proot-distro install debian
fi
if ! in_debian /bin/bash -c 'test -x /usr/local/bin/claude'; then
  in_debian /bin/bash -c 'apt-get update && DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends nodejs npm git ca-certificates ripgrep && npm install -g @anthropic-ai/claude-code'
fi

case "${1:-}" in
  --setup) in_debian claude --version ;;
  --run) shift; in_debian "$@" ;;
  *)
    in_debian claude --append-system-prompt \
      'Android スマホの Termux 内 Debian (proot) で動作中。ビルドは bash scripts/termux/build.sh、テスト込みは --test。成功すると Termux 側の install.sh --watch が自動で再インストールする。この中では su と adb は使えない。NDK や armv7 のビルドはしない。' "$@"
    ;;
esac
