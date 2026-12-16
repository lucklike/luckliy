package com.luckyframework.idea.debug.container

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 远程调试配置命名：用于在平台调试会话事件中把调试进程映射回对应容器。 */
class RemoteDebugAttacherTest {

    @Test
    fun `configuration name round trips module name`() {
        val name = RemoteDebugAttacher.configurationName("order-service")
        assertEquals("Lucky Debug - order-service", name)
        assertEquals("order-service", RemoteDebugAttacher.moduleNameOf(name))
    }

    @Test
    fun `module name parser rejects foreign or empty configurations`() {
        assertNull(RemoteDebugAttacher.moduleNameOf("Remote Debug"))
        assertNull(RemoteDebugAttacher.moduleNameOf("Lucky Debug - "))
        assertNull(RemoteDebugAttacher.moduleNameOf(null))
    }
}
