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
        return Report(checks)
    }

    // ---------------------------------------------------------------- checks

    private fun avb(props: Map<String, String>, cmdline: String): Check {
        val vbmeta = listOf(
            "/dev/block/by-name/vbmeta",
            "/dev/block/by-name/vbmeta_a",
            "/dev/block/bootdevice/by-name/vbmeta",
            "/dev/block/bootdevice/by-name/vbmeta_a"
        ).firstOrNull { File(it).exists() }

        // getprop exposes the vbmeta version when AVB is active
        val ver = props["ro.boot.vbmeta.avb_version"]
            ?: props["ro.boot.vbmeta.version"]
        val hasAvb = vbmeta != null || ver != null || props.containsKey("ro.boot.vbmeta.digest")
        val disabled = props["ro.boot.vbmeta.disable"] == "1" ||
            props["ro.vbmeta.disable"] == "true"

        return when {
            disabled -> Check("AVB", "已禁用", Level.OK, "可自由修改 boot")
            hasAvb -> {
                val extra = listOfNotNull(
                    ver?.let { "版本 $it" },
                    props["ro.boot.vbmeta.device_state"]?.let { "状态 $it" }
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
        // ro.boot.flash.locked / ro.boot.verifiedbootstate are the canonical flags
        val locked = props["ro.boot.flash.locked"]
        val vbState = props["ro.boot.verifiedbootstate"]
        val secureBoot = props["ro.boot.secureboot"]
        val userNotAllowed = props["sys.oem_unlock_allowed"]

        return when {
            locked == "0" -> Check("Bootloader", "已解锁（flash.locked=0）", Level.OK)
            locked == "1" -> Check(
                "Bootloader", "已锁（flash.locked=1）", Level.WARN,
                "锁定状态下修改 boot 会触发验证失败，先解锁"
            )
            vbState == "orange" -> Check(
                "Bootloader", "已解锁（verifiedbootstate=orange）", Level.OK
            )
            vbState == "green" -> Check(
                "Bootloader", "已锁（green）", Level.WARN, "先解锁 bootloader 再刷入"
            )
            // OEM unlock switch state is a useful hint when the above are absent
            userNotAllowed == "0" -> Check(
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
            "ro.boot.verifiedbootstate",
            "ro.boot.flash.locked",
            "ro.boot.veritymode",
            "ro.boot.vbmeta.avb_version",
            "ro.boot.vbmeta.device_state",
            "ro.boot.veritymode.managed",
            "ro.crypto.state"
        )
        val props = readProps()
        return keys.mapNotNull { k -> props[k]?.let { "$k = $it" } }.joinToString("\n")
    }
}