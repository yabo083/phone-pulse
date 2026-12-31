#!/usr/bin/env bash
# 通过 ADB 安装 APK 到已连接的 Android 设备；支持可选远程 ADB 主机与 vivo 确认框自动点击。
#
# 用法：scripts/install.sh [apk 路径]
# 环境变量：
#   ADB_HOST   可选，SSH 远程 ADB 主机（留空则直接用本机 adb）
#   SERIAL     可选，指定 adb 设备序列号
#   REMOTE     远程暂存路径（默认 /tmp/phone-pulse.apk）
#   TAP_X/Y    vivo 安装确认按钮坐标（默认 540 / 2120）
set -euo pipefail

APK=${1:-app/build/outputs/apk/release/app-release.apk}
if [ ! -f "$APK" ] && [ -f "app/build/outputs/apk/debug/app-debug.apk" ]; then
  APK="app/build/outputs/apk/debug/app-debug.apk"
fi
HOST=${ADB_HOST:-}
SERIAL=${SERIAL:-}
REMOTE=${REMOTE:-/tmp/phone-pulse.apk}
TAP_X=${TAP_X:-540}
TAP_Y=${TAP_Y:-2120}

[ -f "$APK" ] || { echo "APK not found: $APK" >&2; exit 1; }

ADB_ARGS=()
[ -n "$SERIAL" ] && ADB_ARGS=(-s "$SERIAL")

if [ -z "$HOST" ]; then
  adb "${ADB_ARGS[@]}" install -r -t "$APK"
  exit 0
fi

scp -q "$APK" "$HOST:$REMOTE"
echo "pushed $(basename "$APK") -> $HOST:$REMOTE"

result=$(mktemp)
trap 'rm -f "$result"' EXIT

( ssh -o BatchMode=yes "$HOST" "adb ${SERIAL:+-s $SERIAL} install -r -t $REMOTE"; echo "exit:$?" ) >"$result" 2>&1 &
installer=$!

for _ in $(seq 1 90); do
  sleep 1
  if ! kill -0 "$installer" 2>/dev/null; then break; fi
  focus=$(ssh -o BatchMode=yes "$HOST" "adb ${SERIAL:+-s $SERIAL} shell dumpsys window displays" 2>/dev/null | grep -m1 mCurrentFocus || true)
  case "$focus" in
    *packageinstaller*|*[Ii]nstaller*|*[Ss]afecenter*|*[Ss]ecurity*)
      ssh -o BatchMode=yes "$HOST" "adb ${SERIAL:+-s $SERIAL} shell input tap $TAP_X $TAP_Y" >/dev/null 2>&1 || true
      ;;
  esac
done

wait "$installer" || true
grep -v '^\* daemon' "$result" | tail -5
grep -q "Success" "$result"
