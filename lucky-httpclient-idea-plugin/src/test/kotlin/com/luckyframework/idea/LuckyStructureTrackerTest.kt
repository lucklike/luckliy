package com.luckyframework.idea

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiLiteralExpression
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase

/**
 * 导航刷新的失效键：只有声明结构/注解变化才递增，方法体与注释编辑不递增。
 */
class LuckyStructureTrackerTest : BasePlatformTestCase() {

    fun testMethodBodyEditDoesNotBumpStructureCount() {
        val file = myFixture.configureByText(
            "BodyEdit.java",
            """
            public class BodyEdit {
                void run() {
                    int value = 1;
                }
            }
            """.trimIndent()
        ) as PsiJavaFile
        val psiClass = file.classes.single()
        val method = psiClass.findMethodsByName("run", false).single()
        val tracker = LuckyStructureTracker.getInstance(project)
        val before = tracker.modificationCount

        WriteCommandAction.runWriteCommandAction(project) {
            method.body?.add(
                JavaPsiFacade.getElementFactory(project)
                    .createStatementFromText("value++;", psiClass)
            )
        }

        assertEquals("方法体编辑不应触发导航结构刷新", before, tracker.modificationCount)
    }

    fun testAnnotationValueEditBumpsStructureCount() {
        val file = myFixture.configureByText(
            "Annotated.java",
            """
            @interface Marker {
                String value();
            }

            @Marker("a")
            class Annotated {
            }
            """.trimIndent()
        ) as PsiJavaFile
        val literal = PsiTreeUtil.findChildOfType(file, PsiLiteralExpression::class.java)
            ?: error("测试文件缺少字符串字面量")
        val tracker = LuckyStructureTracker.getInstance(project)
        val before = tracker.modificationCount

        WriteCommandAction.runWriteCommandAction(project) {
            literal.replace(
                JavaPsiFacade.getElementFactory(project)
                    .createExpressionFromText("\"b\"", null)
            )
        }

        assertTrue(
            "注解值变化必须触发导航刷新",
            tracker.modificationCount > before
        )
    }
}
