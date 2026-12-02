package com.luckyframework.idea.async

import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiLiteralExpression
import com.intellij.psi.util.PsiTreeUtil
import com.luckyframework.idea.spel.environment.SpringEnvironmentFixtureTestCase
import org.jetbrains.yaml.psi.YAMLKeyValue

/**
 * 备用池名的跳转：直接定位到配置声明，仅在无配置时落到代码注册调用。
 */
class AsyncExecutorReferenceTest : SpringEnvironmentFixtureTestCase() {

    override fun setUp() {
        super.setUp()
        AsyncRuntimeStubs.STUBS.forEach { (path, text) -> myFixture.addFileToProject(path, text) }
    }

    fun testResolvesToConfigDefinition() {
        addPoolConfig()
        val file = apiFile("pool1")

        val target = targetOf(file, "pool1")

        assertNotNull("应能解析到配置声明", target)
        assertEquals("application.yml", target!!.containingFile?.name)
        assertTrue(
            "光标应落在池名所在行: ${target.text}",
            target.containingFile.text.startsWith("pool1", target.textRange.startOffset)
        )
    }

    fun testResolvesToCodeRegistration() {
        addRegistrationConfig()
        val file = apiFile("javaPool")

        val target = targetOf(file, "javaPool")

        assertNotNull("应能解析到代码注册调用", target)
        assertEquals("AppConfig.java", target!!.containingFile?.name)
        assertTrue(
            "注册目标应是 addAlternativeAsyncExecutor 的第一个参数: $target",
            target is PsiLiteralExpression && target.value == "javaPool"
        )
    }

    /** 同名池既在配置声明又在代码注册时，直接跳到配置处，不弹目标选择框。 */
    fun testConfigDefinitionWinsOverRegistration() {
        addPoolConfig()
        addRegistrationConfig("pool1")
        val file = apiFile("pool1")

        val target = targetOf(file, "pool1")

        assertNotNull(target)
        assertEquals("application.yml", target!!.containingFile?.name)
    }

    /** starter 的实际用法：跳转到 `spring.config.import` 导入文件里的池声明。 */
    fun testResolvesToImportedConfigFile() {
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
            """.trimIndent()
        )
        val file = apiFile("max_13")

        val target = targetOf(file, "max_13")

        assertNotNull("应能解析到导入文件中的配置声明", target)
        assertEquals("httpclient-configuration.yml", target!!.containingFile?.name)
        assertTrue(
            "光标应落在池名所在行: ${target.text}",
            target.containingFile.text.startsWith("max_13", target.textRange.startOffset)
        )
    }

    /** 配置池名键反向跳转：注解里的使用位置作为目标。 */
    fun testConfigKeyNavigatesToAnnotationUsage() {
        val config = addPoolConfig()
        apiFile("pool1")

        val targets = configKeyTargets(config, "pool1")

        assertNotNull("配置池名键应能反向跳转", targets)
        assertTrue(
            "应包含注解使用位置: ${targets?.joinToString()}",
            targets!!.any {
                it is PsiLiteralExpression && it.value == "pool1" &&
                    it.containingFile.name == "Api.java"
            }
        )
    }

    /** 只有代码注册调用的池，从配置键跳转到注册参数。 */
    fun testConfigKeyNavigatesToRegistration() {
        val config = addPoolConfig()
        addRegistrationConfig("pool1")

        val targets = configKeyTargets(config, "pool1")

        assertNotNull(targets)
        assertTrue(
            "应包含注册调用参数: ${targets?.joinToString()}",
            targets!!.any {
                it is PsiLiteralExpression && it.value == "pool1" &&
                    it.containingFile.name == "AppConfig.java"
            }
        )
    }

    /** 平台按标识符切词，含连字符的池名要能按前缀搜到再精确匹配。 */
    fun testConfigKeyNavigatesForHyphenatedPoolName() {
        val config = myFixture.addFileToProject(
            "src/main/resources/application.yml",
            """
            lucky:
              http-client:
                thread-pool:
                  alternative:
                    max-13:
                      core-pool-size: 13
            """.trimIndent()
        )
        apiFile("max-13")

        val targets = configKeyTargets(config, "max-13")

        assertNotNull(targets)
        assertTrue(
            "连字符池名也应能跳转到注解: ${targets?.joinToString()}",
            targets!!.any {
                it is PsiLiteralExpression && it.value == "max-13" &&
                    it.containingFile.name == "Api.java"
            }
        )
    }

    /** 属性行没有独立语义，不应接管为跳转入口。 */
    fun testPropertyKeyDoesNotNavigate() {
        val config = addPoolConfig()

        assertNull(configKeyTargets(config, "maximum-pool-size"))
    }

    fun testNoReferenceForUnknownPoolOrExpression() {
        addPoolConfig()
        val file = myFixture.addFileToProject(
            "src/main/java/demo/Api.java",
            """
            package demo;

            import com.luckyframework.httpclient.proxy.annotations.Async;

            public interface Api {
                @Async("missing")
                void unknown();

                @Async(concurrency = "5")
                void concurrency();

                @Async("#{@poolName}")
                void expression();
            }
            """.trimIndent()
        )

        for (name in listOf("missing", "5", "#{@poolName}")) {
            val literal = literalOf(file, name)
            assertTrue(
                "$name 不应有跳转引用",
                AsyncExecutorReferenceProvider.referencesOf(literal).isEmpty()
            )
        }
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

    private fun addPoolConfig(): PsiFile =
        myFixture.addFileToProject(
            "src/main/resources/application.yml",
            """
            lucky:
              http-client:
                thread-pool:
                  alternative:
                    pool1:
                      core-pool-size: 5
                      maximum-pool-size: 10
            """.trimIndent()
        )

    private fun addRegistrationConfig(poolName: String = "javaPool"): PsiFile =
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

    private fun literalOf(file: PsiFile, value: String): PsiLiteralExpression =
        PsiTreeUtil.findChildrenOfType(file, PsiLiteralExpression::class.java)
            .first { it.value == value }

    /** 用池名键的元素发起跳转，模拟 Ctrl+Click 时光标落在键文本上。 */
    private fun configKeyTargets(config: PsiFile, keyText: String): List<PsiElement>? {
        val keyValue = PsiTreeUtil.findChildrenOfType(config, YAMLKeyValue::class.java)
            .first { it.keyText == keyText }
        val offset = keyValue.key?.textRange?.startOffset ?: keyValue.textOffset
        val source = config.findElementAt(offset + 1) ?: keyValue
        return AsyncExecutorConfigGotoDeclarationHandler()
            .getGotoDeclarationTargets(source, offset + 1, null)
            ?.toList()
    }

    private fun targetOf(file: PsiFile, poolName: String): PsiElement? {
        val literal = literalOf(file, poolName)
        return AsyncExecutorReferenceProvider.referencesOf(literal).singleOrNull()?.resolve()
    }
}
