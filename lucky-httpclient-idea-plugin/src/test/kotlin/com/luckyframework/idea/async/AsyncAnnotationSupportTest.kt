package com.luckyframework.idea.async

import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiLiteralExpression
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.PsiTreeUtil
import com.luckyframework.idea.spel.LuckyFixtureTestCase

/**
 * 异步注解的线程池属性识别：直接注解、`@AliasFor` 与组合注解。
 */
class AsyncAnnotationSupportTest : LuckyFixtureTestCase() {

    private val support = AsyncAnnotationSupport()

    override fun setUp() {
        super.setUp()
        AsyncRuntimeStubs.STUBS.forEach { (path, text) -> myFixture.addFileToProject(path, text) }
    }

    fun testDirectAnnotationExecutorAttributes() {
        val file = configure(
            """
            package demo;

            import com.luckyframework.httpclient.proxy.annotations.Async;
            import com.luckyframework.httpclient.proxy.annotations.AsyncExecutor;

            public interface Api {
                @Async("poolA")
                void a();

                @Async(value = "poolB")
                void b();

                @Async(executor = "poolC")
                void c();

                @Async(concurrency = "5")
                void d();

                @Async(enable = false)
                void e();

                @AsyncExecutor("poolD")
                void f();

                @AsyncExecutor(executor = "poolE")
                void g();
            }
            """
        )

        assertEquals(
            listOf("poolA", "poolB", "poolC", "poolD", "poolE"),
            executorValues(file)
        )
    }

    fun testComposedAnnotationAndAliasChain() {
        val file = configure(
            """
            package demo;

            import com.luckyframework.httpclient.proxy.annotations.AsyncExecutor;
            import org.springframework.core.annotation.AliasFor;

            @AsyncExecutor(executor = "metaPool")
            @interface BizAsync {

                @AliasFor(annotation = AsyncExecutor.class, attribute = "executor")
                String value() default "";

                String concurrency() default "";
            }

            public interface Api {
                @BizAsync("bizPool")
                void a();

                @BizAsync(concurrency = "3")
                void b();
            }
            """
        )

        // 组合注解定义处的元注解也是可配置的线程池位置；
        // `concurrency` 不映射到 executor，不参与候选
        assertEquals(listOf("metaPool", "bizPool"), executorValues(file))
    }

    fun testAnnotationDeclarationDefaultsAreIgnored() {
        val asyncClass = JavaPsiFacade.getInstance(project)
            .findClass(ASYNC, GlobalSearchScope.projectScope(project))!!
        val defaultValues = PsiTreeUtil.findChildrenOfType(
            asyncClass,
            PsiLiteralExpression::class.java
        ).filter { support.isExecutorValue(it) }

        assertTrue(defaultValues.isEmpty())
    }

    private fun configure(text: String): PsiFile =
        myFixture.addFileToProject("demo/Api.java", text.trimIndent())

    private fun executorValues(file: PsiFile): List<String> =
        PsiTreeUtil.findChildrenOfType(file, PsiLiteralExpression::class.java)
            .filter { support.isExecutorValue(it) }
            .mapNotNull { it.value as? String }

    companion object {
        private const val ASYNC = "com.luckyframework.httpclient.proxy.annotations.Async"
    }
}
