package com.luckyframework.idea.debug.container

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.ServerSocket

/** 调试容器启动参数：默认不启动 Web 容器，开关打开后使用随机端口。 */
class DebugProgramArgsTest {

    @Test
    fun `default arguments disable the web application type`() {
        assertEquals(
            listOf("--spring.main.web-application-type=none"),
            DebugContainerService.DEFAULT_PROGRAM_ARGS
        )
        assertFalse(DebugContainerService.DEFAULT_PROGRAM_ARGS.any { it.startsWith("--server.port") })
    }

    @Test
    fun `web server arguments use a random port`() {
        val args = DebugContainerService.programArgsFor(webServer = true)
        assertEquals(listOf("--server.port=0"), args)
        assertFalse(args.any { it.startsWith("--spring.main.web-application-type") })
    }

    @Test
    fun `launcher command keeps the application classpath`() {
        val command = ContainerLauncher.Spec(
            javaExecutable = "java",
            classpath = listOf("classes", "libs/demo.jar"),
            mainClass = "com.example.App",
            launcherJar = File("build/launcher/lucky-debug-launcher.jar").toPath()
        ).command()

        assertFalse("no agent expected in $command", command.any { it.startsWith("-javaagent:") })
        val classpathIndex = command.indexOf("-cp")
        assertTrue("expected -cp in $command", classpathIndex >= 0)
        assertEquals(
            "classes${File.pathSeparator}libs/demo.jar",
            command[classpathIndex + 1]
        )
    }

    @Test
    fun `non-web arguments do not start a server`() {
        val args = DebugContainerService.programArgsFor(webServer = false)
        assertTrue(args.contains("--spring.main.web-application-type=none"))
        assertFalse(args.any { it.startsWith("--server.port") })
    }

    @Test
    fun `web args keep a fixed port as-is`() {
        val args = DebugContainerService.webProgramArgs(
            enabled = true,
            configuredPort = 8107,
            contextPath = "/app"
        )
        assertTrue(args.contains("--server.port=8107"))
        assertTrue(args.contains("--server.servlet.context-path=/app"))
    }

    @Test
    fun `disabled web ignores port and picks none type`() {
        val args = DebugContainerService.webProgramArgs(
            enabled = false,
            configuredPort = 0,
            contextPath = ""
        )
        assertEquals(listOf("--spring.main.web-application-type=none"), args)
    }

    @Test
    fun `random port config resolves to a free port in range`() {
        // 0 与 -1 都视为随机端口；解析结果要么是范围内的空闲端口，要么是 0（自动交给 Spring）
        for (configured in intArrayOf(0, -1)) {
            val port = DebugPortAllocator.resolve(configured)
            assertTrue("configured=$configured got out-of-range port $port", port == 0 || port in 8000..49151)
            if (port != 0) {
                assertTrue("resolved port $port should be free", DebugPortAllocator.isAvailable(port))
            }
        }
    }

    @Test
    fun `fixed port config is returned unchanged`() {
        assertEquals(8107, DebugPortAllocator.resolve(8107))
    }

    @Test
    fun `occupied port is detected as unavailable`() {
        ServerSocket(0).use { bound ->
            assertFalse(DebugPortAllocator.isAvailable(bound.localPort))
        }
    }
}
