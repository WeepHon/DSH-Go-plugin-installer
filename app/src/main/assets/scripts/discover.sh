#!/system/bin/sh
# DSH 插件安装器：环境探测（以 root 运行）
# 输出 KEY=VALUE 行；@@CAND <包名>|<rootfs>|<uid>|<运行中0/1>|<端口> 列出所有 dsh-Go 实例；
# 以及 @@FILE <rootfs 内路径> / @@END 包裹选中实例的配置文件内容。
set -u

MARKER="etc/dsh-app/runtime.json"
PREF_PKG="${DSH_PI_PKG:-}"
LOG=/data/local/tmp/dsh-plugin-installer
mkdir -p "$LOG" 2>/dev/null
CANDS="$LOG/cands.txt"
: > "$CANDS"

# 运行中检测 + 端口：一次扫完 /proc 里的 proot 进程（逐进程 grep 在手机上很慢）
RUNMAP="$LOG/run.txt"
: > "$RUNMAP"
for f in $(grep -laF -- '--rootfs=' /proc/[0-9]*/cmdline 2>/dev/null | head -n 20); do
  r=$(grep -aoE -- '--rootfs=[^[:cntrl:]]+' "$f" 2>/dev/null | head -n 1 | sed 's/^--rootfs=//')
  [ -n "$r" ] || continue
  p=$(grep -aoE -- '--port=[0-9]+' "$f" 2>/dev/null | head -n 1 | sed 's/^--port=//')
  printf '%s|%s\n' "$r" "${p:-3080}" >> "$RUNMAP"
done

probe_runtime() {
  # $1 = rootfs
  RUNNING=0
  PORT=3080
  line=$(grep -F "$1|" "$RUNMAP" 2>/dev/null | head -n 1)
  if [ -n "$line" ]; then
    RUNNING=1
    PORT=$(printf '%s' "$line" | cut -d'|' -f2)
  fi
}

add_cand() {
  # $1 = pkg, $2 = rootfs
  [ -n "$1" ] || return 0
  [ -f "$2/$MARKER" ] || return 0
  if grep -qF "$1|" "$CANDS" 2>/dev/null; then return 0; fi
  uid=$(printf '%s' "$2" | sed -n 's#^/data/user/\([0-9]*\)/.*#\1#p')
  [ -n "$uid" ] || uid=0
  probe_runtime "$2"
  printf '%s|%s|%s|%s|%s\n' "$1" "$2" "$uid" "$RUNNING" "$PORT" >> "$CANDS"
}

# 1) 枚举所有 dsh 相关包（含改名/分身）
for pkg in io.github.ccch1mneyyy.dsh_app io.github.ccch1mneyyy.dshapp \
           $(pm list packages 2>/dev/null | sed 's/^package://' | grep -i 'dsh' | tr -d '\r'); do
  [ -n "$pkg" ] || continue
  add_cand "$pkg" "/data/user/0/$pkg/files/runtime/rootfs"
  add_cand "$pkg" "/data/data/$pkg/files/runtime/rootfs"
done

# 2) 正在运行的 proot 进程（包名可能不含 dsh，靠 rootfs 反推）
while IFS='|' read -r r pport; do
  [ -n "$r" ] || continue
  case "$r" in /data/user/*|/data/data/*) ;; *) continue ;; esac
  [ -f "$r/$MARKER" ] || continue
  pkg=$(printf '%s' "$r" | sed 's#^/data/user/[0-9]*/##; s#^/data/data/##; s#/files/runtime/rootfs$##')
  add_cand "$pkg" "$r"
done < "$RUNMAP"

# 3) 测试用覆盖
if [ -n "${DSH_PI_ROOTFS:-}" ] && [ -f "${DSH_PI_ROOTFS}/$MARKER" ]; then
  add_cand "override" "${DSH_PI_ROOTFS}"
fi

COUNT=$(wc -l < "$CANDS" 2>/dev/null | tr -d ' ')
[ -n "$COUNT" ] || COUNT=0

if [ "$COUNT" -eq 0 ]; then
  echo "ERROR=no_rootfs"
  echo "@@DIAG"
  echo "whoami=$(id 2>&1 | head -n 1)"
  echo "selinux=$(cat /proc/self/attr/current 2>/dev/null)"
  echo "sdk=$(getprop ro.build.version.sdk 2>/dev/null)"
  echo "su_bin=$(ls -l /system/bin/su 2>&1 | head -n 1)"
  echo "data_user0=$(ls -ld /data/user/0 2>&1 | head -n 1)"
  echo "data_data_count=$(ls /data/data 2>/dev/null | wc -l)"
  echo "pm_dsh=$(pm list packages 2>&1 | grep -i dsh | head -n 8 | tr '\n' ' ')"
  echo "proc_hits=$(grep -laF -- '--rootfs=' /proc/[0-9]*/cmdline 2>/dev/null | head -n 4 | tr '\n' ' ')"
  echo "find_hits=$(find /data/user /data/data -maxdepth 7 -type d -path '*files/runtime/rootfs' 2>/dev/null | head -n 5 | tr '\n' ' ')"
  echo "nsenter=$(command -v nsenter 2>/dev/null || ls /system/bin/nsenter 2>/dev/null || echo none)"
  echo "@@END"
  exit 1
fi

# 选哪个：优先用户指定的包名 → 正在运行的 → 有插件的 → 第一个
ROOTFS=""
PKG=""
if [ -n "$PREF_PKG" ]; then
  line=$(grep -F "$PREF_PKG|" "$CANDS" 2>/dev/null | head -n 1)
  if [ -n "$line" ]; then
    PKG=$(printf '%s' "$line" | cut -d'|' -f1)
    ROOTFS=$(printf '%s' "$line" | cut -d'|' -f2)
    STRATEGY=preferred
  fi
fi
if [ -z "$ROOTFS" ]; then
  line=$(awk -F'|' '$4=="1"' "$CANDS" | head -n 1)
  [ -n "$line" ] || line=$(head -n 1 "$CANDS")
  PKG=$(printf '%s' "$line" | cut -d'|' -f1)
  ROOTFS=$(printf '%s' "$line" | cut -d'|' -f2)
  STRATEGY=auto
fi

sed 's/^/@@CAND /' "$CANDS"

RUNNING=0; PORT=3080
line=$(grep -F "$PKG|" "$CANDS" | head -n 1)
if [ -n "$line" ]; then
  RUNNING=$(printf '%s' "$line" | cut -d'|' -f4)
  PORT=$(printf '%s' "$line" | cut -d'|' -f5)
fi
USER_ID=$(printf '%s' "$ROOTFS" | sed -n 's#^/data/user/\([0-9]*\)/.*#\1#p')
[ -n "$USER_ID" ] || USER_ID=0

echo "UID=$(id -u 2>/dev/null)"
echo "APP_UID=$(stat -c %u "$ROOTFS" 2>/dev/null)"
echo "APP_GID=$(stat -c %g "$ROOTFS" 2>/dev/null)"
echo "ROOTFS=$ROOTFS"
echo "PKG=$PKG"
echo "USER_ID=$USER_ID"
echo "RUNNING=$RUNNING"
echo "PORT=$PORT"
echo "STRATEGY=$STRATEGY"

PROOT=""
APK=$(pm path "$PKG" 2>/dev/null | sed -n 's/^package://p' | head -n 1)
if [ -n "$APK" ]; then
  d=$(dirname "$APK")
  if [ -f "$d/lib/arm64/libproot.so" ]; then PROOT="$d/lib/arm64/libproot.so"; fi
fi
if [ -z "$PROOT" ]; then
  PROOT=$(find /data/app -path '*lib/arm64/libproot.so' 2>/dev/null | head -n 1)
fi
echo "PROOT=$PROOT"

DSH_HOME=${DSH_HOME:-/root/.dsh}
if [ ! -d "$ROOTFS$DSH_HOME" ]; then
  for h in /root/.dsh /home/*/.dsh; do
    if [ -d "$ROOTFS$h" ]; then DSH_HOME=$h; break; fi
  done
fi
echo "DSH_HOME=$DSH_HOME"
echo "SDCARD=/storage/emulated/0"
echo "RUNTIME_JSON=1"
echo "PROFILE="
echo "DSHGO_DIR=$([ -d "$ROOTFS$DSH_HOME/dsh-go/plugins" ] && echo 1)"
echo "DSHGO_PLUGIN="
echo "OK=1"

if [ -f "$ROOTFS/etc/dsh-app/runtime.json" ]; then
  echo "@@FILE /etc/dsh-app/runtime.json"
  cat "$ROOTFS/etc/dsh-app/runtime.json"
  echo "@@END"
fi
for d in "$ROOTFS$DSH_HOME"/profiles/*/; do
  [ -d "$d" ] || continue
  p=$(basename "$d")
  if [ -f "$d/package.json" ]; then
    echo "@@FILE $DSH_HOME/profiles/$p/package.json"
    cat "$d/package.json"
    echo "@@END"
  fi
  if [ -f "$d/compatibility.json" ]; then
    echo "@@FILE $DSH_HOME/profiles/$p/compatibility.json"
    cat "$d/compatibility.json"
    echo "@@END"
  fi
done
