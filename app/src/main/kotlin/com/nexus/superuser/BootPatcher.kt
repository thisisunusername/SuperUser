package com.nexus.superuser

import android.content.Context
import java.io.File

class BootPatcher(private val context: Context) {
    companion object {
        private const val MAGISKBOOT = "magiskboot"
        private const val UNPACKBootImg = "unpack_boot_img"
        private const val PACKBootImg = "pack_boot_img"
        private const val PATCHBootsImg = "patch_boots.img"
        private const val PATCHBootImg = "patch_boot.img"
        private const val BU = "backup_ramdisk"
        private const val INJECT = "inject"
    }

    private val workDir = "${context.filesDir}/work"
    private val toolsDir = "$workDir/tools"
    private val workingDir = File(workDir)

    init {
        if (!workingDir.exists()) {
            workingDir.mkdirs()
        }
        if (!File(toolsDir).exists()) {
            File(toolsDir).mkdirs()
        }
    }

    fun isBootImage(img: File): Boolean {
        return img.exists() && isElfBinary(img) || hasBootHeaders(img)
    }

    private fun isElfBinary(file: File): Boolean {
        return file.length() >= 4 && file.readBytes().take(4).contentEquals(byteArrayOf(0x7f, 0x45, 0x4c, 0x46))
    }

    private fun hasBootHeaders(file: File): Boolean {
        return file.length() >= 0x800 && 
               file.readBytes().get(0x200 until 0x800).containsAll(byteArrayOf(0x53, 0x50, 0x41, 0x4e, 0x53, 0x48, 0x49, 0x4e, 0x56))
    }

    fun preparePatching(img: File, outputName: String): File {
        val output = File(toolsDir, outputName)
        img.copyTo(output, overwrite = true)
        return output
    }

    fun clearWorkDir() {
        if (workDir.exists()) {
            workDir.listFiles()?.forEach { it.deleteRecursively() }
        }
        File(toolsDir).deleteRecursively()
        workingDir.mkdirs()
    }
}