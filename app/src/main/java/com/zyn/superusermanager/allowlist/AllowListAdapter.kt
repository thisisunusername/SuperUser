// SPDX-FileCopyrightText: 2026 zyn
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.zyn.superusermanager.allowlist

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Switch
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.zyn.superusermanager.R

/**
 * RecyclerView adapter for the allowlist. Item clicks are ignored when the
 * device has no root, and the switches are disabled in that case.
 */
class AllowListAdapter(
    private var items: List<AllowEntry>,
    private val enabled: Boolean,
    private val onToggle: (AllowEntry, Boolean) -> Unit
) : RecyclerView.Adapter<AllowListAdapter.Holder>() {

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val label: TextView = view.findViewById(R.id.appLabel)
        val pkg: TextView = view.findViewById(R.id.appPackage)
        val toggle: Switch = view.findViewById(R.id.appSwitch)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val v = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_allow, parent, false)
        return Holder(v)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = items[position]
        holder.label.text = item.label
        holder.pkg.text = item.packageName

        holder.toggle.setOnCheckedChangeListener(null)
        holder.toggle.isChecked = item.granted
        holder.toggle.isEnabled = enabled

        holder.toggle.setOnCheckedChangeListener { _, checked ->
            if (!enabled) {
                holder.toggle.isChecked = item.granted
                return@setOnCheckedChangeListener
            }
            items = items.toMutableList().also { list ->
                list[position] = item.copy(granted = checked)
            }
            onToggle(item, checked)
        }

        holder.itemView.alpha = if (enabled) 1f else 0.55f
    }

    fun submit(list: List<AllowEntry>) {
        items = list
        notifyDataSetChanged()
    }
}