// SPDX-FileCopyrightText: 2026 zyn
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.zyn.superusermanager.allowlist

import android.content.Context
import java.io.File

/**
 * Determines whether the device currently has a working root daemon, which is
 * required for the allowlist to be enforced at runtime.
 */
class RootState(private val context: Context) {

    data class State(
        val rooted: Boolean,
        val manager: String,
        val socketPresent: Boolean,
        val allowlistPath: String
    )

    fun detect(): State {
        val manager = when {
            File("/system/xbin/su").exists() -> "SU"
            File("/sbin/su").exists() -> "Magisk"
            File("/system/bin/su").exists() -> "SU"
            kernelSuLoaded() -> "KernelSU"
            else -> "无"
        }
        val socket = File("/dev/socket/suu").exists()
        val rooted = manager != "无" || socket
        return State(
            rooted = rooted,
            manager = manager,
            socketPresent = socket,
            allowlistPath = AllowListStore.SYSTEM_PATH
        )
    }

    private fun kernelSuLoaded(): Boolean = try {
        Runtime.getRuntime()
            .exec(arrayOf("sh", "-c", "lsmod | grep -q kernelsu"))
            .waitFor() == 0
    } catch (e: Exception) {
        false
    }

    /** Directory used for the allowlist when the system path is not writable. */
    fun fallbackDir(): File = File(context.filesDir, "allowlist").apply { mkdirs() }
}