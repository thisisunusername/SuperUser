// SPDX-FileCopyrightText: 2026 zyn
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.zyn.superusermanager.patch

import android.content.Context
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

/**
 * Supported GKI Kernel Module Interfaces.
 *
 * Each KMI needs its own superuser.ko, because the module is linked against
 * that kernel's symbol versions. The CI compiles one module per entry and
 * bundles them under `assets/ko/superuser-<kmi>.ko`.
 */
enum class Kmi(val id: String, val kernel: String) {
    A12_510("android12-5.10", "5.10"),
    A13_510("android13-5.10", "5.10"),
    A13_515("android13-5.15", "5.15"),
    A14_515("android14-5.15", "5.15"),
    A14_61("android14-6.1", "6.1"),
    A15_66("android15-6.6", "6.6"),
    A16_612("android16-6.12", "6.12"),
    A17_618("android17-6.18", "6.18");

    val label: String get() = "$id  (kernel $kernel)"
    val fileName: String get() = "superuser-$id.ko"

    companion object {
        /** Best-effort guess from the running kernel release, e.g. "5.10.198". */
        fun detect(release: String = System.getProperty("os.version").orEmpty()): Kmi? {
            val kernel = release.substringBefore('-')
            return when {
                kernel.startsWith("6.18") -> A17_618
                kernel.startsWith("6.12") -> A16_612
                kernel.startsWith("6.6") -> A15_66
                kernel.startsWith("6.1") -> A14_61
                kernel.startsWith("5.15") -> A14_515
                kernel.startsWith("5.10") -> A12_510
                else -> null
            }
        }

        fun fromId(id: String): Kmi? = values().firstOrNull { it.id == id }
    }
}

/**
 * Locates and extracts the bundled native helpers.
 *
 * - magiskboot   : shipped as `libmagiskboot.so` in jniLibs/<abi>/
 * - superuser.ko : shipped as `assets/ko/superuser-<kmi>.ko` (one per KMI)
 */
class ToolProvider(private val context: Context) {

    companion object {
        const val MAGISKBOOT_SO = "libmagiskboot.so"
        const val MAGISKBOOT = "magiskboot"
        const val SUU = "suu"
        val SUPPORTED_ABIS = listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
    }

    private val workRoot: File by lazy {
        File(context.filesDir, "tools").apply { mkdirs() }
    }

    fun currentAbi(): String =
        android.os.Build.SUPPORTED_ABIS.firstOrNull { it in SUPPORTED_ABIS } ?: "arm64-v8a"

    /** Extracts magiskboot and returns the runnable file. */
    @Throws(IOException::class)
    fun magiskboot(): File {
        val out = File(workRoot, MAGISKBOOT)
        if (out.exists() && out.length() > 0L && out.canExecute()) return out

        val src = locateNativeLib(MAGISKBOOT_SO)
            ?: throw IOException("APK 中缺少内置 magiskboot（$MAGISKBOOT_SO，ABI=${currentAbi()}）")

        src.copyTo(out, overwrite = true)
        out.setReadable(true, true)
        out.setExecutable(true, true)
        if (!out.canExecute()) throw IOException("magiskboot 无法执行，设备 ABI 可能不受支持")
        return out
    }

    /** Optional suu daemon; returns null when this build does not bundle one. */
    fun suuOrNull(): File? {
        val bundled = locateNativeLib("libsuu.so") ?: return null
        val out = File(workRoot, SUU)
        bundled.copyTo(out, overwrite = true)
        out.setExecutable(true, true)
        return out
    }

    /** KMIs that actually have a bundled module in this APK. */
    fun bundledKmis(): List<Kmi> = Kmi.values().filter { kernelModuleOrNull(it) != null }

    /**
     * Extracts `assets/ko/superuser-<kmi>.ko` for the requested KMI.
     * Returns null when that KMI was not bundled by the build.
     */
    fun kernelModuleOrNull(kmi: Kmi): File? {
        val out = File(workRoot, kmi.fileName)
        if (out.exists() && out.length() > 0L) return out
        return try {
            context.assets.open("ko/${kmi.fileName}").use { input ->
                out.outputStream().use { input.copyTo(it) }
            }
            out.takeIf { it.length() > 0L }
        } catch (e: IOException) {
            null
        }
    }

    private fun locateNativeLib(name: String): File? {
        val abi = currentAbi()
        val candidates = listOfNotNull(
            context.applicationInfo.nativeLibraryDir?.let { File(it, name) },
            File(context.applicationInfo.dataDir, "lib/$name")
        )
        candidates.firstOrNull { it.exists() && it.length() > 0L }?.let { return it }

        // Fallback for 16 KB page builds: pull straight out of the APK.
        return try {
            val apk = context.applicationInfo.sourceDir ?: return null
            ZipFile(apk).use { zip ->
                val entry = zip.getEntry("lib/$abi/$name") ?: return null
                val out = File(workRoot, name)
                zip.getInputStream(entry).use { input ->
                    out.outputStream().use { input.copyTo(it) }
                }
                out
            }
        } catch (e: Exception) {
            null
        }
    }
}