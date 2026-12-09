package com.nexus.superuser

import java.io.File

object RamdiskConfig {
    // Socket path
    const val SOCKET_PATH = "/dev/socket/suu"
    
    // Daemon service name
    const val DAEMON_NAME = "suu_d"
    
    // Daemon path
    const val DAEMON_PATH = "/system/bin/suu"
    
    // Service configuration
    const val SERVICE_CONFIG = """
service $DAEMON_NAME $DAEMON_PATH
    class main
    disabled
    oneshot

socket suu stream 660 root shell
""".trimIndent()
    
    // Socket configuration
    const val SOCKET_CONFIG = "socket suu stream 660 root shell"
    
    fun getRamdiskPatchPattern(): String {
        return """service $DAEMON_NAME /system/bin/suu[^;]*;"""
    }
    
    fun generateRamdiskPatchFile(): String {
        return SERVICE_CONFIG
    }
}