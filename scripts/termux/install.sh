#!/data/data/com.termux/files/usr/bin/bash
# root で APK を上書きインストールする。proot の中では su が使えないので Termux 本体で実行する。
#   install.sh          1回だけ入れる
#   install.sh --watch  ビルドが終わるたびに入れる (Ctrl+C で終了)
set -euo pipefail
. "$(dirname "${BASH_SOURCE[0]}")/env.sh"
TMP_APK=/data/local/tmp/vfodroid-debug.apk

install_apk() {
  [ -f "$APK" ] || { echo "APK がありません。先に build.sh を実行してください。" >&2; return 1; }
  if ! su -c "cp '$APK' $TMP_APK && chmod 644 $TMP_APK && pm install -r $TMP_APK; r=\$?; rm -f $TMP_APK; exit \$r"; then
    cat >&2 <<'M'
インストールできませんでした。
INSTALL_FAILED_UPDATE_INCOMPATIBLE の場合は、入っているアプリと署名鍵が違います。
PC の %USERPROFILE%\.android\debug.keystore を Termux の ~/.android/ にコピーして
ビルドし直すと上書きできます。アンインストールすると設定と録音が消えることがあります。
M
    return 1
  fi
  su -c "am start -n com.nuiru.vfodroid/com.bandscope.sdr.MainActivity"
}

case "${1:-}" in
  "") install_apk ;;
  --watch)
    last="$(cat "$READY" 2>/dev/null || true)"
    echo "ビルド完了を待っています..."
    while sleep 2; do
      now="$(cat "$READY" 2>/dev/null || true)"
      if [ -n "$now" ] && [ "$now" != "$last" ]; then
        last="$now"
        install_apk || true
      fi
    done
    ;;
  *) echo "使い方: install.sh [--watch]" >&2; exit 2 ;;
esac
