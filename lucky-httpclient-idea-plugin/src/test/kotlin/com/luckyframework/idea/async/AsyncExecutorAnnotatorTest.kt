package com.luckyframework.idea.async

import com.intellij.codeInsight.daemon.impl.HighlightInfo
import com.luckyframework.idea.spel.LuckyFixtureTestCase
import com.luckyframework.idea.spel.highlight.SpelTextAttributes

/**
 * `@Async` / `@AsyncExecutor` 线程池属性的备用池名着色。
 */
class AsyncExecutorAnnotatorTest : LuckyFixtureTestCase() {

    override fun setUp() {
        super.setUp()
        AsyncRuntimeStubs.STUBS.forEach { (path, text) -> myFixture.addFileToProject(path, text) }
    }

    fun testHighlightsPoolNameInAsyncValue() {
        val text = configure(
            """
            package demo;

            import com.luckyframework.httpclient.proxy.annotations.Async;

            public interface Api {
                @Async("max_13")
                void call();
            }
            """
        )

        assertPoolHighlighted(text, "max_13")
    }

    fun testHighlightsExecutorAttribute() {
        val text = configure(
            """
            package demo;

            import com.luckyframework.httpclient.proxy.annotations.AsyncExecutor;

            public interface Api {
                @AsyncExecutor(executor = "poolA")
                void call();
            }
            """
        )

        assertPoolHighlighted(text, "poolA")
    }

    /** `concurrency` 不是线程池属性；SpEL 与占位符由各自的高亮接管。 */
    fun testSkipsConcurrencySpelAndPlaceholder() {
        configure(
            """
            package demo;

            import com.luckyframework.httpclient.proxy.annotations.Async;

            public interface Api {
                @Async(concurrency = "5")
                void concurrency();

                @Async("#{@poolName}")
                void spel();

                @Async("${'$'}{lucky.http-client.thread-pool.alternative.pool1}")
                void placeholder();
            }
            """
        )

        val infos = myFixture.doHighlighting()
            .filter { it.forcedTextAttributesKey == SpelTextAttributes.ASYNC_EXECUTOR_POOL }
        assertTrue(
            "concurrency/SpEL/占位符不应出现池名高亮: ${infos.map { it.startOffset }}",
            infos.isEmpty()
        )
    }

    private fun assertPoolHighlighted(text: String, poolName: String) {
        val offset = text.indexOf(poolName)
        assertTrue("测试文本中未找到池名 $poolName", offset >= 0)
        val infos: List<HighlightInfo> = myFixture.doHighlighting()
        assertTrue(
            "offset $offset 未找到池名高亮: " +
                "${infos.filter { it.startOffset == offset }.map { it.forcedTextAttributesKey }}",
            infos.any {
                it.startOffset == offset &&
                    it.endOffset == offset + poolName.length &&
                    it.forcedTextAttributesKey == SpelTextAttributes.ASYNC_EXECUTOR_POOL
            }
        )
    }

    private fun configure(text: String): String {
        val body = text.trimIndent()
        myFixture.configureByText("Api.java", body)
        return body
    }
}
