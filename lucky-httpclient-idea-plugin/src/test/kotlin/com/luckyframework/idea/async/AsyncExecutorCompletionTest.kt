package com.luckyframework.idea.async

import com.intellij.testFramework.PlatformTestUtil
import com.luckyframework.idea.spel.environment.SpringEnvironmentFixtureTestCase

/**
 * `@Async` / `@AsyncExecutor` 线程池属性的备用池补全。
 */
class AsyncExecutorCompletionTest : SpringEnvironmentFixtureTestCase() {

    override fun setUp() {
        super.setUp()
        AsyncRuntimeStubs.STUBS.forEach { (path, text) -> myFixture.addFileToProject(path, text) }
        myFixture.addFileToProject(
            "src/main/resources/application.yml",
            """
            lucky:
              http-client:
                thread-pool:
                  alternative:
                    pool1:
                      core-pool-size: 5
                    pool2:
                      core-pool-size: 8
            """.trimIndent()
        )
    }

    fun testCompletesPoolsInAsyncValue() {
        configure(
            """
            package demo;

            import com.luckyframework.httpclient.proxy.annotations.Async;

            public interface Api {
                @Async("<caret>")
                void call();
            }
            """
        )

        myFixture.completeBasic()

        val lookup = myFixture.lookupElements?.map { it.lookupString } ?: emptyList()
        assertContainsElements(lookup, "pool1", "pool2")
    }

    fun testCompletesPoolsInExecutorAttribute() {
        configure(
            """
            package demo;

            import com.luckyframework.httpclient.proxy.annotations.AsyncExecutor;

            public interface Api {
                @AsyncExecutor(executor = "<caret>")
                void call();
            }
            """
        )

        myFixture.completeBasic()

        val lookup = myFixture.lookupElements?.map { it.lookupString } ?: emptyList()
        assertContainsElements(lookup, "pool1", "pool2")
    }

    /** 纯文本位置只接受备用池名，不能混入属性键、文件路径等无关候选。 */
    fun testOnlyPoolCandidatesAreShown() {
        configure(
            """
            package demo;

            import com.luckyframework.httpclient.proxy.annotations.Async;

            public interface Api {
                @Async("<caret>")
                void call();
            }
            """
        )

        myFixture.completeBasic()

        val lookup = myFixture.lookupElements?.map { it.lookupString } ?: emptyList()
        assertSameElements(lookup, "pool1", "pool2")
    }

    /** `${...}` 占位符由 Spring 环境变量补全接管，不按字面量池名处理。 */
    fun testNoPoolCompletionInPlaceholder() {
        configure(
            """
            package demo;

            import com.luckyframework.httpclient.proxy.annotations.Async;

            public interface Api {
                @Async("${'$'}{lucky.http-client.thread-pool.alternative.pool1}")
                void call();
            }
            """
        )

        myFixture.completeBasic()

        val lookup = myFixture.lookupElements?.map { it.lookupString } ?: emptyList()
        assertFalse("占位符不应出现池名候选: $lookup", lookup.contains("pool1"))
    }

    fun testNoPoolCompletionInConcurrencyOrSpel() {
        configure(
            """
            package demo;

            import com.luckyframework.httpclient.proxy.annotations.Async;

            public interface Api {
                @Async(concurrency = "<caret>")
                void concurrency();

                @Async("#{@pool}")
                void expression();
            }
            """
        )

        myFixture.completeBasic()

        val lookup = myFixture.lookupElements?.map { it.lookupString } ?: emptyList()
        assertFalse("concurrency 属性不应出现线程池候选: $lookup", lookup.contains("pool1"))
    }

    fun testAutoPopupWhileTypingPoolName() {
        configure(
            """
            package demo;

            import com.luckyframework.httpclient.proxy.annotations.Async;

            public interface Api {
                @Async("<caret>")
                void call();
            }
            """
        )

        myFixture.type("p")
        val listed = awaitCandidate("pool1")

        assertNotNull("输入池名时未自动弹出补全", myFixture.lookup)
        assertTrue("输入池名时自动弹出的候选不正确", listed)
    }

    private fun configure(text: String) {
        myFixture.configureByText("Api.java", text.trimIndent())
    }

    /** typedHandler 触发的补全在后台计算候选，轮询等待列表项回投。 */
    private fun awaitCandidate(name: String): Boolean {
        val deadline = System.currentTimeMillis() + 3000
        while (System.currentTimeMillis() < deadline) {
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            if (myFixture.lookupElements?.any { it.lookupString == name } == true) {
                return true
            }
            Thread.sleep(10)
        }
        return false
    }
}
