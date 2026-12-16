package com.luckyframework.idea.debug.breakpoint

import com.intellij.debugger.ui.breakpoints.JavaLineBreakpointType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.fileEditor.ex.FileEditorProviderManager
import com.intellij.openapi.fileEditor.impl.FileEditorProviderSuppressor
import com.intellij.openapi.fileEditor.impl.text.TextEditorProvider
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.psi.PsiManager
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.xdebugger.XDebuggerManager
import com.intellij.xdebugger.XDebuggerUtil
import com.luckyframework.idea.debug.invoke.DebugCodeArguments
import com.luckyframework.idea.debug.ui.DebugCodeFile
import com.luckyframework.idea.debug.ui.DebugCodeFileEditorProviderSuppressor
import com.luckyframework.idea.debug.ui.LuckyDebuggerUtil
import com.sun.jdi.Location
import com.sun.jdi.ReferenceType
import java.lang.reflect.Proxy

/**
 * 动态编译调试源码的断点支持：
 *
 * - 运行时类名（含内部类/匿名类）能映射回调试面板的虚拟源码 PSI 文件；
 * - 多个面板同名类时优先命中活动面板，活动面板缺文件时不借用其它面板源码；
 * - 虚拟 Java 文件满足平台 Java 行断点的可放置条件；
 * - JDI Location 能按类名解析到登记的虚拟源码文件。
 */
class DebugCodeBreakpointSupportTest : BasePlatformTestCase() {

    fun testRegistryMapsRuntimeClassAndInnerClasses() {
        val registry = DebugCodeSourceRegistry.getInstance(project)
        val source = """
            @Component
            public class LuckyDebugResultScript {
                public Object handle(Object result) {
                    return result;
                }
            }
        """.trimIndent()
        val file = createCodeFile("LuckyDebugResultScript.java", source)
        try {
            registry.register(
                "panel",
                file.virtualFile,
                file.psiFile,
                DebugCodeArguments.binaryNameOf(source)
            )
            ApplicationManager.getApplication().runReadAction {
                assertSame(file.psiFile, registry.findPsiFile("LuckyDebugResultScript"))
                assertSame(file.psiFile, registry.findPsiFile("LuckyDebugResultScript\$1"))
                assertSame(file.psiFile, registry.findPsiFile("LuckyDebugResultScript\$1\$2"))
                assertNull(registry.findPsiFile("OtherClass"))
            }

            // 编辑源码加入 package 后，二进制类名同步更新，旧类名不再命中
            val packaged = "package demo.response;\n$source"
            registry.register(
                "panel",
                file.virtualFile,
                file.psiFile,
                DebugCodeArguments.binaryNameOf(packaged)
            )
            ApplicationManager.getApplication().runReadAction {
                assertNull(registry.findPsiFile("LuckyDebugResultScript"))
                assertSame(file.psiFile, registry.findPsiFile("demo.response.LuckyDebugResultScript"))
                assertSame(file.psiFile, registry.findPsiFile("demo.response.LuckyDebugResultScript\$1"))
            }

            registry.unregisterOwner("panel")
            ApplicationManager.getApplication().runReadAction {
                assertNull(registry.findPsiFile("demo.response.LuckyDebugResultScript"))
            }
        } finally {
            registry.unregisterOwner("panel")
            file.release()
        }
    }

    fun testRegistryPrefersActivePanelForDuplicateClassNames() {
        val registry = DebugCodeSourceRegistry.getInstance(project)
        val first = createCodeFile("LuckyDebugArg0.java", "public class LuckyDebugArg0 {}")
        val second = createCodeFile("LuckyDebugArg0.java", "public class LuckyDebugArg0 { }")
        try {
            registry.register("first", first.virtualFile, first.psiFile, "LuckyDebugArg0")
            registry.register("second", second.virtualFile, second.psiFile, "LuckyDebugArg0")

            registry.activate("first", listOf("LuckyDebugArg0"))
            assertSame(first.psiFile, registry.findPsiFile("LuckyDebugArg0"))

            registry.activate("second", listOf("LuckyDebugArg0"))
            assertSame(second.psiFile, registry.findPsiFile("LuckyDebugArg0"))

            // 活动面板声明执行该类，但该面板没有登记虚拟文件（如编辑器未创建）：
            // 不回退到其它面板的同名源码，避免断点/栈帧定位到错误的文件
            registry.activate("empty-panel", listOf("LuckyDebugArg0"))
            assertNull(registry.findPsiFile("LuckyDebugArg0"))

            // 本次调用未编译的类仍可回退到最近登记的文件
            registry.activate("empty-panel", listOf("OtherClass"))
            assertSame(second.psiFile, registry.findPsiFile("LuckyDebugArg0"))
        } finally {
            registry.unregisterOwner("first")
            registry.unregisterOwner("second")
            first.release()
            second.release()
        }
    }

    fun testJavaLineBreakpointCanBePlacedOnDebugCodeVirtualFile() {
        val source = """
            import org.springframework.stereotype.Component;

            @Component
            public class LuckyDebugResultScript {
                public Object handle(String result) throws Throwable {
                    String value = result;
                    return value;
                }
            }
        """.trimIndent()
        val file = createCodeFile("LuckyDebugResultScript.java", source)
        try {
            val executableLine = source.lines().indexOfFirst { it.contains("return value;") }
            assertTrue(executableLine > 0)
            ApplicationManager.getApplication().runReadAction {
                assertSame(file.psiFile, PsiManager.getInstance(project).findFile(file.virtualFile))
                assertTrue("debug code file must use the plugin VFS", isDebugCodeSourceFile(file.psiFile))
                val document = FileDocumentManager.getInstance().getDocument(file.virtualFile)
                assertNotNull(document)
                assertSame(
                    "breakpoint highlighter is installed on the PSI document",
                    file.psiFile.viewProvider.document,
                    document
                )

                val type = JavaLineBreakpointType()
                assertTrue(
                    "breakpoint should be placeable on executable line $executableLine",
                    type.canPutAt(file.virtualFile, executableLine, project)
                )
                // 注释行没有可执行代码，不能放置行断点
                val commentLine = source.lines().indexOfFirst { it.trim() == "" }
                if (commentLine > 0) {
                    assertFalse(
                        "breakpoint should not be placeable on blank line $commentLine",
                        type.canPutAt(file.virtualFile, commentLine, project)
                    )
                }
            }
        } finally {
            file.release()
        }
    }

    fun testLineBreakpointCanBeToggledOnDebugCodeVirtualFile() {
        val source = """
            @Component
            public class LuckyDebugResultScript {
                public Object handle(String result) throws Throwable {
                    return result;
                }
            }
        """.trimIndent()
        val file = createCodeFile("LuckyDebugResultScript.java", source)
        val line = source.lines().indexOfFirst { it.contains("return result;") }
        try {
            val created = (XDebuggerUtil.getInstance() as com.intellij.xdebugger.impl.XDebuggerUtilImpl)
                .toggleAndReturnLineBreakpoint(project, file.virtualFile, line, false)
                .blockingGet(5000)
            assertNotNull("breakpoint should be created", created)
            assertSame(file.virtualFile, VirtualFileManager.getInstance().findFileByUrl(file.virtualFile.url))
            val manager = XDebuggerManager.getInstance(project).breakpointManager
            val type = XDebuggerUtil.getInstance()
                .findBreakpointType(JavaLineBreakpointType::class.java)
            val breakpoints = manager.findBreakpointsAtLine(type, file.virtualFile, line)
            assertEquals(1, breakpoints.size)
            val bp = breakpoints.first()
            val sourcePosition = bp.sourcePosition
            assertNotNull(sourcePosition)
            sourcePosition!!
            assertSame(file.virtualFile, sourcePosition.file)
            assertEquals(line, sourcePosition.line)
            assertEquals(line, bp.line)
            // LightVirtualFile 的 offset 固定为 -1，会让调试器把断点映射到错误行；
            // 调试源码虚拟文件必须能按文档行号计算出真实偏移
            val lineStart = ApplicationManager.getApplication().runReadAction(
                com.intellij.openapi.util.Computable {
                    file.psiFile.viewProvider.document!!.getLineStartOffset(line)
                }
            )
            assertEquals(lineStart, sourcePosition.offset)
            val debugPosition = com.intellij.debugger.impl.DebuggerUtilsEx.toSourcePosition(sourcePosition, project)
            assertNotNull("breakpoint source must convert to a debugger SourcePosition", debugPosition)
            assertEquals(line, debugPosition!!.line)
            // 调试器按该行收集类来创建 ClassPrepareRequest；行必须落在桩代码的可执行行上
            val lineClassesMethod = com.intellij.debugger.engine.PositionManagerImpl::class.java
                .getDeclaredMethod(
                    "getLineClasses",
                    com.intellij.psi.PsiFile::class.java,
                    Int::class.javaPrimitiveType
                )
                .apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            val lineClasses = lineClassesMethod.invoke(null, debugPosition.file, debugPosition.line)
                as Set<com.intellij.psi.PsiClass>
            assertTrue(
                "breakpoint line must belong to the script class: $lineClasses",
                lineClasses.any { it.name == "LuckyDebugResultScript" }
            )
            for (psiClass in lineClasses) {
                assertEquals("LuckyDebugResultScript", psiClass.qualifiedName)
                assertEquals(
                    "LuckyDebugResultScript",
                    com.intellij.debugger.engine.JVMNameUtil.getNonAnonymousClassName(psiClass)
                )
            }
            manager.removeBreakpoint(bp)
        } finally {
            file.release()
        }
    }

    fun testLocationResolvesToRegisteredDebugCodeSource() {
        val registry = DebugCodeSourceRegistry.getInstance(project)
        val source = "public class LuckyDebugArg0 { public Object create() { return null; } }"
        val file = createCodeFile("LuckyDebugArg0.java", source)
        try {
            registry.register("panel", file.virtualFile, file.psiFile, "LuckyDebugArg0")
            ApplicationManager.getApplication().runReadAction {
                assertSame(
                    file.psiFile,
                    findDebugCodePsiFile(project, fakeLocation("LuckyDebugArg0"))
                )
                assertSame(
                    file.psiFile,
                    findDebugCodePsiFile(project, fakeLocation("LuckyDebugArg0\$1"))
                )
                assertNull(findDebugCodePsiFile(project, fakeLocation("java.lang.String")))
            }
        } finally {
            registry.unregisterOwner("panel")
            file.release()
        }
    }

    fun testRecreatedVirtualFileRebindsExistingBreakpoint() {
        val source = """
            @Component
            public class LuckyDebugResultScript {
                public Object handle(String result) throws Throwable {
                    return result;
                }
            }
        """.trimIndent()
        val line = source.lines().indexOfFirst { it.contains("return result;") }
        val first = createCodeFile("LuckyDebugResultScript.java", source, "same-target")
        val url = first.virtualFile.url
        val manager = XDebuggerManager.getInstance(project).breakpointManager
        val type = XDebuggerUtil.getInstance().findBreakpointType(JavaLineBreakpointType::class.java)
        val breakpoint = try {
            (XDebuggerUtil.getInstance() as com.intellij.xdebugger.impl.XDebuggerUtilImpl)
                .toggleAndReturnLineBreakpoint(project, first.virtualFile, line, false)
                .blockingGet(5000)
        } catch (e: Throwable) {
            first.release()
            throw e
        }
        val second = try {
            assertNotNull("breakpoint should be created", breakpoint)
            assertSame(first.virtualFile, breakpoint!!.sourcePosition?.file)

            first.release()
            assertNull(VirtualFileManager.getInstance().findFileByUrl(url))

            // 同一调试目标重新打开：虚拟路径确定，URL 复用，旧断点重新绑定到新虚拟文件
            val recreated = createCodeFile("LuckyDebugResultScript.java", source, "same-target")
            assertEquals(url, recreated.virtualFile.url)
            assertSame(recreated.virtualFile, VirtualFileManager.getInstance().findFileByUrl(url))
            val rebound = manager.findBreakpointsAtLine(type, recreated.virtualFile, line)
            assertEquals(1, rebound.size)
            assertSame(recreated.virtualFile, breakpoint.sourcePosition?.file)
            recreated
        } finally {
            breakpoint?.let { manager.removeBreakpoint(it) }
            first.release()
        }
        second.release()
    }

    fun testStaleCompiledClassVersionIsIgnoredForBreakpointLine() {
        val oldVersion = Any()
        val newVersion = Any()
        val location = fakeLocation("LuckyDebugResultScript")

        // 编辑源码前编译的旧版本类没有新断点行：当前只加载旧版本时过滤为空，
        // 平台不会据此报 No executable code found，而是等待新版本类加载
        assertTrue(
            filterTypesWithLineLocations(listOf(oldVersion)) { emptyList() }.isEmpty()
        )
        // 新旧同名类共存时只保留行号表包含当前源码行的新版本
        assertEquals(
            listOf(newVersion),
            filterTypesWithLineLocations(listOf(oldVersion, newVersion)) { type ->
                if (type === oldVersion) emptyList() else listOf(location)
            }
        )
        // 两个版本都包含该行时均保留
        assertEquals(
            listOf(oldVersion, newVersion),
            filterTypesWithLineLocations(listOf(oldVersion, newVersion)) { listOf(location) }
        )
    }

    fun testMethodDeclarationLineIsNotLineBreakpointPosition() {
        val source = """
            public class LuckyDebugArg1 {
                public Object create() throws Throwable {
                    return null;
                }
            }
        """.trimIndent()
        val file = createCodeFile("LuckyDebugArg1.java", source)
        val methodLine = source.lines().indexOfFirst { it.contains("create()") }
        val bodyLine = source.lines().indexOfFirst { it.contains("return null;") }
        try {
            ApplicationManager.getApplication().runReadAction {
                val type = JavaLineBreakpointType()
                assertFalse(
                    "method signature line must not be treated as a Java line breakpoint position",
                    type.canPutAt(file.virtualFile, methodLine, project)
                )
                assertTrue(
                    "method body line must be a Java line breakpoint position",
                    type.canPutAt(file.virtualFile, bodyLine, project)
                )
            }
        } finally {
            file.release()
        }
    }

    fun testPositionManagerFactoryExtensionIsRegistered() {
        val extensions = com.intellij.debugger.PositionManagerFactory.EP_NAME.extensionList
        assertTrue(
            "debug code position manager factory must be registered in plugin.xml",
            extensions.any { it is DebugCodePositionManagerFactory }
        )
    }

    fun testDebugCodeVirtualFileIsNotOpenedInMainEditor() {
        val source = """
            @Component
            public class LuckyDebugResultScript {
                public Object handle(String result) throws Throwable {
                    return result;
                }
            }
        """.trimIndent()
        val file = createCodeFile("LuckyDebugResultScript.java", source)
        try {
            // 平台调试器（ExecutionPositionNavigator -> XDebuggerUtil.openTextEditor）
            // 打开调试源码前会收集中文件编辑器提供者；全部抑制后主编辑区不创建标签，
            // Script / Args 页面的执行点高亮与断点不受影响
            val suppressors = FileEditorProviderSuppressor.EP_NAME.extensionList
            assertTrue(
                "debug code editor provider suppressor must be registered in plugin.xml",
                suppressors.any { it is DebugCodeFileEditorProviderSuppressor }
            )
            val providers = FileEditorProviderManager.getInstance()
                .getProviderList(project, file.virtualFile)
            assertTrue(
                "main editor providers must be suppressed for debug code files: $providers",
                providers.isEmpty()
            )
            assertFalse(
                "debug code virtual file must not be openable in the main editor",
                FileEditorManagerEx.getInstanceEx(project).canOpenFile(file.virtualFile)
            )
            // 只有 FileEditorManager 收集提供者时被抑制；面板内嵌编辑器直接使用
            // TextEditorProvider 创建真实文件编辑器，不受影响
            assertTrue(
                "TextEditorProvider itself must still accept the debug code file",
                TextEditorProvider.getInstance().accept(project, file.virtualFile)
            )
            val suppressor = DebugCodeFileEditorProviderSuppressor()
            assertTrue(suppressor.isSuppressed(project, file.virtualFile, TextEditorProvider.getInstance()))

            // 平台执行点导航走 XDebuggerUtil.openTextEditor：服务覆盖后必须在进入
            // FileEditorManager 前返回 null，否则 2026.3 会先创建空编辑器标签再异步关闭，
            // 造成代码编辑区闪动
            val debuggerUtil = XDebuggerUtil.getInstance()
            assertTrue(
                "platform XDebuggerUtil service must be overridden in plugin.xml",
                debuggerUtil is LuckyDebuggerUtil
            )
            assertNull(
                "debug code source must not be opened through XDebuggerUtil",
                debuggerUtil.openTextEditor(OpenFileDescriptor(project, file.virtualFile, 0))
            )
        } finally {
            file.release()
        }
    }

    private fun createCodeFile(
        fileName: String,
        source: String,
        scopeKey: String? = null
    ): DebugCodeFile =
        requireNotNull(DebugCodeFile.create(project, fileName, source, scopeKey)) {
            "failed to create $fileName"
        }

    /** 动态代理构造只实现声明类型类名的 JDI Location。 */
    private fun fakeLocation(className: String): Location {
        val type = Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(ReferenceType::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "name", "toString" -> className
                else -> null
            }
        } as ReferenceType
        return Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(Location::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "declaringType" -> type
                "toString" -> className
                else -> null
            }
        } as Location
    }
}
