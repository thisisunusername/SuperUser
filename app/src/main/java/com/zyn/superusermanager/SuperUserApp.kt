// SPDX-FileCopyrightText: 2026 zyn
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.zyn.superusermanager

import android.app.Application
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/**
 * Records uncaught exceptions to a file so a crash report survives the process
 * dying, and lets the UI show it on next launch instead of dying silently.
 */
class SuperUserApp : Application() {

    override fun onCreate() {
        super.onCreate()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                File(filesDir, "last_crash.txt").writeText(
                    "thread=${thread.name}\n\n" + sw.toString()
                )
            } catch (e: Throwable) {
                // never let the handler itself crash
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    companion object {
        fun lastCrash(dir: File): String? {
            val f = File(dir, "last_crash.txt")
            return if (f.exists()) f.readText() else null
        }

        fun clearCrash(dir: File) {
            File(dir, "last_crash.txt").delete()
        }
    }
}