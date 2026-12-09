package com.nexus.superuser.patch

/**
 * Text payload injected into the ramdisk.
 *
 * The app writes a dedicated rc file next to the existing init scripts and
 * also appends an import line to init.rc, so the daemon is started no matter
 * whether the ROM auto-loads extra rc files.
 */
object RamdiskPayload {

    const val RC_NAME = "init.superuser.rc"
    const val SOCKET_NAME = "suu"
    const val SOCKET_PATH = "/dev/socket/suu"
    const val DAEMON_PATH = "/system/bin/suu"

    /** Marker used to detect an already-patched init.rc. */
    const val MARKER = "# --- SuperUser begin ---"

    val RC_CONTENT: String = """
        # SuperUser - generated at patch time, do not edit
        on early-init
            mkdir /dev/socket 0755 root shell
            chmod 0755 /dev/socket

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

    val INIT_RC_SNIPPET: String = """
        $MARKER
        import /$RC_NAME
        # --- SuperUser end ---
    """.trimIndent() + "\n"
}