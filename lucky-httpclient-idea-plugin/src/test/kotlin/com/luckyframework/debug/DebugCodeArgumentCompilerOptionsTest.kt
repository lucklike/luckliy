package com.luckyframework.debug

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 调试源码（Result Script / Args Java 代码）编译参数：
 *
 * - `-g` 生成完整调试信息（行号、源文件名、局部变量表），断点调试与 Variables
 *   视图依赖它；缺少它时 javac 默认不生成局部变量表；
 * - `-proc:none` 关闭注解处理器；
 * - 传入非空 classpath 时按 `-classpath <value>` 追加。
 */
class DebugCodeArgumentCompilerOptionsTest {

    @Test
    fun `compiler options enable full debug info and disable annotation processors`() {
        val options = DebugCodeArgumentCompiler.compilerOptions("/tmp/classes:/tmp/lib.jar")

        assertTrue("missing -g debug info option: $options", options.contains("-g"))
        assertTrue("missing -proc:none option: $options", options.contains("-proc:none"))
        val classpathIndex = options.indexOf("-classpath")
        assertTrue("missing -classpath option: $options", classpathIndex >= 0)
        assertEquals("/tmp/classes:/tmp/lib.jar", options[classpathIndex + 1])
    }

    @Test
    fun `blank classpath is not passed to javac`() {
        val options = DebugCodeArgumentCompiler.compilerOptions("  ")

        assertTrue("missing -g debug info option: $options", options.contains("-g"))
        assertEquals(false, options.contains("-classpath"))
    }
}
