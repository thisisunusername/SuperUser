#!/system/bin/sh
# SPDX-FileCopyrightText: 2026 zyn
# SPDX-License-Identifier: AGPL-3.0-or-later
#
# Magisk late_start service script: runs after /data is mounted.
#
# The real work happens in the ramdisk rc injected by the app (which also
# insmods superuser.ko). This script only acts as a safety net for devices
# where the ramdisk was patched without the module, and it makes sure the
# allowlist directory exists with sane permissions.

LOGFILE=/data/adb/superuser_service.log

log() {
  echo "$(date '+%Y-%m-%d %H:%M:%S') $*" >> "$LOGFILE"
}

# /data/adb must exist and be readable by the daemon
mkdir -p /data/adb
chmod 0755 /data/adb

ALLOWLIST=/data/adb/superuser_allowlist.txt
if [ ! -f "$ALLOWLIST" ]; then
  cat > "$ALLOWLIST" <<EOF
# SuperUser allowlist - managed by the SuperUser app
# <package>|<uid>|<granted>
EOF
  chmod 0644 "$ALLOWLIST"
  log "allowlist created"
fi

# If the kernel module is not loaded yet (ramdisk rc did not run), try now.
if ! grep -q '^superuser ' /proc/modules 2>/dev/null; then
  KO=/system/lib/modules/superuser.ko
  if [ -f "$KO" ]; then
    insmod "$KO" 2>>"$LOGFILE" && log "insmod ok" || log "insmod failed"
  fi
fi

# Make sure the daemon is running. The rc normally starts it; this is a
# fallback for userspace mode on ROMs that ignore extra rc files.
if [ -x /system/bin/suu ]; then
  if ! pgrep -f 'suu --daemonize' >/dev/null 2>&1; then
    /system/bin/suu --daemonize &
    log "suu started as fallback"
  fi
fi

exit 0