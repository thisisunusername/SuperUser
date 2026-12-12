// SPDX-FileCopyrightText: 2026 zyn
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.zyn.superusermanager.allowlist

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.DividerItemDecoration
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.zyn.superusermanager.R

/**
 * SuperUser (授权管理) screen.
 *
 * Always reachable from the main screen; when the device has no working root
 * the list is shown read-only and every toggle is disabled with an explanation.
 */
class SuperUserActivity : AppCompatActivity() {

    private lateinit var store: AllowListStore
    private lateinit var rootState: RootState
    private lateinit var adapter: AllowListAdapter
    private lateinit var banner: TextView
    private lateinit var statusText: TextView
    private lateinit var showSystem: CheckBox
    private lateinit var searchBox: EditText

    private var editable = false
    private var all: List<AllowEntry> = emptyList()
    private var query: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_superuser)
        supportActionBar?.title = "超级用户"
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        store = AllowListStore()
        rootState = RootState(this)

        banner = findViewById(R.id.rootBanner)
        statusText = findViewById(R.id.allowStatus)
        showSystem = findViewById(R.id.showSystem)
        searchBox = findViewById(R.id.searchBox)
        val list: RecyclerView = findViewById(R.id.allowList)

        val state = rootState.detect()
        editable = state.rooted && store.isWritable(rootState.fallbackDir())

        banner.text = when {
            !state.rooted ->
                "⚠ 未检测到 Root\n当前为只读模式，授权不会被 suu 守护进程执行。\n请先在主界面修补 boot 镜像并刷入。"
            !editable ->
                "⚠ ${AllowListStore.SYSTEM_PATH} 不可写\n改动保存在应用私有目录，仅预览使用。"
            else ->
                "✓ Root 可用（${state.manager}）\n列表改动会写入 ${AllowListStore.SYSTEM_PATH}"
        }

        adapter = AllowListAdapter(emptyList(), editable) { entry, granted ->
            save(entry.packageName, granted)
        }

        list.layoutManager = LinearLayoutManager(this)
        list.addItemDecoration(DividerItemDecoration(this, DividerItemDecoration.VERTICAL))
        list.adapter = adapter

        showSystem.setOnCheckedChangeListener { _, _ -> reload() }
        searchBox.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                query = s?.toString()?.trim()?.lowercase() ?: ""
                applyFilter()
            }

            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })

        reload()
    }

    private fun reload() {
        all = store.buildEntries(
            packageManager,
            rootState.fallbackDir(),
            packageName,
            includeSystem = showSystem.isChecked
        )
        applyFilter()
    }

    private fun applyFilter() {
        val shown = if (query.isEmpty()) all else all.filter {
            it.label.lowercase().contains(query) || it.packageName.lowercase().contains(query)
        }
        adapter.submit(shown)
        val granted = shown.count { it.granted }
        val sysCount = shown.count { it.isSystem }
        statusText.text = "共 ${shown.size} 个应用（系统 $sysCount），已授权 $granted 个"
    }

    private fun save(pkg: String, granted: Boolean) {
        if (!editable) {
            Toast.makeText(this, "当前无 Root，无法修改授权", Toast.LENGTH_SHORT).show()
            return
        }
        val current = store.read(rootState.fallbackDir()).toMutableMap()
        current[pkg] = granted
        if (!store.write(rootState.fallbackDir(), current)) {
            Toast.makeText(this, "写入失败（需要 root 或 /data/adb 可写）", Toast.LENGTH_SHORT).show()
        }
        reload()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }
}