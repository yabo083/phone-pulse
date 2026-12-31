#!/usr/bin/env bash
# 安装到手机：APK 经工作站（Windows OpenSSH）转发，自动点掉 vivo 的“继续安装”确认。
#
# 用法：scripts/install.sh [apk 路径]
# 环境变量：ADB_HOST（默认 win-clip）、SERIAL（默认 10CF8403GA0049P）、
#           REMOTE（工作站暂存路径）、TAP_X/TAP_Y（确认按钮坐标，默认 540/2120）。
#
# 说明：vivo/OriginOS 对每次 adb install 都弹“安全守护”确认框，USB 安装/ADB 安装
# 开关打开也一样。这个脚本不关系统防护，只在检测到确认框时点“继续安装”，
# 让重复安装不需要人手。
set -euo pipefail

APK=${1:-app/build/outputs/apk/release/app-release.apk}
if [ ! -f "$APK" ] && [ -f "app/build/outputs/apk/debug/app-debug.apk" ]; then
  APK="app/build/outputs/apk/debug/app-debug.apk"
fi
HOST=${ADB_HOST:-win-clip}
SERIAL=${SERIAL:-10CF8403GA0049P}
REMOTE=${REMOTE:-C:/Users/yabo/pp.apk}
TAP_X=${TAP_X:-540}
TAP_Y=${TAP_Y:-2120}

[ -f "$APK" ] || { echo "APK not found: $APK" >&2; exit 1; }

scp -q "$APK" "$HOST:$REMOTE"
echo "pushed $(basename "$APK") -> $HOST:$REMOTE"

result=$(mktemp)
trap 'rm -f "$result"' EXIT

( ssh -o BatchMode=yes "$HOST" "adb -s $SERIAL install -r -t $REMOTE"; echo "exit:$?" ) >"$result" 2>&1 &
installer=$!

for _ in $(seq 1 90); do
  sleep 1
  if ! kill -0 "$installer" 2>/dev/null; then break; fi
  focus=$(ssh -o BatchMode=yes "$HOST" "adb -s $SERIAL shell dumpsys window displays" 2>/dev/null | grep -m1 mCurrentFocus || true)
  case "$focus" in
    *packageinstaller*|*[Ii]nstaller*|*[Ss]afecenter*|*[Ss]ecurity*)
      ssh -o BatchMode=yes "$HOST" "adb -s $SERIAL shell input tap $TAP_X $TAP_Y" >/dev/null 2>&1 || true
      ;;
  esac
done

wait "$installer" || true
grep -v '^\* daemon' "$result" | tail -5
grep -q "Success" "$result"
