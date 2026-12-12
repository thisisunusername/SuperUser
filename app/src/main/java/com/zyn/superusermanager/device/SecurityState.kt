// SPDX-FileCopyrightText: 2026 zyn
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.zyn.superusermanager.device

import java.io.File

/**
 * Collects the security-relevant device state that decides whether a patched
 * boot image will actually boot.
 *
 * Everything here is best effort: any unreadable source simply yields
 * "unknown" instead of failing.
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
        /** True when something is likely to block a modified boot image. */
        val blocksBoot: Boolean
            get() = checks.any {
                it.level == Level.WARN && (it.title.contains("AVB") ||
                    it.title.contains("dm-verity") ||
                    it.title.contains("Bootloader"))
            }
    }

    fun inspect(): Report {
        val checks = mutableListOf<Check>()
        checks += avb()
        checks += dmVerity()
        checks += bootloader()
        checks += verifiedBootState()
        return Report(checks)
    }

    /** AVB: vbmeta presence plus the verity mode reported by the kernel. */
    private fun avb(): Check {
        val vbmeta = listOf(
            "/dev/block/by-name/vbmeta",
            "/dev/block/bootdevice/by-name/vbmeta"
        ).firstOrNull { File(it).exists() }

        val cmdline = readCmdline()
        val hasAvb = vbmeta != null || cmdline.contains("androidboot.vbmeta")
        val disabled = cmdline.contains("androidboot.vbmeta.disable") ||
            cmdline.contains("androidboot.vbmeta.avb_version=1.0")

        return when {
            !hasAvb -> Check("AVB（Android Verified Boot）", "未检测到", Level.OK, "可自由修改 boot")
            disabled -> Check("AVB（Android Verified Boot）", "已存在但被禁用", Level.OK)
            else -> Check(
                "AVB（Android Verified Boot）", "已启用", Level.WARN,
                "修补后需同步处理 vbmeta（禁用校验），否则可能无法开机"
            )
        }
    }

    /** dm-verity: kernel cmdline flag, or the dm device tree. */
    private fun dmVerity(): Check {
        val cmdline = readCmdline()
        val byCmdline = cmdline.contains("androidboot.veritymode=enforcing")
        val byProp = readProp("/proc/mounts").contains("dm-verity")

        return when {
            byCmdline || byProp -> Check(
                "dm-verity", "已开启", Level.WARN,
                "需使用 disable-verity 或修补 vbmeta"
            )
            cmdline.contains("androidboot.veritymode=disabled") ->
                Check("dm-verity", "已关闭", Level.OK)
            else -> Check("dm-verity", "未检测到/未知", Level.UNKNOWN)
        }
    }

    /** Bootloader lock state from cmdline or the device property. */
    private fun bootloader(): Check {
        val cmdline = readCmdline()
        val locked = cmdline.contains("androidboot.verifiedbootstate=green") &&
            !cmdline.contains("androidboot.flash.locked=0")
        val unlockedFlag = cmdline.contains("androidboot.flash.locked=0") ||
            cmdline.contains("androidboot.verifiedbootstate=orange")

        return when {
            unlockedFlag -> Check("Bootloader", "已解锁", Level.OK)
            locked -> Check(
                "Bootloader", "已锁（状态未知/可能锁定）", Level.WARN,
                "锁定状态下修改 boot 可能触发验证失败"
            )
            else -> Check("Bootloader", "无法确定", Level.UNKNOWN)
        }
    }

    private fun verifiedBootState(): Check {
        val cmdline = readCmdline()
        val m = Regex("androidboot\\.verifiedbootstate=(\\w+)").find(cmdline)
        val state = m?.groupValues?.get(1) ?: "未知"
        val level = when (state) {
            "orange" -> Level.OK
            "green", "yellow" -> Level.WARN
            else -> Level.UNKNOWN
        }
        return Check("verifiedbootstate", state, level)
    }

    private fun readCmdline(): String = try {
        File("/proc/cmdline").readText()
    } catch (e: Exception) {
        ""
    }

    private fun readProp(path: String): String = try {
        File(path).readText()
    } catch (e: Exception) {
        ""
    }

    /** Raw /proc/cmdline, used by the UI for debugging. */
    fun cmdlinePreview(): String = readCmdline().take(400)
}