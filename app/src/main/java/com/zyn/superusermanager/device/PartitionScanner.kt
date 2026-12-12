// SPDX-FileCopyrightText: 2026 zyn
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.zyn.superusermanager.device

import java.io.File

/**
 * A bootable partition that can be dumped / patched.
 */
data class Partition(
    val name: String,
    val blockDevice: String,
    val size: Long,
    val kind: Kind
) {
    enum class Kind {
        BOOT, INIT_BOOT, RAMDISK, OTHER
    }

    val display: String
        get() = "$name  ($kind, ${size / (1024 * 1024)} MB)\n$blockDevice"
}

/**
 * Finds boot / init_boot / ramdisk partitions without root.
 *
 * Order of discovery:
 *  1. /dev/block/by-name (most devices)
 *  2. /dev/block/bootdevice/by-name (Qualcomm)
 *  3. /dev/block/platform/<soc>/<controller>/by-name (older devices)
 *
 * The kernel already resolves these symlinks for any app that can stat them,
 * so no root is required just to enumerate names.
 */
class PartitionScanner {

    private val candidates = listOf(
        "/dev/block/by-name",
        "/dev/block/bootdevice/by-name",
        "/dev/block/mapper"
    )

    fun scan(): List<Partition> {
        val found = linkedMapOf<String, Partition>()

        for (base in candidates) {
            val dir = File(base)
            if (!dir.isDirectory) continue
            val files = try {
                dir.listFiles()
            } catch (e: Throwable) {
                // SELinux can forbid listing /dev/block for untrusted apps
                null
            } ?: continue
            files.forEach { f ->
                val top = f.name.uppercase()
                val kind = classify(top)
                if (kind == Partition.Kind.OTHER) return@forEach
                val target = try {
                    f.canonicalPath
                } catch (e: Throwable) {
                    f.absolutePath
                }
                found[f.name] = Partition(
                    name = f.name,
                    blockDevice = target,
                    size = sizeOf(target),
                    kind = kind
                )
            }
        }

        // Some vivo / Huawei ROMs name the ramdisk partition differently.
        if (found.keys.none { it.equals("ramdisk", true) }) {
            for (base in listOf("/dev/block/by-name", "/dev/block/bootdevice/by-name")) {
                val d = File(base)
                if (!d.isDirectory) continue
                val files = try {
                    d.listFiles()
                } catch (e: Throwable) {
                    null
                } ?: continue
                files.forEach { f ->
                    val n = f.name.lowercase()
                    if (n.contains("ramdisk") || n.contains("initboot") || n.contains("vbmeta")) {
                        val target = try { f.canonicalPath } catch (e: Throwable) { f.absolutePath }
                        found[f.name] = Partition(
                            f.name, target, sizeOf(target), classify(f.name.uppercase())
                        )
                    }
                }
            }
        }

        return found.values.sortedWith(
            compareBy({ it.kind.ordinal }, { it.name })
        )
    }

    /** Best-guess partition for automatic patching, in priority order. */
    fun autoDetect(): Partition? {
        val all = scan()
        return all.firstOrNull { it.kind == Partition.Kind.INIT_BOOT }
            ?: all.firstOrNull { it.kind == Partition.Kind.BOOT }
            ?: all.firstOrNull { it.kind == Partition.Kind.RAMDISK }
    }

    private fun classify(upper: String): Partition.Kind = when {
        upper.contains("INIT_BOOT") || upper.contains("INITBOOT") -> Partition.Kind.INIT_BOOT
        upper == "BOOT" || upper == "BOOT_A" || upper == "BOOT_B" -> Partition.Kind.BOOT
        upper.contains("RAMDISK") -> Partition.Kind.RAMDISK
        else -> Partition.Kind.OTHER
    }

    private fun sizeOf(path: String): Long = try {
        File(path).length()
    } catch (e: Exception) {
        0L
    }

    /** Splits "boot_a" into ("boot", "a"); returns null when unsuffixed. */
    fun slotSuffix(name: String): Pair<String, String?> {
        val m = Regex("^(.+)_(a|b)$", RegexOption.IGNORE_CASE).find(name) ?: return name to null
        return m.groupValues[1] to m.groupValues[2].lowercase()
    }
}