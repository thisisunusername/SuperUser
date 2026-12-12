// SPDX-FileCopyrightText: 2026 zyn
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.zyn.superusermanager.patch

import android.content.Context
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Thin wrapper around the bundled magiskboot binary.
 *
 * magiskboot works on the current working directory (it creates `kernel`,
 * `ramdisk.cpio`, `dtb`, ...), so every command is executed with the patch
 * work directory as cwd. No root is needed for unpack / cpio / repack.
 */
class MagiskBoot(private val context: Context) {

    companion object {
        const val RAMDISK_CPIO = "ramdisk.cpio"
        const val KERNEL = "kernel"
        const val DTB = "dtb"
        const val SECOND = "second"
        const val RECOVERY_DTBO = "recovery_dtbo"
        const val TIMEOUT_MS = 300_000L
    }

    data class Result(val ok: Boolean, val exitCode: Int, val output: String)

    private val provider = ToolProvider(context)

    fun binary(): File = provider.magiskboot()

    fun run(cwd: File, vararg args: String): Result {
        val bin = try {
            binary()
        } catch (e: IOException) {
            return Result(false, -1, e.message ?: "缺少 magiskboot")
        }
        val cmd = mutableListOf(bin.absolutePath)
        cmd.addAll(args)
        return try {
            val p = ProcessBuilder(cmd)
                .directory(cwd)
                .redirectErrorStream(true)
                .start()
            val text = p.inputStream.bufferedReader().use { it.readText() }
            val done = p.waitFor(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            if (!done) p.destroyForcibly()
            val code = if (done) p.exitValue() else -1
            Result(done && code == 0, code, text)
        } catch (e: Exception) {
            Result(false, -1, e.message ?: "magiskboot 启动失败")
        }
    }

    /** Unpacks [image] into [workDir]; the image is copied there first. */
    fun unpack(image: File, workDir: File): Result {
        workDir.mkdirs()
        val local = File(workDir, image.name)
        if (local.absolutePath != image.absolutePath) {
            image.copyTo(local, overwrite = true)
        }
        return run(workDir, "unpack", "-h", local.name)
    }

    /** Repacks the work directory into [outName] inside that directory. */
    /**
     * Repacks the work directory into [outName].
     *
     * @param extra additional flags placed after `repack`, e.g. "-n" to skip
     *              the AVB footer rebuild when verification is disabled.
     */
    fun pack(workDir: File, outName: String, extra: List<String> = emptyList()): Result {
        val args = mutableListOf("repack", "-h")
        // magiskboot uses -n to leave the AVB footer untouched/removed
        extra.forEach { flag ->
            when (flag) {
                "--no-avb" -> args.add("-n")
                else -> args.add(flag)
            }
        }
        args.add(outName)
        return run(workDir, *args.toTypedArray())
    }

    fun cpio(workDir: File, vararg args: String): Result =
        run(workDir, "cpio", *args)

    /** Lists the entries of ramdisk.cpio. */
    fun list(workDir: File): Result = cpio(workDir, RAMDISK_CPIO)

    /**
     * Extracts [name] from ramdisk.cpio into the work directory.
     * magiskboot refuses to overwrite, so any stale file is removed first.
     */
    fun extract(workDir: File, name: String): Result {
        File(workDir, name).takeIf { it.exists() }?.delete()
        return cpio(workDir, "extract", RAMDISK_CPIO, name)
    }

    /** Adds or replaces [targetName] inside ramdisk.cpio using [file]. */
    fun add(workDir: File, file: File, targetName: String, mode: String = "0644"): Result {
        val local = if (file.parentFile?.absolutePath == workDir.absolutePath) file
        else file.copyTo(File(workDir, file.name), overwrite = true)
        return cpio(workDir, "add", mode, local.name, targetName)
    }

    fun remove(workDir: File, targetName: String): Result =
        cpio(workDir, "rm", targetName)
}