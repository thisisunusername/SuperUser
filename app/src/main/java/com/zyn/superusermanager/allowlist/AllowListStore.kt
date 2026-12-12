// SPDX-FileCopyrightText: 2026 zyn
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.zyn.superusermanager.allowlist

import android.content.pm.PackageManager
import java.io.File

/** One entry of the SuperUser allowlist: an app that may use root. */
data class AllowEntry(
    val packageName: String,
    val label: String,
    val granted: Boolean,
    val isSystem: Boolean = false
)

/**
 * Persists /data/adb/superuser_allowlist.txt compatible entries.
 *
 * File format (one record per line):
 *   `<packageName>|<uid>|<grants>`
 * where grants is 1 (allowed) or 0 (denied). A leading `#` marks a comment.
 *
 * When the file is not writable (no root), the app falls back to its own
 * private storage so the UI keeps working in read-only mode.
 */
class AllowListStore {

    companion object {
        const val SYSTEM_PATH = "/data/adb/superuser_allowlist.txt"
        const val SEP = "|"
    }

    private var cachedFile: File? = null

    /** Returns the file currently in use, preferring the system one. */
    fun targetFile(fallbackDir: File): File {
        cachedFile?.let { return it }
        val system = File(SYSTEM_PATH)
        val file = if (system.parentFile?.canWrite() == true) {
            system
        } else {
            File(fallbackDir, "superuser_allowlist.txt").also { fallbackDir.mkdirs() }
        }
        cachedFile = file
        return file
    }

    fun isWritable(fallbackDir: File): Boolean =
        targetFile(fallbackDir).let { !it.exists() || it.canWrite() } &&
            targetFile(fallbackDir).parentFile?.canWrite() == true

    fun read(fallbackDir: File): MutableMap<String, Boolean> {
        val map = mutableMapOf<String, Boolean>()
        val file = targetFile(fallbackDir)
        if (!file.exists()) return map
        return try {
            file.readLines().forEach { line ->
                val t = line.trim()
                if (t.isEmpty() || t.startsWith("#")) return@forEach
                val parts = t.split(SEP)
                if (parts.size >= 3) {
                    map[parts[0]] = parts[2].trim() == "1"
                } else if (parts.size == 1) {
                    map[parts[0]] = true
                }
            }
            map
        } catch (e: Exception) {
            map
        }
    }

    fun write(fallbackDir: File, entries: Map<String, Boolean>): Boolean {
        val file = targetFile(fallbackDir)
        return try {
            file.parentFile?.mkdirs()
            val sb = StringBuilder()
            sb.append("# SuperUser allowlist - managed by the SuperUser app\n")
            sb.append("# <package>|<uid>|<granted>\n")
            entries.forEach { (pkg, granted) ->
                sb.append(pkg).append(SEP).append(0).append(SEP)
                    .append(if (granted) 1 else 0).append('\n')
            }
            file.writeText(sb.toString())
            true
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Builds the list of installed user apps combined with stored grants.
     * The SuperUser app itself is excluded.
     */
    fun buildEntries(
        pm: PackageManager,
        fallbackDir: File,
        selfPackage: String,
        includeSystem: Boolean = true
    ): List<AllowEntry> {
        val stored = read(fallbackDir)
        val result = mutableListOf<AllowEntry>()

        val apps = pm.getInstalledApplications(PackageManager.GET_META_DATA)
        for (app in apps) {
            if (app.packageName == selfPackage) continue
            val isSystem = (app.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
            if (isSystem && !includeSystem) continue
            val label = pm.getApplicationLabel(app).toString()
            result.add(AllowEntry(app.packageName, label, stored[app.packageName] ?: false, isSystem))
        }

        // include stored packages that are no longer installed
        stored.forEach { (pkg, granted) ->
            if (result.none { it.packageName == pkg }) {
                result.add(AllowEntry(pkg, "$pkg (未安装)", granted))
            }
        }

        return result.sortedBy { it.label.lowercase() }
    }
}