#!/sbin/sh
# SuperUser Module Installer

OUTDIR=$2

# Mount system as read-write
mount -o remount,rw /system

# Copy files
cp -f $MODPATH/su/su /system/bin/suu
chmod 755 /system/bin/suu

# Copy allowlist
mkdir -p /data/adb
cat > /data/adb/superuser_allowlist.txt <<EOF
# SuperUser Allowlist
# Format: <program_path> <command>
# Lines starting with # are ignored

/system/bin/su root
/system/xbin/su root
/sbin/su root
bin/adbd shell
bin/su shell

# Allow specific commands
/system/bin/sh root
/system/bin/sh shell

# Allow typical shell commands
/bin/sh root
/bin/sh shell

/bin/bash root
/bin/bash shell

/bin/dash root
/bin/dash shell
EOF

# Mount system as read-only
mount -o remount,ro /system

# Set up ramdisk modifications
echo "Installing ramdisk modifications..."

# Check for init and init_first_boot
for file in $MODPATH/ramdisk/init.rc.replace $MODPATH/ramdisk/10_superuser.rc; do
    if [ -f "$file" ]; then
        echo "Skipping ramdisk template $file - user needs to apply manually"
    fi
done

# Create allowlist helper script
cat > $MODPATH/MakeAllowList.sh <<'BASH'
#!/system/bin/sh
# SuperUser AllowList Generator

ADDITIONAL_PATHS=(
    "/system/app"
    "/system/priv-app"
    "/sbin"
)

echo "# Auto-generated SuperUser AllowList"
echo "# Edit this file to add/remove commands"

for path in "${ADDITIONAL_PATHS[@]}"; do
    if [ -d "$path" ]; then
        echo "# Path: $path allows all executables"
    fi
done

echo ""
echo "# Add custom commands:"
echo "/system/bin/su root"
echo "/system/xbin/su root"
BASH

chmod 755 $MODPATH/MakeAllowList.sh

# Create uninstall script
cat > $MODPATH/uninstall.sh <<'BASH'
#!/system/bin/sh
# SuperUser Module Uninstaller

# Remove su daemon
rm -f /system/bin/suu

# Remove allowlist
rm -f /data/adb/superuser_allowlist.txt

# Remove blacklist
rm -f /data/adb/superuser_blacklist.txt

# Note: Boot image not modified, manual removal required
echo "SuperUser module uninstalled"
BASH

chmod 755 $MODPATH/uninstall.sh

echo "SuperUser module installed successfully!"