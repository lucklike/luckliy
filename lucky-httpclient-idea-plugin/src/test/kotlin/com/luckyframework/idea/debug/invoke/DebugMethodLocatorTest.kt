package com.luckyframework.idea.debug.invoke

import com.intellij.psi.PsiClass
import com.intellij.psi.PsiJavaFile
import com.intellij.testFramework.fixtures.BasePlatformTestCase

/**
 * 调试目标反查重载方法。
 *
 * Jump to Source 与调试标签恢复都只拿到组件类名 + 方法名 + 参数擦除名：
 * 同名重载必须按完整擦除签名区分，继承方法的参数还要先按组件类的泛型
 * 实参替换（`BaseApi<E>` 的 `E` → `UserEntity`）才能与目标比较。
 */
class DebugMethodLocatorTest : BasePlatformTestCase() {

    fun testSelectsOverloadByErasedComponentType() {
        val child = createChildApi()

        val entity = DebugMethodLocator.find(child, "selectList", listOf("p.UserEntity"))
            ?: error("method not found")
        assertEquals("E", entity.parameterList.parameters.single().type.canonicalText)

        val builder = DebugMethodLocator.find(child, "selectList", listOf("p.LambdaQueryBuilder"))
            ?: error("method not found")
        assertEquals(
            "LambdaQueryBuilder<E>",
            builder.parameterList.parameters.single().type.presentableText
        )
    }

    /** 旧会话可能保存声明视角的擦除名（类型变量擦除为 Object），仍要能命中。 */
    fun testFallsBackToDeclaredErasedTypesForLegacyTargets() {
        val child = createChildApi()

        val entity = DebugMethodLocator.find(child, "selectList", listOf("java.lang.Object"))
            ?: error("method not found")
        assertEquals("E", entity.parameterList.parameters.single().type.canonicalText)
    }

    private fun createChildApi(): PsiClass {
        myFixture.addFileToProject(
            "p/UserEntity.java",
            """
            package p;

            public class UserEntity {
            }
            """.trimIndent()
        )
        myFixture.addFileToProject(
            "p/Page.java",
            """
            package p;

            public class Page {
            }
            """.trimIndent()
        )
        myFixture.addFileToProject(
            "p/LambdaQueryBuilder.java",
            """
            package p;

            public class LambdaQueryBuilder<T> {
            }
            """.trimIndent()
        )
        myFixture.addFileToProject(
            "p/LambdaConditionBuilder.java",
            """
            package p;

            public class LambdaConditionBuilder<T> {
            }
            """.trimIndent()
        )
        myFixture.addFileToProject(
            "p/BaseApi.java",
            """
            package p;

            public interface BaseApi<E> {

                E selectList(LambdaQueryBuilder<E> queryBuilder);

                E selectList(LambdaConditionBuilder<E> conditionBuilder);

                E selectList(Page page);

                E selectList(E queryEntity);
            }
            """.trimIndent()
        )
        myFixture.configureByText(
            "ChildApi.java",
            """
            package p;

            public interface ChildApi extends BaseApi<UserEntity> {
            }
            """.trimIndent()
        )
        return (myFixture.file as PsiJavaFile).classes.single()
    }
}
