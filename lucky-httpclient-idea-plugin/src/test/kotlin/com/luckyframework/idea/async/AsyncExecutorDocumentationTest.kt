package com.luckyframework.idea.async

import com.intellij.platform.backend.documentation.DocumentationTarget
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiLiteralExpression
import com.intellij.psi.util.PsiTreeUtil
import com.luckyframework.idea.spel.environment.SpringEnvironmentFixtureTestCase

/**
 * 备用池名的悬停文档：池参数、配置来源与代码注册位置。
 */
class AsyncExecutorDocumentationTest : SpringEnvironmentFixtureTestCase() {

    override fun setUp() {
        super.setUp()
        AsyncRuntimeStubs.STUBS.forEach { (path, text) -> myFixture.addFileToProject(path, text) }
    }

    fun testHoverHintShowsPoolParameters() {
        addPoolConfig()
        val file = apiFile("max_13")

        val hint = documentationTargets(file, "max_13").single().computeDocumentationHint()

        assertNotNull(hint)
        assertTrue("悬停提示应包含池名: $hint", hint!!.contains("max_13"))
        assertTrue("悬停提示应包含核心线程数: $hint", hint.contains("核心=13"))
        assertTrue("悬停提示应包含最大线程数: $hint", hint.contains("最大=13"))
    }

    fun testDocumentationListsConfiguredAndDefaultValues() {
        addPoolConfig()
        val file = apiFile("max_13")

        val html = render(file, "max_13")

        assertTrue("缺少池类型: $html", html.contains("LazyThreadPoolParam"))
        assertTrue(
            "缺少完整配置键: $html",
            html.contains("lucky.http-client.thread-pool.alternative.max_13")
        )
        assertTrue("缺少配置文件名: $html", html.contains("httpclient-configuration.yml"))
        assertTrue("缺少核心线程数行: $html", html.contains("核心线程数"))
        assertTrue("缺少配置值: $html", html.contains("13"))
        assertTrue("未配置项应展示默认值: $html", html.contains("未配置（默认：200）"))
        assertTrue("缺少线程名格式默认值: $html", html.contains("thread-pool-"))
    }

    fun testDocumentationForCodeRegisteredPool() {
        addRegistration()
        val file = apiFile("javaPool")

        val html = render(file, "javaPool")

        assertTrue("应说明代码注册: $html", html.contains("addAlternativeAsyncExecutor"))
        assertTrue("应展示注册位置: $html", html.contains("AppConfig.java"))
    }

    fun testNoDocumentationForUnknownPoolOrExpression() {
        addPoolConfig()
        val file = myFixture.addFileToProject(
            "src/main/java/demo/DocApi.java",
            """
            package demo;

            import com.luckyframework.httpclient.proxy.annotations.Async;

            public interface DocApi {
                @Async("missing")
                void unknown();

                @Async("#{@poolName}")
                void expression();
            }
            """.trimIndent()
        )

        for (name in listOf("missing", "#{@poolName}")) {
            assertTrue(
                "$name 不应有悬停文档",
                documentationTargets(file, name).isEmpty()
            )
        }
    }

    private fun documentationTargets(file: PsiFile, poolName: String): List<DocumentationTarget> {
        val literal = literalOf(file, poolName)
        val offset = literal.textRange.startOffset + 1
        return AsyncExecutorDocumentationTargetProvider().documentationTargets(file, offset)
    }

    private fun render(file: PsiFile, poolName: String): String {
        val literal = literalOf(file, poolName)
        val pool = AsyncExecutorPoolIndex.poolsOf(file).first { it.name == poolName }
        return AsyncExecutorPoolDocumentation.render(pool, literal)
    }

    /** starter 的实际用法：池配置写在 `spring.config.import` 导入的文件里。 */
    private fun addPoolConfig() {
        myFixture.addFileToProject(
            "src/main/resources/application.yml",
            """
            spring:
              config:
                import: classpath:/httpclient-configuration.yml
            """.trimIndent()
        )
        myFixture.addFileToProject(
            "src/main/resources/httpclient-configuration.yml",
            """
            lucky:
              http-client:
                thread-pool:
                  alternative:
                    max_13:
                      core-pool-size: 13
                      maximum-pool-size: 13
            """.trimIndent()
        )
    }

    private fun addRegistration() {
        myFixture.addFileToProject(
            "src/main/java/demo/AppConfig.java",
            """
            package demo;

            import com.luckyframework.httpclient.proxy.HttpClientProxyObjectFactory;
            import java.util.concurrent.Executor;

            public class AppConfig {
                void init(HttpClientProxyObjectFactory factory, Executor executor) {
                    factory.addAlternativeAsyncExecutor("javaPool", executor);
                }
            }
            """.trimIndent()
        )
    }

    private fun apiFile(poolName: String): PsiFile =
        myFixture.addFileToProject(
            "src/main/java/demo/Api.java",
            """
            package demo;

            import com.luckyframework.httpclient.proxy.annotations.Async;

            public interface Api {
                @Async("$poolName")
                void call();
            }
            """.trimIndent()
        )

    private fun literalOf(file: PsiFile, value: String): PsiLiteralExpression =
        PsiTreeUtil.findChildrenOfType(file, PsiLiteralExpression::class.java)
            .first { it.value == value }
}
