#!/system/bin/sh
# SPDX-FileCopyrightText: 2026 zyn
# SPDX-License-Identifier: AGPL-3.0-or-later
#
# Magisk module customization script.
#
# Runs inside the Magisk installer with $MODPATH pointing at the staged module
# directory. Files under system/ are handled by Magisk's overlay, so this only
# has to deal with things that live outside the module dir.

SKIPUNZIP=0

ALLOWLIST=/data/adb/superuser_allowlist.txt

ui_print "- SuperUser module"
ui_print "- package: $(grep_prop id "$MODPATH/module.prop")"

# ---------------------------------------------------------------------------
# 1. The suu daemon is shipped as a native lib in the APK. When the CI builds
#    this zip it drops the binary at $MODPATH/system/bin/suu, so nothing to do.
# ---------------------------------------------------------------------------
if [ -f "$MODPATH/system/bin/suu" ]; then
  set_perm "$MODPATH/system/bin/suu" 0 0 0755
  ui_print "- suu daemon installed"
else
  ui_print "! suu daemon missing, only the rc/allowlist will be active"
fi

# ---------------------------------------------------------------------------
# 2. Kernel module, one per KMI. The KMI is auto-detected from the running
#    kernel and the matching .ko is picked from lib/modules/.
# ---------------------------------------------------------------------------
KVER=$(uname -r)
KMI=""
case "$KVER" in
  6.18*) KMI="android17-6.18" ;;
  6.12*) KMI="android16-6.12" ;;
  6.6*)  KMI="android15-6.6"  ;;
  6.1*)  KMI="android14-6.1"  ;;
  5.15*) KMI="android14-5.15" ;;
  5.10*) KMI="android12-5.10" ;;
esac

ui_print "- kernel: $KVER (KMI: ${KMI:-unknown})"

KO=""
if [ -n "$KMI" ] && [ -f "$MODPATH/lib/modules/superuser-$KMI.ko" ]; then
  KO="$MODPATH/lib/modules/superuser-$KMI.ko"
else
  # fall back to any bundled module
  KO=$(ls "$MODPATH"/lib/modules/superuser-*.ko 2>/dev/null | head -n 1)
fi

if [ -n "$KO" ]; then
  cp -f "$KO" "$MODPATH/system/lib/modules/superuser.ko"
  set_perm "$MODPATH/system/lib/modules/superuser.ko" 0 0 0644
  ui_print "- kernel module: $(basename "$KO")"
  rm -f "$MODPATH"/lib/modules/superuser-*.ko
  rmdir "$MODPATH/lib/modules" 2>/dev/null
  rmdir "$MODPATH/lib" 2>/dev/null
else
  ui_print "! no matching kernel module bundled"
fi

# ---------------------------------------------------------------------------
# 3. Allowlist: created once, never overwritten so user grants survive updates.
# ---------------------------------------------------------------------------
if [ ! -f "$ALLOWLIST" ]; then
  mkdir -p /data/adb
  cat > "$ALLOWLIST" <<EOF
# SuperUser allowlist - managed by the SuperUser app
# <package>|<uid>|<granted>
# Add entries from the app UI, or manually as:
#   com.example.app|10123|1
EOF
  set_perm "$ALLOWLIST" 0 0 0644
  ui_print "- allowlist created"
else
  ui_print "- allowlist kept"
fi

ui_print "- done, reboot to activate"

# ---------------------------------------------------------------------------
# Uninstaller: removes everything the module injected outside its own dir.
# ---------------------------------------------------------------------------
cat > "$MODPATH/uninstall.sh" <<'EOF'
#!/system/bin/sh
rm -f /system/bin/suu
rm -f /system/lib/modules/superuser.ko
# keep /data/adb/superuser_allowlist.txt so re-installing keeps grants
EOF
set_perm "$MODPATH/uninstall.sh" 0 0 0755

# Clean up installer leftovers that are not part of the module
rm -rf "$MODPATH/lib" 2>/dev/null
