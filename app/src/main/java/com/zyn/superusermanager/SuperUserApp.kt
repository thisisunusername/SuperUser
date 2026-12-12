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
 *
 * The file lives in the app's *external* files dir
 * (/sdcard/Android/data/<pkg>/files/last_crash.txt) so it can be pulled with a
 * file manager without root.
 */
class SuperUserApp : Application() {

    override fun onCreate() {
        super.onCreate()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                val target = crashFile(this) ?: return@setDefaultUncaughtExceptionHandler
                target.parentFile?.mkdirs()
                target.writeText("thread=${thread.name}\n\n$sw")
            } catch (e: Throwable) {
                // never let the handler itself crash
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    companion object {
        private const val NAME = "last_crash.txt"

        /** External crash file, falling back to internal storage. */
        fun crashFile(app: Application): File? {
            val base = app.getExternalFilesDir(null) ?: app.filesDir
            return File(base, NAME)
        }

        fun lastCrash(app: Application): String? {
            val f = crashFile(app) ?: return null
            return if (f.exists()) f.readText() else null
        }

        fun clearCrash(app: Application) {
            crashFile(app)?.delete()
        }
    }
}