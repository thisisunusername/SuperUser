package com.nexus.superuser.patch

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
 * Text and file payloads injected into the ramdisk for each mode.
 */
object RamdiskPayload {

    const val RC_NAME = "init.superuser.rc"
    const val SOCKET_NAME = "suu"
    const val SOCKET_PATH = "/dev/socket/suu"
    const val DAEMON_PATH = "/system/bin/suu"
    const val KO_NAME = "superuser.ko"
    const val KO_RAMDISK_DIR = "lib/modules"

    /** Detects an already patched init.rc. */
    const val MARKER = "# --- SuperUser begin ---"
    /** Detects an rc generated for a specific mode. */
    const val MODE_MARKER_KERNEL = "# superuser-mode: kernel"
    const val MODE_MARKER_USERSPACE = "# superuser-mode: userspace"

    fun rcContent(mode: PatchMode): String {
        val modeLine = if (mode == PatchMode.KERNEL) MODE_MARKER_KERNEL else MODE_MARKER_USERSPACE
        val loadModule = if (mode == PatchMode.KERNEL) {
            """
    on post-fs-data
        insmod /$KO_RAMDISK_DIR/$KO_NAME
            """.trimIndent()
        } else ""

        return """
            # SuperUser - generated at patch time, do not edit
            $modeLine
            on early-init
                mkdir /dev/socket 0755 root shell
                chmod 0755 /dev/socket
            $loadModule

            service suu_daemon $DAEMON_PATH --daemonize
                class main
                user root
                group root shell
                socket $SOCKET_NAME stream 0660 root shell
                disabled
                oneshot

            on property:sys.boot_completed=1
                start suu_daemon
        """.trimIndent() + "\n"
    }

    val INIT_RC_SNIPPET: String = """
        $MARKER
        import /$RC_NAME
        # --- SuperUser end ---
    """.trimIndent() + "\n"
}