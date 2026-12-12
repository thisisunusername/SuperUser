// SPDX-FileCopyrightText: 2026 zyn
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.zyn.superusermanager.device

import android.content.Context
import java.io.File

/**
 * Reads and writes boot partitions.
 *
 * Everything goes through `su -c` because /dev/block nodes are root-only on
 * production builds. The app never opens the raw device itself, so a failed
 * su simply reports "需要 Root".
 */
class Flasher(private val context: Context) {

    data class Result(val ok: Boolean, val output: String)

    /** Runs a shell command as root, returning the combined output. */
    fun root(command: String): Result = try {
        val p = ProcessBuilder("su", "-c", command)
            .redirectErrorStream(true)
            .start()
        val text = p.inputStream.bufferedReader().use { it.readText() }
        val code = p.waitFor()
        Result(code == 0, text.trim())
    } catch (e: Exception) {
        Result(false, e.message ?: "无法执行 su")
    }

    fun hasRoot(): Boolean = root("id").let { it.ok && it.output.contains("uid=0") }

    /** Dumps [partition] into app-external storage and returns the file. */
    fun backup(partition: Partition): File? {
        val dir = backupDir()
        val stamp = System.currentTimeMillis()
        val out = File(dir, "${partition.name}-$stamp.img")
        val r = root("dd if=${partition.blockDevice} of=${out.absolutePath} bs=4M 2>&1")
        if (!r.ok || !out.exists() || out.length() == 0L) {
            out.delete()
            return null
        }
        return out
    }

    /**
     * Writes [image] into [target]. [target] is normally a Partition.blockDevice
     * but the UI also allows a free-form path for unusual devices.
     */
    fun flash(image: File, target: String): Result {
        if (!image.exists() || image.length() == 0L) return Result(false, "镜像文件不存在")
        if (target.isBlank()) return Result(false, "目标路径为空")

        // sanity: refuse to write to something that is clearly not a block device
        val safe = target.startsWith("/dev/block/") || target.startsWith("/dev/")
        if (!safe) return Result(false, "目标必须是 /dev/ 下的块设备路径")

        val r = root("dd if=${image.absolutePath} of=$target bs=4M 2>&1; sync")
        return Result(r.ok, r.output)
    }

    fun backupDir(): File =
        File(context.getExternalFilesDir(null) ?: context.filesDir, "backup").apply { mkdirs() }

    fun listBackups(): List<File> =
        backupDir().listFiles { f -> f.isFile && f.name.endsWith(".img") }
            ?.sortedByDescending { it.lastModified() } ?: emptyList()
}