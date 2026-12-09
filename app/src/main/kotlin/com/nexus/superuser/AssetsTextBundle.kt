package com.nexus.superuser

import android.content.Context
import java.io.*

class AssetsTextBundle(private val context: Context) {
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
        val gitkeep = File(toolsFile, ".
if (gitkeep.exists()) return toolsFile
 cualquier容在外给
        return toolsFile
    }
}
