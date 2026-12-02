package com.luckyframework.idea.async

import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.psi.PsiFile
import com.luckyframework.idea.spel.environment.SpringEnvironmentFixtureTestCase

/**
 * 未定义的备用线程池检查：纯文本池名只认配置与代码注册两个来源。
 */
class AsyncExecutorPoolInspectionTest : SpringEnvironmentFixtureTestCase() {

    override fun setUp() {
        super.setUp()
        AsyncRuntimeStubs.STUBS.forEach { (path, text) -> myFixture.addFileToProject(path, text) }
        myFixture.enableInspections(AsyncExecutorPoolInspection())
    }

    fun testUnknownPoolIsError() {
        addPoolConfig("pool1")
        openApi("""@Async("missing")""")

        val infos = errorsContaining("未定义的备用线程池")

        assertFalse("未定义的池应报错误", infos.isEmpty())
        assertEquals(HighlightSeverity.ERROR, infos.first().severity)
        assertTrue("应指出具体的池名", infos.first().description!!.contains("'missing'"))
    }

    fun testConfiguredPoolIsNotReported() {
        addPoolConfig("pool1")
        openApi("""@Async("pool1")""")

        assertTrue(
            "已配置的池不应报错: ${errors().map { it.description }}",
            errorsContaining("未定义的备用线程池").isEmpty()
        )
    }

    fun testRegisteredPoolIsNotReported() {
        addRegistration("javaPool")
        openApi("""@Async("javaPool")""")

        assertTrue(
            "代码注册的池不应报错: ${errors().map { it.description }}",
            errorsContaining("未定义的备用线程池").isEmpty()
        )
    }

    /** `#{...}`/`${...}` 运行期才能确定名字，空串回退默认池，都不检查。 */
    fun testExpressionPlaceholderAndEmptyAreIgnored() {
        addPoolConfig("pool1")
        openApi(
            """
            @Async("#{@poolName}")
            void expression();

            @Async("${'$'}{dynamic.pool}")
            void placeholder();

            @Async("")
            void empty();
            """
        )

        assertTrue(
            "表达式与空值不应报错: ${errors().map { it.description }}",
            errorsContaining("未定义的备用线程池").isEmpty()
        )
    }

    fun testInspectionRegisteredAsError() {
        val extensions = com.intellij.openapi.extensions.Extensions
            .getExtensions(com.intellij.codeInspection.LocalInspectionEP.LOCAL_INSPECTION)
            .toList()
        val registered = extensions.firstOrNull {
            it.implementationClass == AsyncExecutorPoolInspection::class.java.name
        }

        assertNotNull("plugin.xml 未注册未定义备用线程池检查", registered)
        assertEquals("ERROR", registered!!.level)
        assertTrue(registered.enabledByDefault)
    }

    private fun errors() = myFixture.doHighlighting().filter { it.severity == HighlightSeverity.ERROR }

    private fun errorsContaining(text: String) =
        errors().filter { it.description?.contains(text) == true }

    private fun openApi(annotation: String) {
        val file = apiFile(annotation)
        myFixture.configureFromExistingVirtualFile(file.virtualFile)
    }

    private fun apiFile(annotation: String): PsiFile =
        myFixture.addFileToProject(
            "src/main/java/demo/Api.java",
            """
            package demo;

            import com.luckyframework.httpclient.proxy.annotations.Async;

            public interface Api {
                $annotation
                void call();
            }
            """.trimIndent()
        )

    private fun addPoolConfig(poolName: String) {
        myFixture.addFileToProject(
            "src/main/resources/application.yml",
            """
            lucky:
              http-client:
                thread-pool:
                  alternative:
                    $poolName:
                      core-pool-size: 5
            """.trimIndent()
        )
    }

    private fun addRegistration(poolName: String) {
        myFixture.addFileToProject(
            "src/main/java/demo/AppConfig.java",
            """
            package demo;

            import com.luckyframework.httpclient.proxy.HttpClientProxyObjectFactory;
            import java.util.concurrent.Executor;

            public class AppConfig {
                void init(HttpClientProxyObjectFactory factory, Executor executor) {
                    factory.addAlternativeAsyncExecutor("$poolName", executor);
                }
            }
            """.trimIndent()
        )
    }
}
