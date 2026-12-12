// SPDX-FileCopyrightText: 2026 zyn
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.zyn.superusermanager.patch

/** Which backend gets embedded into the patched ramdisk. */
enum class PatchMode(val label: String, val description: String) {
    USERSPACE(
        "用户空间模式",
        "只注入 init rc 与 suu 守护进程，不需要内核模块，兼容性最好"
    ),
    KERNEL(
        "内核模式",
        "注入 init rc、suu 守护进程和 superuser.ko，由 init 加载模块，" +
            "内核仅 hook /system/bin/su"
    )
}

/**
 * Install locations for the suu daemon.
 *
 * Mirrors [ModulePath] so both binaries always agree on where they live, minus
 * /lib/modules which is meant for kernel modules only.
 */
enum class BinaryPath(val path: String, val note: String) {
    SBIN("/sbin", "ramdisk 内 /sbin，最通用"),
    DEBUG_RAMDISK("/debug_ramdisk", "A/B 设备分离 ramdisk"),
    FIRST_STAGE("/first_stage_ramdisk/sbin", "第一段 init 可见"),
    DATA_ADB("/data/adb", "持久化 /data/adb，依赖 /data 挂载");

    val display: String get() = "$path  —  $note"

    val normalized: String get() = path.trimStart('/')

    companion object {
        fun fromPath(p: String?): BinaryPath? =
            values().firstOrNull { it.path == p || it.normalized == p?.trimStart('/') }
    }
}

/** Default install locations offered for the kernel module. */
enum class ModulePath(val dir: String, val note: String) {
    SBIN("/sbin", "ramdisk 内 /sbin，最通用"),
    DEBUG_RAMDISK("/debug_ramdisk", "A/B 设备分离 ramdisk"),
    FIRST_STAGE("/first_stage_ramdisk/sbin", "第一段 init 可见"),
    LIB_MODULES("/lib/modules", "传统模块目录"),
    DATA_ADB("/data/adb", "持久化 /data/adb");

    val display: String get() = "$dir  —  $note"

    val normalized: String get() = dir.trimStart('/')

    companion object {
        fun fromDir(d: String?): ModulePath? =
            values().firstOrNull { it.dir == d || it.normalized == d?.trimStart('/') }
    }
}

/**
 * Text and file payloads injected into the ramdisk.
 */
object RamdiskPayload {

    const val RC_NAME = "init.superuser.rc"
    const val SOCKET_NAME = "suu"
    const val SOCKET_PATH = "/dev/socket/suu"
    const val KO_NAME = "superuser.ko"
    const val SUU_NAME = "suu"

    /** Detects an already patched init.rc. */
    const val MARKER = "# --- SuperUser begin ---"
    const val MODE_MARKER_KERNEL = "# superuser-mode: kernel"
    const val MODE_MARKER_USERSPACE = "# superuser-mode: userspace"

    /**
     * @param mode      backend selection
     * @param koPath    absolute path of the kernel module (kernel mode)
     * @param suuPath   absolute path of the suu daemon
     */
    fun rcContent(
        mode: PatchMode,
        koPath: String = "/sbin/$KO_NAME",
        suuPath: String = "/sbin/$SUU_NAME"
    ): String {
        val modeLine =
            if (mode == PatchMode.KERNEL) MODE_MARKER_KERNEL else MODE_MARKER_USERSPACE
        val loadModule = if (mode == PatchMode.KERNEL) {
            """
    on post-fs-data
        insmod $koPath
            """.trimIndent()
        } else ""

        // A daemon living on /data can only be started once /data is mounted, which
        // is guaranteed by waiting for boot_completed. Ramdisk-resident daemons
        // use the same trigger for simplicity and to avoid ordering issues.
        val startTrigger = "on property:sys.boot_completed=1"

        return """
            # SuperUser - generated at patch time, do not edit
            $modeLine
            on early-init
                mkdir /dev/socket 0755 root shell
                chmod 0755 /dev/socket
            $loadModule

            service suu_daemon $suuPath --daemonize
                class main
                user root
                group root shell
                socket $SOCKET_NAME stream 0660 root shell
                disabled
                oneshot

            $startTrigger
                start suu_daemon
        """.trimIndent() + "\n"
    }

    val INIT_RC_SNIPPET: String = """
        $MARKER
        import /$RC_NAME
        # --- SuperUser end ---
    """.trimIndent() + "\n"
}