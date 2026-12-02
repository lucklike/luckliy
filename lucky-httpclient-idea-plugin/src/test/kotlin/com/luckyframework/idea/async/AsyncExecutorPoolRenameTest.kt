package com.luckyframework.idea.async

import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiLiteralExpression
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.refactoring.actions.RenameElementAction
import com.luckyframework.idea.spel.environment.SpringEnvironmentFixtureTestCase
import org.jetbrains.yaml.psi.YAMLKeyValue

/**
 * 备用池名重命名：注解、配置键与代码注册调用三处联动。
 */
class AsyncExecutorPoolRenameTest : SpringEnvironmentFixtureTestCase() {

    override fun setUp() {
        super.setUp()
        AsyncRuntimeStubs.STUBS.forEach { (path, text) -> myFixture.addFileToProject(path, text) }
    }

    fun testRenameFromAnnotationUpdatesYamlConfig() {
        val config = addYamlPool("pool1")
        val api = apiFile("pool1")

        myFixture.renameElement(literalOf(api, "pool1"), "renamed")

        assertTrue("配置键应更新: ${config.text}", config.text.contains("renamed:"))
        assertFalse("旧池名应被替换: ${config.text}", config.text.contains("pool1:"))
        assertTrue("注解应更新: ${api.text}", api.text.contains("@Async(\"renamed\")"))
        assertFalse("注解不应保留旧名: ${api.text}", api.text.contains("\"pool1\""))
    }

    /** 同一池的多个子键都属于该池，重命名后必须全部留在新池名下。 */
    fun testRenameKeepsAllPropertiesOfPool() {
        val config = addYamlPool("pool1")

        myFixture.renameElement(literalOf(apiFile("pool1"), "pool1"), "renamed")

        assertTrue(config.text.contains("core-pool-size: 5"))
        assertTrue(config.text.contains("maximum-pool-size: 10"))
        assertTrue("子键应挂在新池名下: ${config.text}", config.text.contains("renamed:"))
    }

    fun testRenameFromAnnotationUpdatesRegistration() {
        addYamlPool("javaPool")
        val appConfig = addRegistration("javaPool")
        val api = apiFile("javaPool")

        myFixture.renameElement(literalOf(api, "javaPool"), "renamed")

        assertTrue(
            "注册调用参数应更新: ${appConfig.text}",
            appConfig.text.contains("addAlternativeAsyncExecutor(\"renamed\"")
        )
        assertTrue(api.text.contains("@Async(\"renamed\")"))
    }

    fun testRenameFromYamlKeyUpdatesAnnotation() {
        val config = addYamlPool("pool1")
        val api = apiFile("pool1")
        val key = PsiTreeUtil.findChildrenOfType(config, YAMLKeyValue::class.java)
            .first { it.keyText == "pool1" }

        myFixture.renameElement(key, "renamed")

        assertTrue("YAML 键应更新: ${config.text}", config.text.contains("renamed:"))
        assertTrue("注解应随配置键更新: ${api.text}", api.text.contains("@Async(\"renamed\")"))
        assertFalse("注解不应保留旧名: ${api.text}", api.text.contains("\"pool1\""))
    }

    fun testRenameFromRegistrationUpdatesAnnotation() {
        addYamlPool("javaPool")
        val appConfig = addRegistration("javaPool")
        val api = apiFile("javaPool")
        val registration = PsiTreeUtil.findChildrenOfType(appConfig, PsiLiteralExpression::class.java)
            .first { it.value == "javaPool" }

        myFixture.renameElement(registration, "renamed")

        assertTrue(
            "注册调用参数应更新: ${appConfig.text}",
            appConfig.text.contains("addAlternativeAsyncExecutor(\"renamed\"")
        )
        assertTrue("注解应随注册调用更新: ${api.text}", api.text.contains("@Async(\"renamed\")"))
    }

    /** 从注解重命名后，引用应指向新池名，索引里不残留旧名。 */
    fun testIndexUsesNewPoolNameAfterRename() {
        addYamlPool("pool1")
        val api = apiFile("pool1")

        myFixture.renameElement(literalOf(api, "pool1"), "renamed")

        val literal = literalOf(api, "renamed")
        assertTrue(
            "重命名后引用应能解析到配置",
            AsyncExecutorReferenceProvider.referencesOf(literal).singleOrNull()?.resolve() != null
        )
    }

    /**
     * 2024.1 起 Rename 动作只汇总 renamerFactory 产出的动作；配置里的池名键
     * 不是 `PsiNamedElement`，必须由插件工厂显式提供，否则菜单灰显。
     */
    fun testRenameActionAvailableOnYamlPoolKey() {
        val config = addYamlPool("pool1")
        val context = dataContextAt(config, "pool1")

        assertEquals(
            "配置池名键上应提供插件自己的重命名动作",
            1,
            AsyncExecutorPoolRenamerFactory().createRenamers(context).size
        )
        assertTrue(
            "配置池名键上 Rename 动作应可用",
            RenameElementAction().isAvailable(context)
        )
    }

    /** 光标停在池的属性行上时同样按所属池重命名（不需要精确点在池名上）。 */
    fun testRenameActionAvailableOnPoolPropertyLine() {
        val config = addYamlPool("pool1")
        val context = dataContextAt(config, "maximum-pool-size")

        assertEquals(
            "池的属性行上应提供池重命名动作",
            1,
            AsyncExecutorPoolRenamerFactory().createRenamers(context).size
        )
        assertTrue(RenameElementAction().isAvailable(context))
    }

    /** 注解与注册参数由 renameHandler 负责，配置工厂不应重复提供动作。 */
    fun testRenamerFactoryIgnoresRegistrationArgument() {
        val appConfig = addRegistration("pool1")
        val context = dataContextAt(appConfig, "pool1")

        assertTrue(
            "Java 入口不应由配置工厂接管",
            AsyncExecutorPoolRenamerFactory().createRenamers(context).isEmpty()
        )
    }

    /** 普通 YAML 键不是池名，不应提供池重命名。 */
    fun testRenamerFactoryIgnoresUnrelatedYamlKey() {
        val config = addYamlPool("pool1")
        val context = dataContextAt(config, "lucky")

        assertTrue(
            "普通配置键不应提供池重命名",
            AsyncExecutorPoolRenamerFactory().createRenamers(context).isEmpty()
        )
    }

    /** 构造只含项目、编辑器与文件的最小 DataContext，模拟右键时平台传入的数据。 */
    private fun dataContextAt(file: PsiFile, text: String): DataContext {
        myFixture.openFileInEditor(file.virtualFile)
        val offset = file.text.indexOf(text)
        assertTrue("测试文本应包含 '$text'", offset >= 0)
        myFixture.editor.caretModel.moveToOffset(offset + 1)
        val editor = myFixture.editor
        return DataContext { dataId ->
            when (dataId) {
                CommonDataKeys.PROJECT.name -> file.project
                CommonDataKeys.EDITOR.name -> editor
                CommonDataKeys.PSI_FILE.name -> file
                else -> null
            }
        }
    }

    private fun literalOf(file: PsiFile, value: String): PsiLiteralExpression =
        PsiTreeUtil.findChildrenOfType(file, PsiLiteralExpression::class.java)
            .first { it.value == value }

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

    private fun addYamlPool(poolName: String): PsiFile =
        myFixture.addFileToProject(
            "src/main/resources/application.yml",
            """
            lucky:
              http-client:
                thread-pool:
                  alternative:
                    $poolName:
                      core-pool-size: 5
                      maximum-pool-size: 10
            """.trimIndent()
        )

    private fun addRegistration(poolName: String): PsiFile =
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
