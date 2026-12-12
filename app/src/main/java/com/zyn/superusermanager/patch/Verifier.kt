// SPDX-FileCopyrightText: 2026 zyn
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.zyn.superusermanager.patch

import android.content.Context
import java.io.File

/**
 * Validates a freshly patched image by unpacking it again and checking that
 * every injected component is really there and readable by init.
 */
class Verifier(private val context: Context) {

    data class Report(
        val ok: Boolean,
        val reason: String,
        val messages: List<String>,
        val details: Map<String, String>
    )

    private val magisk = MagiskBoot(context)

    fun verify(patched: File, mode: PatchMode, kmi: Kmi? = null, koPath: String? = null): Report {
        val messages = mutableListOf<String>()
        val details = mutableMapOf<String, String>()

        if (!patched.exists() || patched.length() == 0L) {
            return Report(false, "输出镜像为空", messages, details)
        }
        details["patched_size"] = patched.length().toString()

        val dir = File(context.filesDir, "verify").apply {
            if (exists()) deleteRecursively()
            mkdirs()
        }

        val unpack = magisk.unpack(patched, dir)
        messages.add("重新解包: ${if (unpack.ok) "成功" else "失败"}")
        if (!unpack.ok) {
            return Report(false, "重新解包失败: ${unpack.output.take(200)}", messages, details)
        }

        val cpio = File(dir, MagiskBoot.RAMDISK_CPIO)
        if (!cpio.exists()) {
            return Report(false, "修补后镜像缺少 ramdisk", messages, details)
        }
        details["ramdisk_size"] = cpio.length().toString()

        val list = magisk.list(dir).output
        if (!list.contains(RamdiskPayload.RC_NAME)) {
            return Report(false, "ramdisk 中缺少 ${RamdiskPayload.RC_NAME}", messages, details)
        }
        messages.add("已确认 ramdisk 中存在 ${RamdiskPayload.RC_NAME}")

        val rcFile = File(dir, RamdiskPayload.RC_NAME)
        if (!magisk.extract(dir, RamdiskPayload.RC_NAME).ok || !rcFile.exists()) {
            return Report(false, "无法提取 ${RamdiskPayload.RC_NAME}", messages, details)
        }
        val rc = rcFile.readText()
        if (!rc.contains("service suu_daemon")) {
            return Report(false, "rc 缺少 suu_daemon 服务", messages, details)
        }
        if (!rc.contains("socket suu stream")) {
            return Report(false, "rc 缺少 suu socket 定义", messages, details)
        }
        messages.add("rc 内容校验通过（service + socket）")

        val initRc = File(dir, "init.rc")
        if (magisk.extract(dir, "init.rc").ok && initRc.exists()) {
            if (initRc.readText().contains(RamdiskPayload.MARKER)) {
                messages.add("init.rc 已包含 import 语句")
            } else {
                messages.add("提示: init.rc 未包含 import，依赖 ROM 自动加载 rc 目录")
            }
        }

        if (list.contains("suu")) {
            messages.add("已内置 suu 守护进程")
            details["daemon"] = "bundled"
        } else {
            messages.add("未内置 suu 守护进程（稍后可由模块提供）")
            details["daemon"] = "external"
        }

        if (mode == PatchMode.KERNEL) {
            val koTarget = koPath ?: "/sbin/" + RamdiskPayload.KO_NAME
            if (!list.contains(RamdiskPayload.KO_NAME)) {
                return Report(false, "内核模式缺少 $koTarget", messages, details)
            }
            if (!rc.contains("insmod")) {
                return Report(false, "rc 中缺少 insmod 语句", messages, details)
            }
            if (!rc.contains(koTarget)) {
                messages.add("提示: rc 中 insmod 路径与预期 $koTarget 不一致")
            }
            messages.add("已确认内核模块 $koTarget 与 insmod 语句")
            details["ko_path"] = koTarget
            details["mode"] = "kernel"
            details["kmi"] = (kmi ?: Kmi.detect())?.id ?: "unknown"
        } else {
            if (rc.contains("insmod")) {
                messages.add("提示: 用户空间模式仍包含 insmod（可能重复修补）")
            }
            details["mode"] = "userspace"
        }

        return Report(true, "", messages, details)
    }
}