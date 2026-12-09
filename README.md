# SuperUser

Android Root 管理器检测应用

## 功能特性

- ✓ Root 管理器状态检测
- ✓ 支持多种 Root 管理器识别
  - SU (传统 Root)
  - SuperSU (Xposed/SuperSU)
  - Magisk (KernelSU)
  - KernelSU (内核级)

## 应用安装

### 使用 GitHub Actions 构建

1. Clone 本仓库
2. 推送到 GitHub 后自动构建
3. 下载构建好的 APK

### 手动构建

```bash
# Clone 仓库
git clone https://github.com/your-username/SuperUser.git
cd SuperUser

# 构建调试版
./gradlew assembleDebug

# 构建发布版
./gradlew assembleRelease
```

APK 路径:
- Debug: `app/build/outputs/apk/debug/app-debug.apk`
- Release: `app/build/outputs/apk/release/app-release-unsigned.apk`

## 模块安装

### 方法 1: Magisk 模块安装

1. 下载模块 zip
2. 在 Magisk 中通过"模块"选项安装
3. 重启设备

### 方法 2: Boot 镜像修补

1. **准备工作**
   ```bash
   adb shell
   # 备份当前引导分区
   dd if=/dev/block/by-boot | gzip > boot_backup.img.gz
   ```

2. **修补 init_boot 镜像** (Android 系统版本 ≥ 10)
   ```bash
   # 使用 Magisk App 修补
   magisk --patch boots.img
   ```

3. **修补传统 boot 镜像** (Android 系统版本 < 10)
   ```bash
   # 使用 Magisk App 修补
   magisk --patch boot.img
   ```

4. **手动修补 boot 镜像**
   ```bash
   # 解包 boot 镜像
   unpack_boot_img.img
   
   # 备份原始 ramdisk
   backup_ramdisk_original
   
   # 应用 ramdisk 修改
   python3 tools/apply_superuser_ramdisk.py --overlay ramdisk/10_superuser.rc
   
   # 打包 boot 镜像
   pack_boot_img.img
   ```

5. **刷入修补后的镜像**
   ```bash
   adb reboot bootloader
   
   # 刷入新 boot 镜像（根据设备）
   fastboot flash boot patched_boot.img
   
   # 或者刷入 init_boot（Android ≥ 10）
   fastboot flash init_boot patched_init_boot.img
   ```

6. **重启**
   ```bash
   fastboot reboot
   ```

## Ramdisk 修改（内置功能）

应用内置 ramdisk 修补功能，支持 boot 镜像修补。首先从手机设备获取 ramdisk 修补工具（如 Magisk 编译的 magiskboot 等），放置到应用工作目录内的 tools 文件夹。

### 默认工具文件名（可由应用或外部脚本重命名）

- magiskboot（或 magiskboot-X.XX）
- unpack_boot_img
- pack_boot_img  
- backup_ramdisk
- inject

### Ramdisk 修改说明

模块在安装时会自动创建 `/dev/socket/suu` socket 支持。如需手动修改 ramdisk：

### ramdisk 目录说明

- `10_superuser.rc` - 系统服务配置，启动 su 守护进程
- `init.rc.replace` - init.rc 模板文件

### 手动添加 socket 支持

编辑设备 ramdisk 中的 `/init.rc`，在适当位置添加：

```rc
# SuperUser Socket
socket su_stream stream 660 root shell
```

### 服务启动配置

编辑 ramdisk 中的 `/init.rc` 或创建新的 rc 文件：

```rc
# SuperUser daemon
service suu_daemon /system/bin/suu
    class main
    disabled
    oneshot
    console none
    disabled

# SuperUser socket
socket suu stream 660 root shell
```

## SU 守护进程 (suu)

### 编译

```bash
cd su
# 编译 C 版本
gcc -o su/suu su.c

# 编译内核模块 (可选)
gcc -shared -fPIC -o su/su.ko su.ko.c
```

### 功能特性

- ✓ 基于 Unix socket 的进程间通信
- ✓ AllowList 权限控制
- ✓ 黑名单支持
- ✓ 端口自动创建 `/dev/socket/suu`

### AllowList 配置

配置文件位置: `/data/adb/superuser_allowlist.txt`

格式: `<program_path> <user>`

示例:
```
/system/bin/su root
/system/bin/su shell
/system/xbin/su root
/sbin/su root
/bin/sh root
/bin/bash root
/bin/dash root
```

### 黑名单配置

配置文件位置: `/data/adb/superuser_blacklist.txt`

格式: `<program_path> <user>`

示例:
```
/system/bin/dangerous_app root
/bin/exploit root
```

## 常见问题

### Q: 应用检测不到 Root?
A: 确保 Magisk 模块已正确安装，或手动修补了 boot/init_boot/ramdisk。

### Q: SU 命令无法使用?
A: 
1. 检查 `/dev/socket/suu` 是否存在
2. 查看 allowlist 是否包含对应命令
3. 确认 su 守护进程正在运行: `ps | grep suu`

### Q: 如何卸载模块?
A: 在 Magisk 模块管理器中卸载，或手动删除：
- 删除 `/system/bin/suu`
- 删除 `/data/adb/superuser_allowlist.txt`
- 重新刷入原始 boot 镜像

## 技术细节

### Root 管理器检测逻辑

1. **SU 模式** (`/system/xbin/su` 或 `/system/bin/su` 存在但不是 SuperSU)
2. **SuperSU** (检测脚本特征: `#!/system/bin/sh` + `# M` 尾部)
3. **Magisk** (`/sbin/su` 存在，Magisk 常将 su 放置于此)
4. **KernelSU** (`lsmod`/`/proc/modules` 输出中有 `kernelsu`，或 `su` 被 hook)

### 安全性说明

- SU 守护进程以特权运行但仍需通过 allowlist
- 支持黑名单进一步限制
- 建议启用 SELinux permissive 模式
- 不要将 allowlist 暴露给不明应用

## 许可证

本项目仅供学习研究使用，使用本工具造成的任何后果由使用者自行承担。

## 贡献

欢迎提交问题报告和 Pull Request。

## 致谢

- [Magisk](https://github.com/topjohnwu/Magisk) - 强大的 Root 方案
- [KernelSU](https://github.com/tiann/thkernel) - 内核级 Root 解决方案
- [SuperSU](https://github.com/Kingcycles/ZTEKernelSU) - 经典 Root 管理器