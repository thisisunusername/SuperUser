# SuperUser

Android Root 管理器检测 + boot 镜像一键修补工具，另提供 Magisk 模块与完整的内核模块实现。

## 功能

### Root 状态检测

| 检测项 | 判定条件 | 显示结果 |
|---|---|---|
| `/system/xbin/su` 存在 | 文件存在 | 已激活(SU模式) |
| `/system/bin/su` 存在 | 识别为 SuperSU 脚本 | 已激活(SuperSU) |
| `/system/bin/su` 存在 | 被 hook（含 ksu/ptrace 等特征） | 已激活(KernelSU) |
| `/system/bin/su` 存在 | 其它情况 | 已激活(SU模式) |
| `/sbin/su` 存在 | 文件存在 | 已激活(Magisk) |
| `lsmod` / `/proc/modules` | 输出包含 `superuser` | 已激活(SuperUser 内核模式) |
| `lsmod` / `/proc/modules` | 输出包含 `kernelsu` | 已激活(KernelSU) |

### 内置 ramdisk 修补（无需外部工具）

应用内置 `magiskboot`（打包为 `libmagiskboot.so`，随 APK 分发 arm64-v8a / armeabi-v7a / x86_64 三个 ABI），点击按钮选择镜像后自动完成：

1. 解包镜像（magiskboot unpack -h）
2. 注入 `init.superuser.rc`（创建 `/dev/socket/suu`、定义 `suu_daemon` 服务并设置 `seclabel u:r:su:s0`）
3. 向 `init.rc` 追加 `import /init.superuser.rc`
4. （内核模式）把 `superuser.ko` 写入 ramdisk 内，并按顺序探测目录：
   `/sbin` → `/debug_ramdisk` → `/first_stage_ramdisk/sbin` → `lib/modules`
   （优先 `/sbin`，绝不放 `/system/lib/modules`），随后在 rc 中 `insmod`
5. 写入 SELinux policy 到 ramdisk 根目录（`superuser.te`、`install-selinux-policy.sh`）
6. 若随包提供 `suu` 守护进程则一并注入，同时写入备用 allowlist 文件
7. 重新打包（magiskboot repack -h）
8. 校验：再次解包，确认 rc / ko / insmod / socket / SELinux 文件全部就位
9. 完成

修补产物保存到应用外部目录：`Android/data/com.zyn.superusermanager/files/patched_*.img`

### 两种修补模式

主界面可选择：

| 模式 | 注入内容 | 说明 |
|---|---|---|
| **用户空间模式**（默认） | init rc + suu 守护进程 | 不触碰内核，兼容性最好 |
| **内核模式** | init rc + suu 守护进程 + `superuser.ko` | 由 init `insmod` + 启动 `suu_daemon` 加载模块；同时注入 `10_superuser.rc` 以确认服务在 post-fs-data 节点起效 |

内核模块与 KernelSU 的设计**不同**：

- 不替换内核镜像、不预留魔术 syscall、不提供 prctl/ioctl 后门
- **只 hook `/system/bin/su` 的 execve**，其它任何二进制/系统调用保持原样
- 通过 init 的 rc 加载模块并启动守护进程（`insmod` + `start suu_daemon`）
- 用户空间模式下，写入允许列表到备用目录并自动创建父目录；同时注入 `10_superuser.rc` 实例，确保服务在 post-fs-data 节点启动
- 模块加载本身即代表"已激活"，`lsmod | grep superuser` 可验证

源码：
- `su/su.ko.c`（内核模块 hook 实现，包含对权限组 gid 4/Wheel、gid 2/Audit/Syslog、gid 5/DMESG 的 root/guest 权限授予）
- `su/init.superuser.kernel.rc`（kernel backend init 脚本，包含 `/sbin`/`/debug_ramdisk`/`/first_stage_ramdisk/sbin`/`lib/modules` 探测）
- `su/Makefile`（GKI 兼容源码构建）
- `suu/suu.c`（守护进程实现）
- `ramdisk/10_superuser.rc`（post-fs-data 服务与 socket 定义）
- `app/src/main/java/com/zyn/superusermanager/patch/BootPatcher.kt`（完整性校验与多路径探测）

### 超级用户（应用授权）

主界面「超级用户（应用授权）」入口：

- 列出所有已安装用户应用及其 package name
- 开关控制是否授权 root
- 写入 `/data/adb/superuser_allowlist.txt`（`<package>|<uid>|<granted>`），或写入备用目录并创建父目录
- 内核模块与守护进程均读取该 allowlist；若文件不可读或缺失则拒绝所有请求
- **无 root 时仍可进入**，但列表只读、开关禁用，顶部给出原因提示

### suu 守护进程协议

suu 是一个 Unix socket 服务器，负责运行命令并返回结果。

协议格式（客户端发送）：
```
<uid> <command> [args...]\n
```

uid、命令、参数均按原始空格分割（不解释 shell metacharacters）

服务器回复：
- `OK\n` + 然后流式输出命令的 stdout/stderr
- `DENY\n` 当 uid 不在允许列表时，立即关闭连接
- `ERR malformed request\n` / `ERR empty command\n` 为协议错误

运行方式：
```bash
# 守护化运行
suu --daemonize

# 传入已创建的 socket（fd 0）
suu --inherit-fd

# 手动运行并创建新 socket
suu
```

日志输出到 `/data/adb/superuser_suu.log`（由守护进程轮转）

### 根权限组支持（内核模块）

发明特殊 gid 以模拟 Unix 权限体系：
- gid 1：Operator
- gid 2：Audit/Syslog
- gid 4：Wheel（标准 root 组）
- gid 5：DMESG

处理规则（以 /data/adb/superuser_allowlist.txt 为依据）：
- 若 granted=1 且 uid 在允许列表中 → 授予 root/guest 权限
- 若 granted=0 或 uid 不在允许列表中 → 拒绝所有命令
- 此规则同时适用于内核模块和守护进程

### 支持的镜像

- `boot.img` / `init_boot.img`（推荐）
- `ramdisk.img`（需可被 magiskboot 识别）

仅支持含 ramdisk 的镜像；boot v4 无 ramdisk 时会明确提示

## 目录结构

```
SuperUser/
├── app/
│   └── src/main/java/com/zyn/superusermanager/
│       ├── MainActivity.kt          状态检测 + 选择镜像 + 进度
│       ├── patch/
│       │   ├── ToolProvider.kt      从 APK 解出 libmagiskboot.so 并 chmod
│       │   ├── MagiskBoot.kt        magiskboot 命令封装
│       │   ├── BootPatcher.kt       完整修补流水线
│       │   ├── Verifier.kt          重新解包校验
│       │   └── RamdiskPayload.kt    注入的 rc 文本
│       ├── allowlist/
│       │   ├── AllowListStore.kt    allowlist 持久化与构建
│       │   ├── SuperUserActivity.kt 授权管理 UI
│       │   ├── AllowListAdapter.kt  列表适配器
│       │   └── RootState.kt         无 root 时的只读状态
│       ├── device/
│       │   ├── PartitionScanner.kt  分区扫描
│       │   ├── Flasher.kt           镜像写入
│       │   └── SecurityState.kt     Root 状态检测
│       ├── superuser.ko.c           内核模块源码
│       └── superuser_manager.kt     如果存在
├── su/
│   ├── superuser.c                  内核模块实现
│   ├── Makefile                    GKI 构建脚本
│   └── init.superuser.kernel.rc     kernel backend init RC
├── suu/
│   └── suu.c                        守护进程实现
├── ramdisk/
│   ├── init.rc.replace              用户空间模式的 ramdisk 修改片段
│   └── 10_superuser.rc              内核模式的 rc 完整定义（service + socket）
├── module/
│   ├── module.prop                  Magisk 模块定义
│   ├── service.sh                   late_start 安全脚本
│   └── customize.sh                  初始化脚本
├── flashable/
│   ├── META-INF/                    update-binary 与 updater-script
│   └── tools/                       修补工具
└── app/src/main/proguard-rules.pro  ProGuard 规则（排除 com.zyn.superusermanager）
```

## 构建

仓库已配置 GitHub Actions，push 到 main 后自动进行：

1. 安装 Android SDK / build-tools 34.0.0
2. 从 Magisk v27.0 提取 `libmagiskboot.so` 放入 `jniLibs/<abi>/`
3. 编译 debug APK
4. 直接发布 `.apk` 到 GitHub Release（非 zip，artifact 已禁用二次压缩）

产物位置：
- Releases 页面：`SuperUser-<commit>.apk`
- Actions artifact 仅作为备份（GitHub 机制）

本地构建：
```bash
./gradlew assembleDebug
```

需要本地已有 SDK 34；`jniLibs` 内的 `libmagiskboot.so` 可以手动放入，否则运行时会提示缺少内置工具

## 安装/刷入

应用内修补生成 `patched_boot.img` 或 `patched_init_boot.img`：

- 用户空间模式刷法：
  ```bash
  fastboot flash boot patched_boot.img      # 或 init_boot, ramdisk
  fastboot reboot
  ```

- 内核模式刷法：
  ```bash
  fastboot flash boot patched_boot.img
  fastboot reboot

  # 刷入后需安装 Magisk 模块（可选）
  dd if=/path/to/SuperUser/module.zip of=/dev/block/by-name/vendor
  ```

## 配置与使用

### Allowlist 写入

当系统允许写入 `/data/adb`：
- 可直接写入 `/data/adb/superuser_allowlist.txt`
- 应用将所有开关保存为 `<package>|<uid>|<granted>`
- gids 为 4（Wheel）、2（Audit/Syslog）、5（DMESG）时授予 root（内核执行后等效于 root shell，守护进程即等效于 root）
- 无 root 时，仍可进入授权页面，显示只读状态与原因提示

当无法写入 `/data/adb`：
- 写入到备用目录（`$fallbackDir/superuser_allowlist.txt`），需确保父目录与文件本身可写
- 本地调试时可传入环境变量 `-DALLOWLIST=/path/to/allowlist.txt`（用于 suu 的手动测试）

### 已知限制

- 仅 hook `/system/bin/su` 的 execve，其它执行路径不受影响
- 首次编译时需确保内核 KMI 已在 APK 资产中打包（通过 CI 构建）
- 刷入内核模式后需确认 `/sbin`/`/debug_ramdisk`/`/first_stage_ramdisk/sbin`/`lib/modules` 中有一个目录拥有写入权限（否则 superuser.ko 无法内嵌和解包校验）

## 说明

- 修补过程不需要 root，纯本地文件操作
- 校验不通过时不会报告成功
- 本项目仅供学习研究，刷机风险自负

## 许可证

本项目以 **AGPL-3.0-or-later** 发布，全文见 [LICENSE](LICENSE)。

## 致谢

- [Magisk](https://github.com/topjohnwu/Magisk) — magiskboot 工具来源
- [KernelSU](https://github.com/tiann/KernelSU) — 内核级 root 参考设计