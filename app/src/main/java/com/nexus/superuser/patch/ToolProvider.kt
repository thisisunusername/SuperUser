package com.nexus.superuser.patch

import android.content.Context
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

/**
 * Locates and extracts the bundled magiskboot binary.
 *
 * The binary is shipped as `libmagiskboot.so` inside `jniLibs/<abi>/` so the
 * APK keeps the executable bit after installation. At runtime it is copied to
 * app storage, chmod +x'ed and verified before use.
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

    /**
     * The GKI kernel module (superuser.ko), shipped as libsuperuser_ko.so so it
     * survives installation. Returns null when the build did not produce one.
     */
    fun kernelModuleOrNull(): File? {
        val name = "libsuperuser_ko.so"
        val out = File(workRoot, "superuser.ko")
        if (out.exists() && out.length() > 0L) return out
        val bundled = locateNativeLib(name) ?: return null
        bundled.copyTo(out, overwrite = true)
        return out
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