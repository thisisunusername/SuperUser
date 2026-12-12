// SPDX-FileCopyrightText: 2026 zyn
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.zyn.superusermanager.patch

import android.content.Context
import java.io.File

/** Steps reported to the UI while patching. */
enum class PatchStep(val label: String) {
    PREPARE("准备环境"),
    EXTRACT_TOOL("释放内置 magiskboot"),
    UNPACK("解包镜像"),
    INJECT_RC("注入 init rc"),
    INJECT_DAEMON("注入 suu 守护进程"),
    INJECT_MODULE("注入内核模块"),
    REPACK("打包镜像"),
    VERIFY("校验结果"),
    DONE("完成")
}

data class PatchProgress(val step: PatchStep, val message: String = "", val fraction: Float = 0f)

data class PatchResult(
    val success: Boolean,
    val outputImage: File? = null,
    val message: String = "",
    val log: List<String> = emptyList(),
    val details: Map<String, String> = emptyMap()
)

/**
 * End-to-end boot / init_boot patcher built on the bundled magiskboot binary.
 *
 * Two backends are supported:
 *  - USERSPACE: rc + suu daemon only (no kernel modification)
 *  - KERNEL   : rc + suu daemon + superuser.ko, loaded by init; the module hooks
 *               only /system/bin/su (see su/su.ko.c)
 */
class BootPatcher(private val context: Context) {

    private val magisk = MagiskBoot(context)
    private val provider = ToolProvider(context)

    private val workRoot: File by lazy {
        File(context.filesDir, "patch").apply { mkdirs() }
    }

    fun isToolAvailable(): Boolean = try {
        provider.magiskboot().length() > 0
    } catch (e: Exception) {
        false
    }

    fun isKernelModuleAvailable(kmi: Kmi): Boolean = provider.kernelModuleOrNull(kmi) != null

    /** KMIs bundled in this APK. */
    fun bundledKmis(): List<Kmi> = provider.bundledKmis()

    fun patch(
        image: File,
        mode: PatchMode,
        kmi: Kmi?,
        onStep: (PatchProgress) -> Unit
    ): PatchResult {
        val log = mutableListOf<String>()
        val details = mutableMapOf<String, String>()

        fun step(s: PatchStep, msg: String, fraction: Float) {
            log.add("[${s.label}] $msg")
            onStep(PatchProgress(s, msg, fraction))
        }

        return try {
            step(PatchStep.PREPARE, "${image.name} · ${mode.label}", 0.02f)
            require(image.exists() && image.length() > 0L) { "镜像文件为空或不存在" }
            details["mode"] = mode.name

            val work = File(workRoot, "work_${System.currentTimeMillis()}").apply { mkdirs() }
            log.add("工作目录: ${work.absolutePath}")

            step(PatchStep.EXTRACT_TOOL, "magiskboot", 0.08f)
            magisk.binary()

            val localImage = File(work, image.name)
            image.copyTo(localImage, overwrite = true)

            step(PatchStep.UNPACK, "magiskboot unpack -h ${image.name}", 0.22f)
            val unpack = magisk.unpack(localImage, work)
            log.add(unpack.output.trim())
            if (!unpack.ok) {
                return PatchResult(false, null, "解包失败: ${unpack.output.take(300)}", log, details)
            }

            val cpio = File(work, MagiskBoot.RAMDISK_CPIO)
            if (!cpio.exists() || cpio.length() == 0L) {
                return PatchResult(
                    false, null,
                    "该镜像不包含 ramdisk，无法注入（请选择 boot 或 init_boot）",
                    log, details
                )
            }
            parseDetection(unpack.output, details)

            // 1. pick where the kernel module will live (kernel mode only)
            var koTargetDir: String? = null
            var koInsmodPath = RamdiskPayload.KO_INSMOD_PATH
            if (mode == PatchMode.KERNEL) {
                koTargetDir = pickKernelModuleDir(work, log)
                if (koTargetDir == null) {
                    return PatchResult(
                        false, null,
                        "ramdisk 中找不到可用目录（/sbin、/debug_ramdisk、/lib/modules）",
                        log, details
                    )
                }
                koInsmodPath = "/$koTargetDir/${RamdiskPayload.KO_NAME}"
                details["ko_path"] = koInsmodPath
                log.add("内核模块目标路径: $koInsmodPath")
            }

            // 2. rc file (references the resolved module path)
            step(PatchStep.INJECT_RC, "${RamdiskPayload.RC_NAME} → $koInsmodPath", 0.4f)
            val rc = File(work, RamdiskPayload.RC_NAME)
            rc.writeText(RamdiskPayload.rcContent(mode, koInsmodPath))
            val addRc = magisk.add(work, rc, RamdiskPayload.RC_NAME, "0644")
            log.add(addRc.output.trim())
            if (!addRc.ok) {
                return PatchResult(false, null, "写入 rc 失败: ${addRc.output.take(300)}", log, details)
            }

            // 2. make init import it
            val initRc = File(work, "init.rc")
            if (magisk.extract(work, "init.rc").ok && initRc.exists()) {
                val text = initRc.readText()
                if (!text.contains(RamdiskPayload.MARKER)) {
                    initRc.writeText(text + "\n" + RamdiskPayload.INIT_RC_SNIPPET)
                    magisk.add(work, initRc, "init.rc", "0750")
                    log.add("已向 init.rc 追加 import 语句")
                } else {
                    log.add("init.rc 已包含 import 语句，跳过")
                }
            } else {
                log.add("提示: 未找到 init.rc（init_boot 镜像正常情况）")
            }

            // 3. suu daemon
            step(PatchStep.INJECT_DAEMON, "suu", 0.58f)
            val daemon = provider.suuOrNull()
            if (daemon == null) {
                log.add("未内置 suu 守护进程，rc 已就绪，可由模块补充二进制")
                details["daemon"] = "external"
            } else {
                val r = magisk.add(work, daemon, "suu", "0755")
                log.add(r.output.trim())
                details["daemon"] = "bundled"
                if (!r.ok) {
                    return PatchResult(false, null, "写入守护进程失败: ${r.output.take(300)}", log, details)
                }
            }

            // 4. kernel module (kernel mode only)
            if (mode == PatchMode.KERNEL) {
                val selected = kmi ?: Kmi.detect()
                if (selected == null) {
                    return PatchResult(
                        false, null,
                        "无法识别当前内核 KMI，请手动选择对应版本",
                        log, details
                    )
                }
                step(PatchStep.INJECT_MODULE, "${RamdiskPayload.KO_NAME} (${selected.id})", 0.68f)
                details["kmi"] = selected.id
                val ko = provider.kernelModuleOrNull(selected)
                if (ko == null) {
                    return PatchResult(
                        false, null,
                        "内核模式需要 ${selected.id} 的 superuser.ko，但当前 APK 未内置\n" +
                            "请使用 CI 构建（.github/workflows/build.yml 会按 KMI 编译）",
                        log, details
                    )
                }
                magisk.cpio(work, "mkdir", koTargetDir!!, "0755")
                val target = "$koTargetDir/${RamdiskPayload.KO_NAME}"
                val r = magisk.add(work, ko, target, "0644")
                log.add(r.output.trim())
                details["ko_size"] = ko.length().toString()
                if (!r.ok) {
                    return PatchResult(false, null, "写入内核模块失败: ${r.output.take(300)}", log, details)
                }
            }

            // 5. repack
            step(PatchStep.REPACK, "", 0.78f)
            val outName = "patched_${image.name}"
            val pack = magisk.pack(work, outName)
            log.add(pack.output.trim())
            if (!pack.ok) {
                return PatchResult(false, null, "打包失败: ${pack.output.take(300)}", log, details)
            }

            val out = File(work, outName)
            if (!out.exists() || out.length() == 0L) {
                return PatchResult(false, null, "打包未生成输出文件", log, details)
            }

            // 6. verify
            step(PatchStep.VERIFY, "重新解包校验", 0.9f)
            val report = Verifier(context).verify(out, mode, kmi, koInsmodPath)
            log.addAll(report.messages)
            details.putAll(report.details)
            if (!report.ok) {
                return PatchResult(false, out, "校验失败: ${report.reason}", log, details)
            }

            val finalFile = File(context.getExternalFilesDir(null) ?: context.filesDir, outName)
            out.copyTo(finalFile, overwrite = true)

            step(PatchStep.DONE, finalFile.absolutePath, 1f)
            return PatchResult(true, finalFile, "修补并校验成功（${mode.label}）", log, details)
        } catch (e: Exception) {
            log.add("异常: ${e.message}")
            return PatchResult(false, null, e.message ?: "未知错误", log, details)
        }
    }

    /**
     * Chooses where superuser.ko should live inside the ramdisk.
     *
     * Preference order: /sbin (default), then /debug_ramdisk,
     * /first_stage_ramdisk/sbin and finally lib/modules. An existing directory
     * wins; when none exists we fall back to /sbin because init will create it.
     */
    private fun pickKernelModuleDir(work: File, log: MutableList<String>): String? {
        val listing = magisk.list(work).output
        val entries = listing.lineSequence()
            .map { it.trim().removeSuffix("/") }
            .filter { it.isNotEmpty() }
            .toSet()

        for (dir in RamdiskPayload.KO_SEARCH_DIRS) {
            val normalized = dir.trimStart('/')
            val present = entries.any { it == normalized || it.startsWith("$normalized/") }
            log.add("探测 $dir: ${if (present) "存在" else "不存在"}")
            if (present) return normalized
        }

        log.add("未探测到任何已知目录，回退到 sbin")
        return "sbin"
    }

    private fun parseDetection(output: String, into: MutableMap<String, String>) {
        output.lineSequence().forEach { line ->
            val t = line.trim()
            when {
                t.startsWith("CMDLINE") -> into["cmdline"] = t.removePrefix("CMDLINE").trim()
                t.startsWith("KERNEL_FMT") -> into["kernel"] = t.removePrefix("KERNEL_FMT").trim()
                t.startsWith("RAMDISK_FMT") -> into["ramdisk"] = t.removePrefix("RAMDISK_FMT").trim()
            }
        }
    }
}