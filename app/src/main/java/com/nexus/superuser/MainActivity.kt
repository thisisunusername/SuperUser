package com.nexus.superuser

import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import kotlin.system.exitProcess

class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        val statusTextView = TextView(this)
        statusTextView.textSize = 16f
        statusTextView.setPadding(32, 32, 32, 32)
        
        val suState = checkSU()
        statusTextView.text = "SuperUser 状态检测:\n\n$suState"
        
        setContentView(statusTextView)
    }
    
    private fun checkSU(): String {
        val sb = StringBuilder()
        
        // 检查 /system/xbin/su
        if (File("/system/xbin/su").exists()) {
            sb.append("✓ 已激活(SU模式) - /system/xbin/su 存在\n\n")
        }
        
        // 检查 /system/bin/su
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
        
        // 检查 /sbin/su
        if (File("/sbin/su").exists()) {
            sb.append("✓ 已激活(Magisk) - /sbin/su 存在\n\n")
        }
        
        // 检查 /proc/modules 或 lsmod 输出，判断是否有 kernelsu
        try {
            val process = Runtime.getRuntime().exec(arrayOf("sh", "-c", "lsmod | grep -q kernelsu"))
            val exitCode = process.waitFor()
            if (exitCode == 0) {
                sb.append("✓ 已激活(KernelSU) - 内核模块 lsmod 输出中有 kernelsu\n\n")
            }
        } catch (e: Exception) {
            // 忽略异常
        }
        
        if (sb.toString().isEmpty()) {
            sb.append("❌ 未检测到 Root 管理器\n\n")
            sb.append("请先安装 Root 管理器或修补 boot 镜像")
        }
        
        return sb.toString()
    }
    
    private fun checkSuperSU(file: File): Boolean {
        val lines = file.readLines()
        val superSUHeader = "#!/system/bin/sh"
        val superSUFooter = "# M" // SuperSU 的尾部特征
        return lines.take(10).any { it.contains(superSUHeader) } && 
               lines.takeLast(10).any { it.contains(superSUFooter) }
    }
    
    private fun checkHooked(file: File): Boolean {
        val content = file.readText()
        val hookedKeywords = listOf(
            "ptrace", "getauxval", "readlinkat", "kmodule", "ksu",
            "seccomp", "prctl", "kernelsu", "libksu"
        )
        return hookedKeywords.any { content.contains(it) }
    }
    
    override fun onBackPressed() {
        super.onBackPressed()
        Toast.makeText(this, "按返回键退出应用", Toast.LENGTH_SHORT).show()
    }
}