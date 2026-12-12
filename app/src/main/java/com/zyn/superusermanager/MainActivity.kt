// SPDX-FileCopyrightText: 2026 zyn
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.zyn.superusermanager

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.zyn.superusermanager.device.Flasher
import com.zyn.superusermanager.device.Partition
import com.zyn.superusermanager.device.PartitionScanner
import com.zyn.superusermanager.device.SecurityState
import com.zyn.superusermanager.patch.BinaryPath
import com.zyn.superusermanager.patch.BootPatcher
import com.zyn.superusermanager.patch.Kmi
import com.zyn.superusermanager.patch.ModulePath
import com.zyn.superusermanager.patch.PatchMode
import com.zyn.superusermanager.patch.BootPatcher.PatchOptions
import com.zyn.superusermanager.patch.PatchProgress
import com.zyn.superusermanager.patch.PatchResult
import java.io.File
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var securityBanner: TextView
    private lateinit var logText: TextView
    private lateinit var pickButton: Button
    private lateinit var autoButton: Button
    private lateinit var flashButton: Button
    private lateinit var backupButton: Button
    private lateinit var progress: ProgressBar

    private lateinit var kmiSpinner: Spinner
    private lateinit var suuPathSpinner: Spinner
    private lateinit var koPathSpinner: Spinner
    private lateinit var partitionSpinner: Spinner
    private lateinit var flashTarget: EditText

    private var kmiList: List<Kmi> = emptyList()
    private var autoDetect = true
    private var partitions: List<Partition> = emptyList()
    private var lastPatched: File? = null

    private val worker = Executors.newSingleThreadExecutor()
    private val scanner = PartitionScanner()
    private lateinit var flasher: Flasher

    private val pickImage = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        val target = copyToPrivate(uri)
        if (target == null) toast(getString(R.string.need_root)) else startPatch(target)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusText = findViewById(R.id.statusText)
        securityBanner = findViewById(R.id.securityBanner)
        logText = findViewById(R.id.logText)
        pickButton = findViewById(R.id.pickButton)
        autoButton = findViewById(R.id.autoButton)
        flashButton = findViewById(R.id.flashButton)
        backupButton = findViewById(R.id.backupButton)
        progress = findViewById(R.id.progress)
        kmiSpinner = findViewById(R.id.kmiSpinner)
        suuPathSpinner = findViewById(R.id.suuPathSpinner)
        koPathSpinner = findViewById(R.id.koPathSpinner)
        partitionSpinner = findViewById(R.id.partitionSpinner)
        flashTarget = findViewById(R.id.flashTarget)

        flasher = Flasher(this)

        // Everything below touches the filesystem, the package manager or runs
        // a shell command. Any failure here must never kill the activity, so
        // each step is isolated.
        statusText.text = safe("状态检测失败") { checkSU() } ?: ""
        safe("模式列表加载失败") { setupKmiSpinner() }
        safe("路径列表加载失败") { setupPathSpinners() }
        safe("分区扫描失败") { setupPartitions() }
        safe("安全状态检测失败") { showSecurityState() }

        // Surface the previous crash instead of letting it die silently.
        SuperUserApp.lastCrash(application)?.let { crash ->
            val where = SuperUserApp.crashFile(application)?.absolutePath ?: ""
            statusText.text = "上次启动崩溃（$where）：\n$crash"
            SuperUserApp.clearCrash(application)
        }

        findViewById<Button>(R.id.superuserButton).setOnClickListener {
            startActivity(
                Intent(this, com.zyn.superusermanager.allowlist.SuperUserActivity::class.java)
            )
        }

        pickButton.setOnClickListener { pickImage.launch(arrayOf("*/*")) }
        autoButton.setOnClickListener { autoPatch() }
        backupButton.setOnClickListener { backupSelected() }
        flashButton.setOnClickListener { flashPatched() }

        partitionSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, position: Int, id: Long) {
                val part = partitions.getOrNull(position) ?: return
                if (flashTarget.text.isBlank()) flashTarget.setText(part.blockDevice)
            }

            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
    }

    // ---------------------------------------------------------------- setup

    /** Runs [block], swallowing any exception so startup can never crash. */
    private fun <T> safe(label: String, block: () -> T): T? = try {
        block()
    } catch (e: Throwable) {
        logText.text = "$label: ${e.javaClass.simpleName}: ${e.message}"
        null
    }

    private fun setupKmiSpinner() {
        val bundled = BootPatcher(this).bundledKmis()
        kmiList = Kmi.values().toList()
        val labels = kmiList.map { kmi ->
            val mark = if (kmi in bundled) "✓" else "（未内置）"
            "$mark ${kmi.label}"
        }.toMutableList()
        labels.add(0, "自动检测（${Kmi.detect()?.id ?: "未知"}）")
        autoDetect = true

        kmiSpinner.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, labels
        )
        kmiSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, position: Int, id: Long) {
                autoDetect = position == 0
            }

            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
    }

    private fun setupPathSpinners() {
        suuPathSpinner.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            BinaryPath.values().map { it.display }
        )
        koPathSpinner.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            ModulePath.values().map { it.display }
        )
    }

    private fun setupPartitions() {
        worker.execute {
            val list = try {
                scanner.scan()
            } catch (e: Throwable) {
                emptyList()
            }
            val auto = try {
                scanner.autoDetect()
            } catch (e: Throwable) {
                null
            }
            runOnUiThread {
                partitions = list
                if (list.isEmpty()) {
                    partitionSpinner.adapter = ArrayAdapter(
                        this, android.R.layout.simple_spinner_dropdown_item,
                        listOf(getString(R.string.no_partition))
                    )
                    flashTarget.setText("")
                } else {
                    partitionSpinner.adapter = ArrayAdapter(
                        this, android.R.layout.simple_spinner_dropdown_item,
                        list.map { "${it.name} (${it.kind})" }
                    )
                    if (auto != null) {
                        val idx = partitions.indexOf(auto).coerceAtLeast(0)
                        partitionSpinner.setSelection(idx)
                        flashTarget.setText(auto.blockDevice)
                    }
                }
            }
        }
    }

    private fun showSecurityState() {
        val state = SecurityState()
        val report = state.inspect()
        val text = report.checks.joinToString("\n") { c ->
            val mark = when (c.level) {
                SecurityState.Level.OK -> "✓"
                SecurityState.Level.WARN -> "⚠"
                SecurityState.Level.UNKNOWN -> "?"
            }
            val hint = if (c.hint.isNotEmpty()) "\n   ${c.hint}" else ""
            "$mark ${c.title}: ${c.value}$hint"
        }
        if (text.isNotEmpty()) {
            securityBanner.text = text
            securityBanner.visibility = View.VISIBLE
        }

        // Dump the raw properties so the values can be verified.
        val dump = state.relevantPropDump()
        if (dump.isNotEmpty()) {
            logText.text = "系统属性:\n$dump"
        }
    }

    // ---------------------------------------------------------------- actions

    /** Cached result of the root probe, so repeated taps do not re-prompt su. */
    private var rootChecked: Boolean? = null

    private fun hasRootChecked(): Boolean {
        rootChecked?.let { return it }
        val ok = flasher.hasRoot()
        rootChecked = ok
        return ok
    }

    private fun selectedMode(): PatchMode =
        if (findViewById<RadioButton>(R.id.modeKernel).isChecked) PatchMode.KERNEL
        else PatchMode.USERSPACE

    private fun selectedKmi(): Kmi? {
        if (autoDetect) return Kmi.detect()
        val pos = kmiSpinner.selectedItemPosition - 1
        return if (pos in kmiList.indices) kmiList[pos] else Kmi.detect()
    }

    private fun options(): PatchOptions = PatchOptions(
        mode = selectedMode(),
        kmi = selectedKmi(),
        suuPath = BinaryPath.values().getOrElse(suuPathSpinner.selectedItemPosition) {
            BinaryPath.SBIN
        },
        koPath = ModulePath.values().getOrElse(koPathSpinner.selectedItemPosition) {
            ModulePath.SBIN
        },
        keepAvb = findViewById<CheckBox>(R.id.keepAvb).isChecked
    )

    /** Dumps the detected partition with root and patches it in one go. */
    private fun autoPatch() {
        val part = partitions.getOrNull(partitionSpinner.selectedItemPosition)
        if (part == null) {
            // Distinguish "no root" from "no partition": the scan needs no root,
            // so an empty list really means the device layout is unusual.
            toast(
                if (!hasRootChecked()) getString(R.string.need_root)
                else getString(R.string.no_partition)
            )
            return
        }
        if (!hasRootChecked()) {
            toast(getString(R.string.need_root))
            statusText.text = getString(R.string.need_root)
            return
        }

        busy(true)
        statusText.text = "备份 ${part.name} …"
        worker.execute {
            val dump = File(flasher.backupDir(), "auto-${part.name}.img")
            val r = flasher.root("dd if=${part.blockDevice} of=${dump.absolutePath} bs=4M 2>&1")
            if (!r.ok || !dump.exists() || dump.length() == 0L) {
                runOnUiThread {
                    busy(false)
                    statusText.text = "读取分区失败：${r.output.take(200)}"
                }
                return@execute
            }
            startPatchInternal(dump)
        }
    }

    private fun backupSelected() {
        val part = partitions.getOrNull(partitionSpinner.selectedItemPosition) ?: return
        busy(true)
        worker.execute {
            val f = flasher.backup(part)
            runOnUiThread {
                busy(false)
                statusText.text = if (f != null) "✓ 已备份到\n${f.absolutePath}"
                else "备份失败（需要 Root）"
            }
        }
    }

    private fun flashPatched() {
        val img = lastPatched
        if (img == null || !img.exists()) {
            toast("请先修补镜像")
            return
        }
        val target = flashTarget.text.toString().trim().ifEmpty {
            partitions.getOrNull(partitionSpinner.selectedItemPosition)?.blockDevice ?: ""
        }
        if (target.isEmpty()) {
            toast("未选择刷写目标")
            return
        }
        busy(true)
        worker.execute {
            val r = flasher.flash(img, target)
            runOnUiThread {
                busy(false)
                statusText.text = if (r.ok) "✓ 已刷入 $target\n请重启设备"
                else "✗ 刷入失败\n${r.output.take(300)}"
            }
        }
    }

    private fun startPatch(image: File) {
        busy(true)
        statusText.text = "开始修补: ${image.name}"
        worker.execute { startPatchInternal(image) }
    }

    private fun startPatchInternal(image: File) {
        val opts = options()
        val result: PatchResult = BootPatcher(this).patch(image, opts) { p: PatchProgress ->
            runOnUiThread {
                progress.progress = (p.fraction * 100).toInt()
                statusText.text = "${p.step.label}\n${p.message}"
            }
        }
        runOnUiThread { showResult(result) }
    }

    private fun showResult(r: PatchResult) {
        busy(false)
        logText.text = r.log.joinToString("\n")
        if (r.success) {
            lastPatched = r.outputImage
            statusText.text = "✓ 修补并校验成功\n\n输出文件:\n${r.outputImage?.absolutePath}"
        } else {
            statusText.text = "✗ 修补失败\n\n${r.message}"
        }
    }

    private fun busy(on: Boolean) {
        pickButton.isEnabled = !on
        autoButton.isEnabled = !on
        flashButton.isEnabled = !on
        backupButton.isEnabled = !on
        progress.visibility = if (on) ProgressBar.VISIBLE else ProgressBar.INVISIBLE
    }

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

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    // ---------------------------------------------------------------- status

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
            val p = Runtime.getRuntime().exec(arrayOf("sh", "-c", "lsmod 2>/dev/null | grep -q kernelsu"))
            if (p.waitFor() == 0) {
                sb.append("✓ 已激活(KernelSU) - 内核模块 lsmod 输出中有 kernelsu\n\n")
            }
        } catch (e: Throwable) {
            // ignore
        }

        try {
            val p = Runtime.getRuntime().exec(arrayOf("sh", "-c", "lsmod 2>/dev/null | grep -q superuser"))
            if (p.waitFor() == 0) {
                sb.append("✓ 已激活(SuperUser 内核模式) - superuser.ko 已加载\n\n")
            }
        } catch (e: Throwable) {
            // ignore
        }

        if (sb.toString().isEmpty()) {
            sb.append("❌ 未检测到 Root 管理器\n\n使用下方按钮修补 boot/init_boot 镜像")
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