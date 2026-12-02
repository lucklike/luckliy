package com.luckyframework.idea.async

import com.intellij.psi.PsiFile
import com.luckyframework.idea.spel.environment.SpringEnvironmentFixtureTestCase

/**
 * 备用线程池名称索引：starter 配置与代码注册调用。
 */
class AsyncExecutorPoolIndexTest : SpringEnvironmentFixtureTestCase() {

    override fun setUp() {
        super.setUp()
        AsyncRuntimeStubs.STUBS.forEach { (path, text) -> myFixture.addFileToProject(path, text) }
    }

    fun testCollectsConfigAndCodePools() {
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
        myFixture.addFileToProject(
            "src/main/java/demo/AppConfig.java",
            """
            package demo;

            import com.luckyframework.httpclient.proxy.HttpClientProxyObjectFactory;
            import java.util.concurrent.Executor;

            public class AppConfig {
                static final String CONSTANT_POOL = "constPool";

                void init(HttpClientProxyObjectFactory factory, Executor executor) {
                    factory.addAlternativeAsyncExecutor("javaPool", executor);
                    factory.addAlternativeAsyncExecutor(CONSTANT_POOL, executor);
                }
            }
            """.trimIndent()
        )
        val api = apiFile()

        val pools = AsyncExecutorPoolIndex.poolsOf(api)

        assertEquals(
            listOf("constPool", "javaPool", "pool1", "pool2"),
            pools.map { it.name }
        )
        assertEquals("application.yml", pools.first { it.name == "pool1" }.source)
        assertEquals("AppConfig.java", pools.first { it.name == "javaPool" }.source)
    }

    /** Spring Boot 宽松绑定：驼峰与下划线写法同样识别；旧版字段名 async-thread-pool 也兼容。 */
    fun testRelaxedConfigKeys() {
        myFixture.addFileToProject(
            "src/main/resources/application.properties",
            """
            lucky.http-client.threadPool.alternative.camelPool.core-pool-size=2
            lucky.http-client.thread_pool.alternative.snakePool.core-pool-size=3
            lucky.http-client.async-thread-pool.alternative.legacyPool.core-pool-size=4
            lucky.other.alternative.notPool.size=1
            lucky.http-client.standard-client-configs.x.alternative.notPool2.size=1
            """.trimIndent()
        )

        val pools = AsyncExecutorPoolIndex.poolsOf(apiFile())

        assertEquals(listOf("camelPool", "legacyPool", "snakePool"), pools.map { it.name })
    }

    /** starter 的实际用法：备用池配置写在 `spring.config.import` 导入的文件里。 */
    fun testPoolsFromImportedConfigFile() {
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

        val pools = AsyncExecutorPoolIndex.poolsOf(apiFile())

        assertEquals(listOf("max_13"), pools.map { it.name })
        assertEquals("httpclient-configuration.yml", pools.single().source)
    }

    fun testNoPoolsWhenProjectHasNoConfiguration() {
        assertEquals(emptyList<AsyncExecutorPool>(), AsyncExecutorPoolIndex.poolsOf(apiFile()))
    }

    private fun apiFile(): PsiFile =
        myFixture.addFileToProject(
            "src/main/java/demo/Api.java",
            """
            package demo;

            import com.luckyframework.httpclient.proxy.annotations.Async;

            public interface Api {
                @Async("pool1")
                void call();
            }
            """.trimIndent()
        )
}
