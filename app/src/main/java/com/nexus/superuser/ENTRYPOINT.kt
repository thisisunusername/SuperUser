package com.nexus.superuser

import org.gradle.wrapper.GradleWrapperMain

internal object ENTRYPOINT {
    @JvmStatic
    fun main(args: Array<String>) {
        GradleWrapperMain.main(*args)
    }
}