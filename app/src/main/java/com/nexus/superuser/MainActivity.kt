package com.nexus.superuser

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Button
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.nexus.superuser.patch.BootPatcher
import com.nexus.superuser.patch.PatchMode
import com.nexus.superuser.patch.PatchProgress
import com.nexus.superuser.patch.PatchResult
import java.io.File
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var logText: TextView
    private lateinit var pickButton: Button
    private lateinit var progress: ProgressBar
    private val worker = Executors.newSingleThreadExecutor()

    private val pickImage = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        val target = copyToPrivate(uri)
        if (target == null) {
            toast("无法读取所选文件")
        } else {
            startPatch(target)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusText = findViewById(R.id.statusText)
        logText = findViewById(R.id.logText)
        pickButton = findViewById(R.id.pickButton)
        progress = findViewById(R.id.progress)

        statusText.text = checkSU()

        findViewById<Button>(R.id.superuserButton).setOnClickListener {
            startActivity(Intent(this, com.nexus.superuser.allowlist.SuperUserActivity::class.java))
        }

        pickButton.setOnClickListener {
            pickImage.launch(arrayOf("*/*"))
        }
    }

    /** Copies the SAF document into app storage so magiskboot can open it by path. */
    private fun copyToPrivate(uri: Uri): File? = try {
        val name = queryDisplayName(uri) ?: "image.img"
        val dir = File(filesDir, "input").apply { mkdirs() }
        val out = File(dir, name)
        contentResolver.openInputStream(uri)?.use { input ->
            out.outputStream().use { input.copyTo(it) }
        }
        out.takeIf { it.exists() && it.length() > 0 }
    } catch (e: Exception) {
        null
    }

    private fun queryDisplayName(uri: Uri): String? {
        val cursor = contentResolver.query(uri, null, null, null, null) ?: return null
        cursor.use {
            val idx = it.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && it.moveToFirst()) return it.getString(idx)
        }
        return null
    }

    private fun startPatch(image: File) {
        pickButton.isEnabled = false
        progress.visibility = ProgressBar.VISIBLE
        logText.text = ""
        val mode = selectedMode()
        statusText.text = "开始修补: ${image.name}\n模式: ${mode.label}"

        worker.execute {
            val result = BootPatcher(this).patch(image, mode) { p: PatchProgress ->
                runOnUiThread {
                    progress.progress = (p.fraction * 100).toInt()
                    statusText.text = "${p.step.label}\n${p.message}"
                }
            }
            runOnUiThread { showResult(result) }
        }
    }

    private fun selectedMode(): PatchMode =
        if (findViewById<RadioButton>(R.id.modeKernel).isChecked) PatchMode.KERNEL
        else PatchMode.USERSPACE

    private fun showResult(r: PatchResult) {
        pickButton.isEnabled = true
        logText.text = r.log.joinToString("\n")
        statusText.text = if (r.success) {
            "✓ 修补并校验成功\n\n输出文件:\n${r.outputImage?.absolutePath}"
        } else {
            "✗ 修补失败\n\n${r.message}"
        }
    }

    private fun toast(msg: String) =
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun checkSU(): String {
        val sb = StringBuilder()

        if (File("/system/xbin/su").exists()) {
            sb.append("✓ 已激活(SU模式) - /system/xbin/su 存在\n\n")
        }

        val systemSu = File("/system/bin/su")
        if (systemSu.exists()) {
            val isSuperSU = systemSu.canExecute() && checkSuperSU(systemSu)
            val isHooked = checkHooked(systemSu)

            if (isHooked) {
                sb.append("✓ 已激活(KernelSU) - /system/bin/su 已被 hook\n\n")
            } else if (isSuperSU) {
                sb.append("✓ 已激活(SuperSU) - /system/bin/su 存在且识别为 SuperSU\n\n")
            } else {
                sb.append("✓ 已激活(SU模式) - /system/bin/su 存在\n\n")
            }
        }

        if (File("/sbin/su").exists()) {
            sb.append("✓ 已激活(Magisk) - /sbin/su 存在\n\n")
        }

        try {
            val process = Runtime.getRuntime().exec(arrayOf("sh", "-c", "lsmod | grep -q kernelsu"))
            if (process.waitFor() == 0) {
                sb.append("✓ 已激活(KernelSU) - 内核模块 lsmod 输出中有 kernelsu\n\n")
            }
        } catch (e: Exception) {
            // ignore
        }

        if (sb.toString().isEmpty()) {
            sb.append("❌ 未检测到 Root 管理器\n\n使用下方按钮选择 boot/init_boot 镜像进行修补")
        }
        return sb.toString()
    }

    private fun checkSuperSU(file: File): Boolean {
        val lines = file.readLines()
        return lines.take(10).any { it.contains("#!/system/bin/sh") } &&
            lines.takeLast(10).any { it.contains("# M") }
    }

    private fun checkHooked(file: File): Boolean {
        val content = file.readText()
        return listOf(
            "ptrace", "getauxval", "readlinkat", "kmodule", "ksu",
            "seccomp", "prctl", "kernelsu", "libksu"
        ).any { content.contains(it) }
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }
}