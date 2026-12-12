#!/system/bin/sh
# SPDX-FileCopyrightText: 2026 zyn
# SPDX-License-Identifier: AGPL-3.0-or-later
#
# Install SELinux policy during first boot or after patching
# This creates a local policy that allows SuperUser services

POLICY_FILE="/system/etc/selinux/superuser.te"
LOAD_SCRIPT="/system/bin/load-superuser-policy.sh"

# Backup original te file if it exists
if [ -f "$POLICY_FILE" ]; then
    mkdir -p /system/etc/selinux/backup
    cp "$POLICY_FILE" "/system/etc/selinux/backup/superuser.te.bak.$(date +%Y%m%d%H%M%S)"
fi

# Write SELinux policy
mkdir -p /system/etc/selinux
cat > "$POLICY_FILE" <<'SEPOLICY'
# SuperUser SELinux Policy
type sue, domain;
type sue_exec, exec_type;
typeattribute sue mlstransitory;

allow sue self:file { open read write getattr lock create unlink rename execute };
allow sue self:dir { read write getattr add_name search remove_name };
allow sue self:socket { create read write getattr connect bind listen };
allow sue sue_socket:sock_file rw_file_perms;
allow sue sue_socket:unix_stream_socket connectto;
allow sue sue_exec:file { read open execute };
allow sue allowlist_file:file rw_file_perms;
allow sue system_file:dir { search read getattr };
allow sue device:chr_file rw_file_perms;
allow sue device:blk_file rw_file_perms;
allow sue proc:file read;
allow sue self:lnk_file { read getattr };
allow sue self:capability { setuid setgid };
allow sue self:setuid;
allow sue self:setgid;

# Allow suu to run in sue domain
init_daemon_domain(suu)

# Allow su binary to execute in sue domain
type_transition su_exec sue_exec_type:process sue;
SEPOLICY

# Set permissions
chmod 0644 "$POLICY_FILE"
chown root:root "$POLICY_FILE"

# Try to load the policy (requires adbd or magisk SELinux modification support)
if [ -x /system/bin/tools/load_policy ] || [ -x /system/bin/restorecon ]; then
    # Magisk-style policy loading
    if [ -d /data/adb/.magisk ]; then
        # Load into Magisk local policy
        ( echo "type sue, domain;" > /data/local.prop
          echo "type sue_exec, exec_type;" >> /data/local.prop
          echo "typeattribute sue mlstransitory;" >> /data/local.prop
          echo "allow sue self:file { open read write getattr lock create unlink rename execute };" >> /data/local.prop
          echo "allow sue self:dir { read write getattr add_name search remove_name };" >> /data/local.prop
          echo "allow sue self:socket { create read write getattr connect bind listen };" >> /data/local.prop
          echo "allow sue sue_socket:sock_file rw_file_perms;" >> /data/local.prop
          echo "allow sue sue_socket:unix_stream_socket connectto;" >> /data/local.prop
          echo "allow sue sue_exec:file { read open execute };" >> /data/local.prop
          echo "allow sue allowlist_file:file rw_file_perms;" >> /data/local.prop
          echo "type_transition su_exec sue_exec_type:process sue;" >> /data/local.prop
        ) >> /data/local.prop
        sync
    fi
fi

# Create service file for loading policy on boot
mkdir -p /system/etc/init.d
cat > /system/etc/init.d/99-superuser-policy <<'INITSCRIPT'
#!/system/bin/sh
add_overlay /system/etc/selinux/superuser.te /system/etc/selinux/custom.te
restorecon -R /dev/socket/suu
restorecon -R /data/adb/superuser_allowlist.txt
INITSCRIPT

chmod 0755 /system/etc/init.d/99-superuser-policy

echo "SuperUser SELinux policy installed"
