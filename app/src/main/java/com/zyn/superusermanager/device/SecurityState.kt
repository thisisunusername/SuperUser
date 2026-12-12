// SPDX-FileCopyrightText: 2026 zyn
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.zyn.superusermanager.device

import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader

/**
 * Collects the security-relevant device state that decides whether a patched
 * boot image will actually boot.
 *
 * Sources, in order of preference:
 *   1. `getprop` (always readable, no permissions needed)
 *   2. sysfs files such as /proc/cmdline (often unreadable for apps)
 *   3. presence of partition symlinks
 */
class SecurityState {

    enum class Level { OK, WARN, UNKNOWN }

    data class Check(
        val title: String,
        val value: String,
        val level: Level,
        val hint: String = ""
    )

    data class Report(val checks: List<Check>) {
        val blocksBoot: Boolean
            get() = checks.any {
                it.level == Level.WARN && (it.title.contains("AVB") ||
                    it.title.contains("dm-verity") ||
                    it.title.contains("Bootloader"))
            }
    }

    fun inspect(): Report {
        val props = readProps()
        val cmdline = readCmdline()
        val checks = mutableListOf<Check>()
        checks += avb(props, cmdline)
        checks += dmVerity(props, cmdline)
        checks += bootloader(props, cmdline)
        checks += verifiedBoot(props, cmdline)
        checks += selinux()
        checks += seccomp()
        return Report(checks)
    }

    // ---------------------------------------------------------------- checks

    /**
     * SELinux state, read from /sys/fs/selinux/enforce.
     *
     * 1 = enforcing, 0 = permissive. A missing directory means SELinux is
     * compiled out of the kernel, which matters because our injected rc uses
     * `seclabel u:r:su:s0` and the daemon needs to be able to run in that
     * domain.
     */
    private fun selinux(): Check {
        val enforceFile = File("/sys/fs/selinux/enforce")
        val selinuxDir = File("/sys/fs/selinux")

        if (!selinuxDir.exists()) {
            return Check(
                "SELinux", "内核未启用", Level.UNKNOWN,
                "注入的 rc 依赖 seclabel u:r:su:s0，未启用时通常仍可用"
            )
        }

        return try {
            val raw = enforceFile.readText().trim()
            when (raw) {
                "1" -> Check(
                    "SELinux", "enforcing", Level.WARN,
                    "强制模式，注入的 su 域需匹配策略；必要时用 Magisk 补 sepolicy"
                )
                "0" -> Check("SELinux", "permissive", Level.OK)
                else -> Check("SELinux", "未知值：$raw", Level.UNKNOWN)
            }
        } catch (e: Throwable) {
            // The file is readable by apps in most ROMs, but not all.
            val cmd = readCmdline()
            val fromCmd = when {
                cmd.contains("androidboot.selinux=permissive") -> "permissive（cmdline）"
                cmd.contains("androidboot.selinux=enforcing") -> "enforcing（cmdline）"
                else -> null
            }
            if (fromCmd != null) {
                Check("SELinux", fromCmd, Level.UNKNOWN)
            } else {
                Check("SELinux", "无法读取 /sys/fs/selinux/enforce", Level.UNKNOWN)
            }
        }
    }

    /**
     * Seccomp state from /proc/self/status.
     *
     * Mode 0 = disabled, 1 = strict, 2 = filter. Mode 2 is the useful one: a
     * filter is installed, which is what Android does by default. This does not
     * block our module (it hooks execve in kernel land) but it can block the
     * suu daemon from using some syscalls, so it is worth surfacing.
     */
    private fun seccomp(): Check {
        val status = try {
            File("/proc/self/status").readText()
        } catch (e: Throwable) {
            return Check("Seccomp", "无法读取 /proc/self/status", Level.UNKNOWN)
        }

        val mode = Regex("^Seccomp:\\s*(\\d+)", RegexOption.MULTILINE)
            .find(status)?.groupValues?.get(1)
            ?: return Check("Seccomp", "未报告", Level.UNKNOWN)

        val filters = Regex("^Seccomp_filters:\\s*(\\d+)", RegexOption.MULTILINE)
            .find(status)?.groupValues?.get(1)

        return when (mode) {
            "0" -> Check("Seccomp", "未启用", Level.OK)
            "1" -> Check(
                "Seccomp", "strict", Level.WARN, "严格模式会限制大量系统调用"
            )
            "2" -> {
                val detail = if (filters != null) "filter 模式（$filters 个过滤器）" else "filter 模式"
                Check(
                    "Seccomp", detail, Level.OK,
                    "Android 默认开启，不影响内核模块 hook，但守护进程需兼容"
                )
            }
            else -> Check("Seccomp", "模式 $mode", Level.UNKNOWN)
        }
    }

    private fun avb(props: Map<String, String>, cmdline: String): Check {
        val vbmeta = listOf(
            "/dev/block/by-name/vbmeta",
            "/dev/block/by-name/vbmeta_a",
            "/dev/block/bootdevice/by-name/vbmeta",
            "/dev/block/bootdevice/by-name/vbmeta_a"
        ).firstOrNull { File(it).exists() }

        /*
         * Two different version numbers exist and they are easy to confuse:
         *
         *   ro.boot.vbmeta.avb_version  - the vbmeta *structure* version.
         *                                 Almost always "1.0" on every device.
         *   ro.boot.avb_version         - the actual AVB implementation
         *                                 version (1.2, 2.0, ...).
         *
         * The implementation version is the interesting one, so it is read
         * first. Never treat any version number as "disabled" - an early
         * revision of this code did that and mislabelled every device.
         */
        val implVer = props["ro.boot.avb_version"]
        val structVer = props["ro.boot.vbmeta.avb_version"]
            ?: props["ro.boot.vbmeta.version"]
            ?: props["ro.boot.vbmeta.version_major"]?.let { major ->
                props["ro.boot.vbmeta.version_minor"]?.let { "$major.$it" } ?: major
            }

        val hasAvb = vbmeta != null || implVer != null || structVer != null ||
            props.containsKey("ro.boot.vbmeta.digest") ||
            props.containsKey("ro.boot.vbmeta.device_state")

        // Explicit opt-out flags only.
        val disabled = props["ro.boot.vbmeta.disable"] == "1" ||
            props["ro.vbmeta.disable"] == "true" ||
            cmdline.contains("androidboot.vbmeta.disable=1")

        return when {
            disabled -> Check("AVB", "已禁用", Level.OK, "可自由修改 boot")
            hasAvb -> {
                val extra = listOfNotNull(
                    implVer?.let { "AVB $it" },
                    props["ro.boot.vbmeta.device_state"]?.let { "state=$it" },
                    props["ro.boot.vbmeta.hash_alg"]?.let { "算法 $it" },
                    structVer?.takeIf { it != implVer }?.let { "vbmeta $it" }
                ).joinToString("，")
                Check(
                    "AVB（Android Verified Boot）",
                    if (extra.isEmpty()) "已启用" else "已启用（$extra）",
                    Level.WARN,
                    "修补后需同步处理 vbmeta，否则可能无法开机"
                )
            }
            !props.isEmpty() -> Check(
                "AVB（Android Verified Boot）", "未检测到", Level.OK, "可自由修改 boot"
            )
            else -> Check("AVB（Android Verified Boot）", "无法读取系统属性", Level.UNKNOWN)
        }
    }

    private fun dmVerity(props: Map<String, String>, cmdline: String): Check {
        // The kernel publishes veritymode through getprop on every modern device
        val mode = props["ro.boot.veritymode"]
        val managed = props["ro.boot.veritymode.managed"]
        val verityProps = props.filterKeys {
            it.startsWith("ro.boot.veritymode") || it.startsWith("partition.") &&
                it.endsWith(".verified")
        }

        return when {
            mode == "disabled" -> Check("dm-verity", "已关闭", Level.OK)
            mode == "enforcing" -> Check(
                "dm-verity", "已开启（enforcing）", Level.WARN,
                "需 disable-verity 或修补 vbmeta"
            )
            mode == "logging" -> Check(
                "dm-verity", "logging（只记录不阻止）", Level.OK
            )
            mode != null -> Check(
                "dm-verity", "$mode${if (managed != null) "（managed=$managed）" else ""}",
                Level.UNKNOWN
            )
            verityProps.isNotEmpty() -> {
                val detail = verityProps.entries.joinToString("，") { "${it.key}=${it.value}" }
                Check("dm-verity", "已开启（$detail）", Level.WARN, "需 disable-verity")
            }
            cmdline.contains("androidboot.veritymode=enforcing") -> Check(
                "dm-verity", "已开启（cmdline）", Level.WARN, "需 disable-verity 或修补 vbmeta"
            )
            else -> Check("dm-verity", "未开启或未报告", Level.OK)
        }
    }

    private fun bootloader(props: Map<String, String>, cmdline: String): Check {
        /*
         * The authoritative source is ro.boot.vbmeta.device_state ("locked" /
         * "unlocked"), which reflects the current vbmeta state. ro.boot.flash
         * .locked is the bootloader's own flag and may be absent on some OEMs.
         */
        val vbDeviceState = props["ro.boot.vbmeta.device_state"]
        val locked = props["ro.boot.flash.locked"]
        val vbState = props["ro.boot.verifiedbootstate"]
        val secureBoot = props["ro.boot.secureboot"]
        val oemAllowed = props["sys.oem_unlock_allowed"]

        return when {
            vbDeviceState == "unlocked" -> Check(
                "Bootloader", "已解锁（vbmeta=unlocked）", Level.OK
            )
            vbDeviceState == "locked" -> Check(
                "Bootloader", "已锁（vbmeta=locked）", Level.WARN,
                "锁定状态下刷入修改过的 boot 会校验失败，需要先解锁并有可用的 vbmeta 处理方案"
            )
            locked == "0" -> Check("Bootloader", "已解锁（flash.locked=0）", Level.OK)
            locked == "1" -> Check(
                "Bootloader", "已锁（flash.locked=1）", Level.WARN,
                "先解锁 bootloader 再刷入"
            )
            vbState == "orange" -> Check(
                "Bootloader", "已解锁（verifiedbootstate=orange）", Level.OK
            )
            vbState == "green" -> Check(
                "Bootloader", "已锁（green）", Level.WARN, "先解锁 bootloader 再刷入"
            )
            oemAllowed == "0" -> Check(
                "Bootloader", "OEM 解锁已允许，实际锁状态未知", Level.UNKNOWN,
                "到开发者选项确认「OEM 解锁」与 fastboot 状态"
            )
            secureBoot == "1" && vbState == null -> Check("Bootloader", "可能已锁", Level.WARN)
            props.isNotEmpty() -> Check("Bootloader", "无法确定", Level.UNKNOWN)
            else -> Check("Bootloader", "无法读取系统属性", Level.UNKNOWN)
        }
    }

    private fun verifiedBoot(props: Map<String, String>, cmdline: String): Check {
        val state = props["ro.boot.verifiedbootstate"]
            ?: props["ro.boot.verified.boot.state"]
        val deviceState = props["ro.boot.vbmeta.device_state"]
        val level = when (state) {
            "orange" -> Level.OK
            "green", "yellow" -> Level.WARN
            else -> Level.UNKNOWN
        }
        val value = buildString {
            append(state ?: "未知")
            if (deviceState != null) append("，vbmeta=$deviceState")
        }
        return Check("verifiedbootstate", value, level)
    }

    // ---------------------------------------------------------------- sources

    /** Reads all properties via `getprop`. Empty map when it cannot be run. */
    fun readProps(): Map<String, String> {
        val out = mutableMapOf<String, String>()
        try {
            val p = ProcessBuilder("getprop").redirectErrorStream(true).start()
            BufferedReader(InputStreamReader(p.inputStream)).useLines { lines ->
                lines.forEach { line ->
                    // format: [key]: [value]
                    val k = line.indexOf("]: [")
                    if (!line.startsWith("[") || k < 0) return@forEach
                    val key = line.substring(1, k)
                    val value = line.substring(k + 4).removeSuffix("]")
                    out[key] = value
                }
            }
            p.waitFor()
        } catch (e: Throwable) {
            // getprop is always available, but stay defensive
        }
        return out
    }

    private fun readCmdline(): String = try {
        File("/proc/cmdline").readText()
    } catch (e: Throwable) {
        ""
    }

    /** Raw /proc/cmdline preview for the log pane. */
    fun cmdlinePreview(): String = readCmdline().take(400)

    /** All security-relevant props, for the log pane. */
    fun relevantPropDump(): String {
        val keys = listOf(
            // AVB implementation vs vbmeta structure version
            "ro.boot.avb_version",
            "ro.boot.vbmeta.avb_version",
            "ro.boot.vbmeta.device_state",
            "ro.boot.vbmeta.hash_alg",
            "ro.boot.vbmeta.size",
            "ro.boot.vbmeta.invalidate_on_error",
            // lock / verity state
            "ro.boot.verifiedbootstate",
            "ro.boot.flash.locked",
            "ro.boot.veritymode",
            "ro.boot.veritymode.managed",
            "ro.boot.secureboot",
            "sys.oem_unlock_allowed",
            // selinux / crypto
            "ro.boot.selinux",
            "ro.build.selinux",
            "ro.crypto.state"
        )
        val props = readProps()
        val lines = mutableListOf<String>()
        lines.add("getprop:")
        lines.addAll(keys.mapNotNull { k -> props[k]?.let { "$k = $it" } })

        // raw sysfs values, so mismatches are obvious
        lines.add("/sys/fs/selinux/enforce = " + readSysfs("/sys/fs/selinux/enforce"))
        val status = readSysfs("/proc/self/status")
        Regex("^(Seccomp\\S*:.*)$", RegexOption.MULTILINE).findAll(status).forEach {
            lines.add(it.groupValues[1].trim())
        }
        return lines.joinToString("\n")
    }

    private fun readSysfs(path: String): String = try {
        File(path).readText().trim().ifEmpty { "(空)" }
    } catch (e: Throwable) {
        "(不可读)"
    }
}