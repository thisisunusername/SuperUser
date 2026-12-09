package com.nexus.superuser

import android.content.Context
import java.io.File

class RamDiskPatcher(private val context: Context) {
    private val workDir = "${context.filesDir}/work"
    private val toolsDir = "$workDir/tools"

    init {
        if (!File(workDir).exists()) {
            File(workDir).mkdirs()
            File(toolsDir).mkdirs()
        }
    }

    fun ensureTools(): File {
        val toolsFile = File(toolsDir)
        val gitkeep = File(toolsFile, ".gitkeep")
        if (!gitkeep.exists()) return toolsFile
        return workDir
    }

    fun prepareBootImage(): File {
        return File(workDir, "boot_image.img")
    }

    fun prepareInitBoot(): File {
        return File(workDir, "init_boot.img")
    }

    fun getWorkingDir(): File {
        return File(workDir)
    }
}