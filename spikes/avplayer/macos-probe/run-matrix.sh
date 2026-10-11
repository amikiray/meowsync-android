#!/bin/bash
# meowsync S2 探针矩阵复跑脚本
# 用法: PLATFORM=macos|ios ./run-matrix.sh
# 依赖: 临时 server（API_PORT=32102 DOWNLOAD_TOKEN=spike-dl-token-2026 DATA_DIR=/tmp/meowsync-s2-data）
#       iOS: 编译出的 /tmp/s2/probe-ios /tmp/s2/resource-probe-ios + 已 boot 的 S2Probe 模拟器
set -u
PLATFORM=${PLATFORM:-macos}
SIM=${SIM:-21DDAE81-8976-42AC-892E-93EE5411D530}
BASE=${BASE:-http://127.0.0.1:32102}
TOKEN=${TOKEN:-spike-dl-token-2026}
SESSION=${SESSION:-ms_session=U6cNzq5j3FfgzULVrO5c148Ajd96aHrwP5wTJc60Kxs}
FILE_ID=${FILE_ID:-file_mv3zdnyj46e86c2d}
BVID=${BVID:-BV1GJ411x7h7}
YTV=${YTV:-dQw4w9WgXcQ}

FURL="$BASE/downloads/songs/$FILE_ID/file?playlistId=local_uploads&kind=audio"
RURL="msstream://${BASE#http://}/downloads/songs/$FILE_ID/file?playlistId=local_uploads&kind=audio"

run() { # run <label> <probe-binary-or-swift> <args...>
  local label=$1; shift
  local bin=$1; shift
  echo "===== [$PLATFORM] $label"
  if [ "$PLATFORM" = ios ]; then
    xcrun simctl spawn "$SIM" "${IOSBIN_DIR:-/tmp/s2}/$bin-ios" "$@" 2>&1 | grep -E "RESULT|error"
  else
    swift "$(dirname "$0")/$bin.swift" "$@" 2>&1 | grep -E "RESULT|error"
  fi
  echo
}

echo "### S2 probe matrix @ $(date '+%F %T') platform=$PLATFORM base=$BASE"

# ① provider stream 裸喂 / 注入
run "1a yt_bare (provider stream 裸喂, 期望401)"        probe yt_bare        "$BASE/youtube/stream?v=$YTV"
run "1b yt_token (provider stream +token, 302跟随)"    probe yt_token       "$BASE/youtube/stream?v=$YTV" -H "x-download-token=$TOKEN" --timeout 90
run "1c bili_bare"                                     probe bili_bare      "$BASE/bilibili/stream?bvid=$BVID"
run "1d bili_token (内容限制证据)"                      probe bili_token     "$BASE/bilibili/stream?bvid=$BVID" -H "x-download-token=$TOKEN" --timeout 90

# ② vault 终链裸喂（先重解析拿活 token）
for p in youtube bilibili netease bilivideo; do
  case $p in
    youtube)   V=$(curl -s -o /dev/null -w '%{redirect_url}' -m 40 -H "x-download-token: $TOKEN" "$BASE/youtube/stream?v=$YTV");;
    bilibili)  V=$(curl -s -o /dev/null -w '%{redirect_url}' -m 40 -H "x-download-token: $TOKEN" "$BASE/bilibili/stream?bvid=$BVID");;
    bilivideo) V=$(curl -s -o /dev/null -w '%{redirect_url}' -m 40 -H "x-download-token: $TOKEN" "$BASE/bilibili/stream?bvid=$BVID&kind=video");;
    netease)   V=$(curl -s -m 40 -H "x-download-token: $TOKEN" "$BASE/song_url?id=347230&level=exhigh" | python3 -c "import json,sys;print(json.load(sys.stdin)['data'][0]['url'])");;
  esac
  run "2 vault_$p 裸喂" probe "vault_$p" "$V" --timeout 90
done

# ③ file_ 门控注入
run "3a file_bare (负对照)"      probe file_bare   "$FURL"
run "3b file_cookie"             probe file_cookie "$FURL" -H "Cookie=$SESSION"
run "3c file_token"              probe file_token  "$FURL" -H "x-download-token=$TOKEN"

# ④ ResourceLoader
run "4a rl_file_bare (负对照)"   resource-probe rl_file_bare   "$RURL"
run "4b rl_file_cookie"          resource-probe rl_file_cookie "$RURL" -H "Cookie=$SESSION"
run "4c rl_file_token"           resource-probe rl_file_token  "$RURL" -H "x-download-token=$TOKEN"
