package com.luckyframework.idea.debug.container

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Debug 模式 JDWP 参数：按 JDK 版本选择地址格式，普通启动不携带任何调试代理。 */
class DebugJdwpSupportTest {

    @Test
    fun `parses java major version from sdk version strings`() {
        assertEquals(8, DebugJdwpSupport.parseJavaMajorVersion("1.8.0_261"))
        assertEquals(17, DebugJdwpSupport.parseJavaMajorVersion("17.0.9"))
        assertEquals(21, DebugJdwpSupport.parseJavaMajorVersion("21"))
        assertEquals(0, DebugJdwpSupport.parseJavaMajorVersion(null))
        assertEquals(0, DebugJdwpSupport.parseJavaMajorVersion("unknown"))
    }

    @Test
    fun `jdwp argument uses loopback address on jdk 9 and later`() {
        assertEquals(
            "-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=127.0.0.1:5005",
            DebugJdwpSupport.jdwpArgument(5005, 17)
        )
        assertEquals(
            "-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=127.0.0.1:5005",
            DebugJdwpSupport.jdwpArgument(5005, 9)
        )
    }

    @Test
    fun `jdwp argument uses bare port on jdk 8 and unknown versions`() {
        assertEquals(
            "-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=5005",
            DebugJdwpSupport.jdwpArgument(5005, 8)
        )
        assertEquals(
            "-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=5005",
            DebugJdwpSupport.jdwpArgument(5005, 0)
        )
    }

    @Test
    fun `allocate free port returns a usable port`() {
        val port = DebugJdwpSupport.allocateFreePort()
        assertTrue("unexpected port $port", port in 1..65535)
    }

    @Test
    fun `spec command inserts jdwp argument before classpath`() {
        val command = ContainerLauncher.Spec(
            javaExecutable = "java",
            classpath = listOf("classes"),
            mainClass = "com.example.App",
            launcherJar = File("build/launcher/lucky-debug-launcher.jar").toPath(),
            jdwpArgument = DebugJdwpSupport.jdwpArgument(5005, 17)
        ).command()

        val jdwpIndex = command.indexOfFirst { it.startsWith("-agentlib:jdwp=") }
        assertTrue("expected jdwp argument in $command", jdwpIndex >= 0)
        assertTrue("jdwp must precede -cp in $command", jdwpIndex < command.indexOf("-cp"))
    }

    @Test
    fun `spec command omits jdwp argument by default`() {
        val command = ContainerLauncher.Spec(
            javaExecutable = "java",
            classpath = listOf("classes"),
            mainClass = "com.example.App",
            launcherJar = File("build/launcher/lucky-debug-launcher.jar").toPath()
        ).command()

        assertFalse("no jdwp expected in $command", command.any { it.startsWith("-agentlib:jdwp") })
    }
}
