package com.nexus.superuser

import android.content.Context
import java.io.File

class RamDiskPatchHelper(private val context: Context) {
    private val workDir = "${context.filesDir}/work"
    private val toolsDir = "$workDir/tools"

    init {
        if (!File(workDir).exists()) {
            File(workDir).mkdirs()
            File(toolsDir).mkdirs()
        }
    }

    fun getToolsDir(): File = File(toolsDir)

    fun getBootImagePath(): File = File(workDir, "boot.img")
    fun getInitBootPath(): File = File(workDir, "init_boot.img")
    
    fun getZipPath(): File = File(workDir, "ramdisk.zip")

    fun checkToolAvailable(toolName: String): Boolean {
        return File(toolsDir, toolName).exists()
    }

    fun listAvailableTools(): List<String> {
        val tools = File(toolsDir).listFiles() ?: emptyArray()
        return tools.filter { it.extension != null && it.extension != "" }.map { it.name }
    }
}