# SuperUser

Android Root 管理器检测 + boot 镜像一键修补工具。

## 功能

### Root 状态检测

| 检测项 | 判定条件 | 显示结果 |
|---|---|---|
| `/system/xbin/su` 存在 | 文件存在 | 已激活(SU模式) |
| `/system/bin/su` 存在 | 识别为 SuperSU 脚本 | 已激活(SuperSU) |
| `/system/bin/su` 存在 | 被 hook（含 ksu/ptrace 等特征） | 已激活(KernelSU) |
| `/system/bin/su` 存在 | 其它情况 | 已激活(SU模式) |
| `/sbin/su` 存在 | 文件存在 | 已激活(Magisk) |
| `lsmod` / `/proc/modules` | 输出包含 `kernelsu` | 已激活(KernelSU) |

### 内置 ramdisk 修补（无需外部工具）

应用内置 `magiskboot`（打包为 `libmagiskboot.so`，随 APK 分发 arm64-v8a / armeabi-v7a / x86_64 三个 ABI），点击按钮选择镜像后自动完成：

1. 解包镜像（magiskboot unpack -h）
2. 注入 `init.superuser.rc`（创建 `/dev/socket/suu`、定义 `suu_daemon` 服务）
3. 向 `init.rc` 追加 `import /init.superuser.rc`
4. （内核模式）把 `superuser.ko` 写入 ramdisk 内，并按顺序探测目录：
   `/sbin` → `/debug_ramdisk` → `/first_stage_ramdisk/sbin` → `lib/modules`
   （优先 `/sbin`，绝不放 `/system/lib/modules`），随后在 rc 中 `insmod`
5. 若随包提供 `suu` 守护进程则一并注入
6. 重新打包（magiskboot repack -h）
7. 校验：再次解包，确认 rc / ko / insmod 全部就位

修补产物保存到应用外部目录：`Android/data/com.nexus.superuser/files/patched_*.img`

### 两种修补模式

主界面可选择：

| 模式 | 注入内容 | 说明 |
|---|---|---|
| **用户空间模式**（默认） | init rc + suu 守护进程 | 不触碰内核，兼容性最好 |
| **内核模式** | init rc + suu 守护进程 + `superuser.ko` | 由 init `insmod` 加载模块 |

内核模块与 KernelSU 的设计**不同**：

- 不替换内核镜像、不预留魔术 syscall、不提供 prctl/ioctl 后门
- **只 hook `/system/bin/su` 的 execve**，其它任何二进制/系统调用保持原样
- 通过 init 的 rc 加载模块并启动守护进程（`insmod` + `start suu_daemon`）
- 模块加载本身即代表“已激活”，`lsmod | grep superuser` 可验证

源码：`su/su.ko.c`（hook 实现）、`su/Makefile`、`su/init.superuser.kernel.rc`

### 超级用户（应用授权）

主界面「超级用户（应用授权）」入口：

- 列出所有已安装用户应用及其 package name
- 开关控制是否授权 root
- 写入 `/data/adb/superuser_allowlist.txt`（`<package>|<uid>|<granted>`）
- **无 root 时仍可进入**，但列表只读、开关禁用，顶部给出原因提示

### 支持的镜像

- `boot.img` / `init_boot.img`（推荐）
- `ramdisk.img`（需可被 magiskboot 识别）
- 仅支持含 ramdisk 的镜像；boot v4 无 ramdisk 时会明确提示

## 构建

仓库已配置 GitHub Actions，push 到 main 后自动：

1. 安装 Android SDK / build-tools 34.0.0
2. 从 Magisk v27.0 提取 `libmagiskboot.so` 放入 `jniLibs/<abi>/`
3. 编译 debug APK
4. **直接发布 `.apk` 到 GitHub Release**（不是 zip）

产物位置：

- Releases 页面：`SuperUser-<commit>.apk`（推荐，直接下载安装）
- Actions 运行页 artifact：压缩包形式（GitHub 机制，下载后需解压）

Actions 中已设置 `compression-level: 0`，使 artifact 内 APK 不再二次压缩。

## 本地构建

```bash
./gradlew assembleDebug
```

需要本地已有 SDK 34；`jniLibs` 内的 `libmagiskboot.so` 可以手动放入，否则运行时会提示缺少内置工具。

## 目录结构

```
app/src/main/java/com/nexus/superuser/
├── MainActivity.kt          界面：状态检测 + 选择镜像 + 进度
└── patch/
    ├── ToolProvider.kt      从 APK 解出 libmagiskboot.so 并 chmod +x
    ├── MagiskBoot.kt        magiskboot 命令封装
    ├── BootPatcher.kt       完整修补流水线
    ├── Verifier.kt          重新解包校验
    └── RamdiskPayload.kt    注入的 rc 文本
```

## 安装/刷入

1. 在应用内修补生成 `patched_xxx.img`
2. 传入 fastboot：
   ```bash
   fastboot flash boot patched_boot.img      # 或
   fastboot flash init_boot patched_init_boot.img
   fastboot reboot
   ```

## 说明

- 修补过程不需要 root，纯本地文件操作
- 校验不通过时不会报告成功
- 本项目仅供学习研究，刷机风险自负

## 许可证

本项目以 **AGPL-3.0-or-later** 发布，全文见 [LICENSE](LICENSE)。

```
SuperUser
Copyright (C) 2026 zyn

This program is free software: you can redistribute it and/or modify
it under the terms of the GNU Affero General Public License as published
by the Free Software Foundation, either version 3 of the License, or
(at your option) any later version.

This program is distributed in the hope that it will be useful,
but WITHOUT ANY WARRANTY; without even the implied warranty of
MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
GNU Affero General Public License for more details.
```

## 致谢

- [Magisk](https://github.com/topjohnwu/Magisk) — magiskboot 二进制来源
- [KernelSU](https://github.com/tiann/KernelSU) — 内核级 Root 参考