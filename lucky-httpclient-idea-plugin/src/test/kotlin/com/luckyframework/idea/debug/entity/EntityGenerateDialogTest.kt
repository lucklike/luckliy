package com.luckyframework.idea.debug.entity

import com.google.gson.JsonElement
import com.intellij.icons.AllIcons
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.FoldRegion
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.util.Computable
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.ui.JBUI
import com.luckyframework.idea.debug.invoke.DebugTarget
import com.luckyframework.idea.debug.ui.DebugDataFormat
import java.awt.Component
import java.awt.Container
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import javax.swing.JLabel

/**
 * 实体生成弹窗交互：
 *
 * - 数据预览只读，使用声明格式的编辑器，带折叠区，可折叠/展开与格式化；
 * - 代码预览可编辑，使用 Java PSI 文档，折叠区随文本重建，可格式化；
 * - 编辑内容进入生成计划，切换命名规范或选项时重新生成并丢弃旧编辑；
 * - Lombok 与序列化框架下拉驱动生成配置，字段名与 key 不一致时标注序列化注解；
 * - 独立文件模式下可在多文件间切换预览，各文件的编辑分别合并进计划；
 * - 泛型包装模式拆出 BaseResult<T>、类选择标签与返回值提示随模式联动。
 */
class EntityGenerateDialogTest : BasePlatformTestCase() {

    private val sampleJson =
        """{"user_name":"alice","age":20,"tags":["a","b"],"address":{"city":"Shanghai","zip_code":"200000"}}"""

    fun testDataPreviewFoldingFormattingAndCodePreviewEditing() {
        ApplicationManager.getApplication().invokeAndWait {
            val dialog = newDialog(sampleJson)
            try {
                assertEquals("JSON", dialog.dataPreviewFileTypeForTest())
                assertEquals("JAVA", dialog.codePreviewFileTypeForTest())
                assertTrue(dialog.dataEditorIsViewerForTest())
                assertFalse(dialog.codeEditorIsViewerForTest())

                val dataEditor = dialog.dataPreviewEditorForTest()
                val codeEditor = dialog.codePreviewEditorForTest()
                assertNotNull(dataEditor)
                assertNotNull(codeEditor)

                // 行号与折叠栏开启，供语法高亮与折叠使用
                assertTrue(dataEditor!!.settings.isLineNumbersShown)
                assertTrue(dataEditor.settings.isFoldingOutlineShown)
                assertTrue(codeEditor!!.settings.isLineNumbersShown)
                assertTrue(codeEditor.settings.isFoldingOutlineShown)

                // JSON 数据预览与生成代码均有折叠区
                assertTrue("data fold regions=${foldRegions(dataEditor).size}", foldRegions(dataEditor).isNotEmpty())
                assertTrue("code fold regions=${foldRegions(codeEditor).size}", foldRegions(codeEditor).isNotEmpty())

                // 折叠全部与展开全部
                dialog.setDataExpandedForTest(false)
                assertTrue(foldRegions(dataEditor).all { !it.isExpanded })
                dialog.setDataExpandedForTest(true)
                assertTrue(foldRegions(dataEditor).all { it.isExpanded })
                dialog.setCodeExpandedForTest(false)
                assertTrue(foldRegions(codeEditor).all { !it.isExpanded })
                dialog.setCodeExpandedForTest(true)
                assertTrue(foldRegions(codeEditor).all { it.isExpanded })

                // 数据预览格式化：单行 JSON 被格式化成多行并重建折叠区
                dialog.replaceDataTextForTest(sampleJson)
                dialog.formatDataPreviewForTest()
                val formattedData = dialog.dataPreviewTextForTest()
                assertTrue(formattedData.contains("\n"))
                assertTrue(formattedData.contains("\"address\": {"))
                assertTrue("data fold regions after format=${foldRegions(dataEditor).size}",
                    foldRegions(dataEditor).isNotEmpty())

                // 代码预览格式化：压缩 Java 源码被格式化，且结果进入生成计划
                dialog.setCodePreviewTextForTest(
                    "package com.example.response;public class GetUserResponse{private String user_name;}"
                )
                dialog.formatCodePreviewForTest()
                val formattedCode = dialog.codePreviewTextForTest()
                assertTrue(formattedCode.contains("\n"))
                assertTrue(formattedCode.contains("private String user_name;"))
                assertEquals(formattedCode, dialog.plan!!.outcome.files.single().content)
            } finally {
                dialog.close(0)
            }
        }
    }

    fun testCodePreviewVirtualFileNameMatchesGeneratedClassName() {
        ApplicationManager.getApplication().invokeAndWait {
            val dialog = newDialog(sampleJson)
            try {
                // public 顶层类要求文件名与类名一致，预览虚拟文件不能固定为占位名
                assertEquals("GetUserResponse.java", codePreviewPsiFileName(dialog))

                // 独立文件模式下切换预览文件，虚拟文件名随之切换
                dialog.setNestedModeForTest(NestedClassMode.SEPARATE_CLASS)
                val nestedFile = dialog.plan!!.outcome.files.first { it.className != "GetUserResponse" }
                dialog.selectPreviewFileForTest(nestedFile.fileName)
                assertEquals(nestedFile.fileName, codePreviewPsiFileName(dialog))
            } finally {
                dialog.close(0)
            }
        }
    }

    private fun codePreviewPsiFileName(dialog: EntityGenerateDialog): String? {
        val editor = dialog.codePreviewEditorForTest() ?: return null
        return ApplicationManager.getApplication().runReadAction(
            Computable {
                PsiDocumentManager.getInstance(project).getPsiFile(editor.document)?.name
            }
        )
    }

    fun testXmlDataPreviewUsesXmlEditorAndFolds() {
        ApplicationManager.getApplication().invokeAndWait {
            val dialog = newDialog(sampleJson, DebugDataFormat.XML)
            try {
                assertEquals("XML", dialog.dataPreviewFileTypeForTest())
                val text = dialog.dataPreviewTextForTest()
                assertTrue(text.contains("<result>"))
                assertTrue(text.contains("<user_name>alice</user_name>"))
                val editor = dialog.dataPreviewEditorForTest()
                assertNotNull(editor)
                assertTrue("xml fold regions=${foldRegions(editor!!).size}", foldRegions(editor).isNotEmpty())
                dialog.formatDataPreviewForTest()
                assertTrue(dialog.dataPreviewTextForTest().contains("<user_name>alice</user_name>"))
            } finally {
                dialog.close(0)
            }
        }
    }

    fun testCodeEditsAndNamingStrategyUpdateGenerationPlan() {
        ApplicationManager.getApplication().invokeAndWait {
            val dialog = newDialog(sampleJson)
            try {
                val initialPlan = dialog.plan
                assertNotNull(initialPlan)
                assertEquals(FieldNamingStrategy.SAME_AS_DATA, initialPlan!!.config.fieldNamingStrategy)
                val original = initialPlan.outcome.files.single().content
                assertTrue(original.contains("private String user_name;"))
                assertFalse(original.contains("@JsonProperty"))

                // 编辑代码预览后，编辑内容进入生成计划
                dialog.setCodePreviewTextForTest("$original\n// edited in preview")
                val editedPlan = dialog.plan
                assertNotNull(editedPlan)
                assertTrue(editedPlan!!.outcome.files.single().content.contains("// edited in preview"))

                // 切换命名规范为 camelCase：字段名与 key 不一致但未选择序列化框架时提示并阻止生成
                dialog.setNamingForTest(FieldNamingStrategy.CAMEL_CASE)
                assertNull(dialog.plan)
                assertTrue(dialog.codePreviewTextForTest().startsWith("// Serialization framework "))
                assertTrue(dialog.serializationErrorForTest().isNotEmpty())
                assertTrue(dialog.validateInputsForTest()!!.startsWith("Serialization framework "))

                // 选择序列化框架后丢弃旧编辑重新生成，并标注所选框架的注解
                dialog.toggleSerializationForTest(SerializationFramework.JACKSON)
                val camelPlan = dialog.plan
                assertNotNull(camelPlan)
                assertEquals(FieldNamingStrategy.CAMEL_CASE, camelPlan!!.config.fieldNamingStrategy)
                assertEquals(
                    setOf(SerializationFramework.JACKSON),
                    camelPlan.config.serializationFrameworks
                )
                val camel = camelPlan.outcome.files.single().content
                assertFalse(camel.contains("// edited in preview"))
                assertTrue(camel.contains("private String userName;"))
                assertTrue(camel.contains("@JsonProperty(\"user_name\")"))
                assertTrue(camel.contains("import com.fasterxml.jackson.annotation.JsonProperty;"))
                assertTrue(camel.contains("private String zipCode;"))
                assertTrue(camel.contains("@JsonProperty(\"zip_code\")"))
                assertTrue(dialog.codePreviewTextForTest().contains("private String userName;"))
                assertTrue(dialog.serializationErrorForTest().isEmpty())
                // 与数据 key 一致的字段也会按所选框架标注
                assertTrue(camel.contains("@JsonProperty(\"age\")"))
            } finally {
                dialog.close(0)
            }
        }
    }

    fun testLombokAndSerializationDropdownsUpdatePlanAndPreview() {
        ApplicationManager.getApplication().invokeAndWait {
            val dialog = newDialog(sampleJson)
            try {
                assertEquals("@Data", dialog.lombokSummaryForTest())
                assertEquals("None", dialog.serializationSummaryForTest())
                // 已选项以胶囊文案展示，空选择不显示胶囊
                assertEquals(listOf("@Data"), dialog.lombokSummaryChipsForTest())
                assertTrue(dialog.serializationSummaryChipsForTest().isEmpty())

                // 取消 Lombok：生成 getter/setter，下拉摘要显示 None
                dialog.toggleLombokForTest(LombokAnnotation.DATA)
                assertEquals("None", dialog.lombokSummaryForTest())
                assertTrue(dialog.lombokSummaryChipsForTest().isEmpty())
                val noLombok = dialog.plan!!
                assertFalse(noLombok.config.useLombok)
                assertTrue(noLombok.config.lombokAnnotations.isEmpty())
                val code = noLombok.outcome.files.single().content
                assertFalse(code.contains("@Data"))
                assertTrue(code.contains("public String getUser_name()"))
                assertTrue(code.contains("public void setUser_name(String user_name)"))
                assertTrue(code.contains("@Override\n    public String toString()"))

                // 勾选多项 Lombok 注解时摘要按声明顺序展示，已覆盖的 getter/setter 自动移除
                dialog.toggleLombokForTest(LombokAnnotation.GETTER)
                dialog.toggleLombokForTest(LombokAnnotation.SETTER)
                assertEquals("@Getter, @Setter", dialog.lombokSummaryForTest())
                assertEquals(listOf("@Getter", "@Setter"), dialog.lombokSummaryChipsForTest())
                val lombokCode = dialog.plan!!.outcome.files.single().content
                assertFalse(lombokCode.contains("public String getUser_name()"))
                assertFalse(lombokCode.contains("public void setUser_name("))
                assertTrue(lombokCode.contains("@Override\n    public String toString()"))

                // 选择序列化框架：摘要显示框架名，预览与计划带对应注解
                dialog.toggleSerializationForTest(SerializationFramework.JACKSON)
                assertEquals("Jackson", dialog.serializationSummaryForTest())
                assertEquals(listOf("Jackson"), dialog.serializationSummaryChipsForTest())
                assertEquals(
                    setOf(SerializationFramework.JACKSON),
                    dialog.plan!!.config.serializationFrameworks
                )
                assertTrue(dialog.codePreviewTextForTest().contains("@JsonProperty(\"user_name\")"))
                assertTrue(
                    dialog.plan!!.outcome.files.single().content
                        .contains("import com.fasterxml.jackson.annotation.JsonProperty;")
                )

                // 多个框架按声明顺序展示胶囊
                dialog.toggleSerializationForTest(SerializationFramework.GSON)
                assertEquals("Jackson, Gson", dialog.serializationSummaryForTest())
                assertEquals(listOf("Jackson", "Gson"), dialog.serializationSummaryChipsForTest())

                // 全部取消后回到 None 且不显示胶囊
                dialog.toggleSerializationForTest(SerializationFramework.JACKSON)
                dialog.toggleSerializationForTest(SerializationFramework.GSON)
                assertEquals("None", dialog.serializationSummaryForTest())
                assertTrue(dialog.serializationSummaryChipsForTest().isEmpty())
                assertTrue(dialog.plan!!.config.serializationFrameworks.isEmpty())
            } finally {
                dialog.close(0)
            }
        }
    }

    fun testInlineEllipsisAndInheritanceUpdatePlan() {
        ApplicationManager.getApplication().invokeAndWait {
            val dialog = newDialog(sampleJson)
            try {
                // 包名与类名输入框内各内嵌一个可点击的省略号
                assertEquals(1, dialog.packageEllipsisCountForTest())
                assertEquals(1, dialog.classNameEllipsisCountForTest())
                assertTrue(dialog.packageEllipsisHasActionForTest())
                assertTrue(dialog.classNameEllipsisHasActionForTest())
                assertEquals(
                    "Extend a class or implement interfaces",
                    dialog.classNameEllipsisTooltipForTest()
                )

                // 选择父类与多个接口后生成计划与代码预览同步出现 extends / implements
                dialog.setInheritanceForTest(
                    "com.example.BaseEntity",
                    listOf("java.io.Serializable", "com.example.Marker")
                )
                assertEquals("com.example.BaseEntity", dialog.superClassNameForTest())
                assertEquals(
                    listOf("java.io.Serializable", "com.example.Marker"),
                    dialog.interfaceNamesForTest()
                )
                val plan = dialog.plan!!
                assertEquals("com.example.BaseEntity", plan.config.superClassName)
                assertEquals(
                    listOf("java.io.Serializable", "com.example.Marker"),
                    plan.config.interfaceNames
                )
                val code = plan.outcome.files.single().content
                assertTrue(
                    code.contains(
                        "public class GetUserResponse extends BaseEntity implements Serializable, Marker {"
                    )
                )
                assertTrue(code.contains("import com.example.BaseEntity;"))
                assertTrue(code.contains("import java.io.Serializable;"))
                assertTrue(code.contains("import com.example.Marker;"))
                assertTrue(dialog.codePreviewTextForTest().contains("extends BaseEntity"))
                assertTrue(
                    dialog.classNameEllipsisTooltipForTest()!!.contains("com.example.BaseEntity")
                )

                // 清空继承后恢复普通类声明
                dialog.setInheritanceForTest(null, emptyList())
                val cleared = dialog.plan!!
                assertNull(cleared.config.superClassName)
                assertTrue(cleared.config.interfaceNames.isEmpty())
                val clearedCode = cleared.outcome.files.single().content
                assertFalse(clearedCode.contains(" extends "))
                assertFalse(clearedCode.contains(" implements "))

                // 继承的类型与实体类简单名冲突时拒绝生成
                dialog.setInheritanceForTest("com.other.GetUserResponse", emptyList())
                assertNull(dialog.plan)
                assertTrue(dialog.codePreviewTextForTest().startsWith("// Class name "))
            } finally {
                dialog.close(0)
            }
        }
    }

    fun testInheritanceDialogBuildsAndKeepsInitialSelections() {
        ApplicationManager.getApplication().invokeAndWait {
            val dialog = EntityInheritanceDialog(
                project,
                "com.example.BaseEntity",
                listOf("java.io.Serializable", "com.example.Marker", "java.io.Serializable"),
                "GetUserResponse"
            )
            try {
                assertNotNull(dialog.createCenterPanelForTest())
                assertEquals("com.example.BaseEntity", dialog.selectedSuperClass)
                assertEquals(
                    listOf("java.io.Serializable", "com.example.Marker"),
                    dialog.selectedInterfaces
                )
            } finally {
                dialog.close(0)
            }
        }
    }

    fun testInheritanceDialogUsesIconActionsAndRemovesMultipleInterfaces() {
        ApplicationManager.getApplication().invokeAndWait {
            val dialog = EntityInheritanceDialog(
                project,
                null,
                listOf("java.io.Serializable", "com.example.Marker", "java.lang.Cloneable"),
                "GetUserResponse"
            )
            try {
                dialog.createCenterPanelForTest()
                // 父类与接口操作均为纯图标按钮，不再显示文字按钮
                (dialog.superActionButtonsForTest() + dialog.interfaceActionButtonsForTest())
                    .forEach { button ->
                        assertTrue(button.text.isNullOrEmpty())
                        assertNotNull(button.icon)
                    }
                // 列表支持多选，可一次移除多个接口
                assertFalse(dialog.removeInterfaceEnabledForTest())
                dialog.selectInterfacesForTest(listOf(0, 2))
                assertTrue(dialog.removeInterfaceEnabledForTest())
                dialog.removeSelectedInterfacesForTest()
                assertEquals(listOf("com.example.Marker"), dialog.selectedInterfaces)
            } finally {
                dialog.close(0)
            }
        }
    }

    fun testInheritanceDialogShowsClassAndInterfaceIcons() {
        ApplicationManager.getApplication().invokeAndWait {
            val dialog = EntityInheritanceDialog(
                project,
                "com.example.BaseEntity",
                listOf("java.io.Serializable", "com.example.Marker"),
                "GetUserResponse"
            )
            try {
                dialog.createCenterPanelForTest()
                // 已选父类前展示类图标
                assertSame(AllIcons.Nodes.Class, dialog.superClassIconForTest())
                // 每个接口行前展示接口图标，后接接口全限定名
                listOf("java.io.Serializable", "com.example.Marker").forEachIndexed { index, name ->
                    val row = dialog.interfaceRenderedRowForTest(index)
                    assertNotNull(row)
                    val labels = collectLabels(row!!)
                    assertTrue(labels.any { it.icon === AllIcons.Nodes.Interface })
                    assertTrue(labels.any { it.text == name })
                }
                assertNull(dialog.interfaceRenderedRowForTest(2))

                // 未选择父类时不展示类图标，仅显示 None 占位
                val emptyDialog = EntityInheritanceDialog(project, null, emptyList(), "GetUserResponse")
                try {
                    emptyDialog.createCenterPanelForTest()
                    assertNull(emptyDialog.superClassIconForTest())
                    assertNull(emptyDialog.interfaceRenderedRowForTest(0))
                } finally {
                    emptyDialog.close(0)
                }
            } finally {
                dialog.close(0)
            }
        }
    }

    fun testSeparateFilesPreviewSwitchesAndKeepsPerFileEdits() {
        ApplicationManager.getApplication().invokeAndWait {
            val dialog = newDialog(sampleJson)
            try {
                dialog.setNestedModeForTest(NestedClassMode.SEPARATE_CLASS)
                val plan = dialog.plan!!
                val files = plan.outcome.files
                assertTrue("files=${files.map { it.fileName }}", files.size >= 2)
                val rootFile = files.first { it.className == "GetUserResponse" }
                val nestedFile = files.first { it.className != "GetUserResponse" }
                assertEquals(rootFile.content, dialog.codePreviewTextForTest())

                // 切到嵌套类文件并编辑
                dialog.selectPreviewFileForTest(nestedFile.fileName)
                assertEquals(nestedFile.content, dialog.codePreviewTextForTest())
                dialog.setCodePreviewTextForTest("${nestedFile.content}\n// nested edit")

                // 切回根类文件再切回来，各文件的编辑互不影响并合并进计划
                dialog.selectPreviewFileForTest(rootFile.fileName)
                assertEquals(rootFile.content, dialog.codePreviewTextForTest())
                dialog.setCodePreviewTextForTest("${rootFile.content}\n// root edit")
                dialog.selectPreviewFileForTest(nestedFile.fileName)
                assertTrue(dialog.codePreviewTextForTest().contains("// nested edit"))

                val editedPlan = dialog.plan!!
                val editedFiles = editedPlan.outcome.files.associateBy { it.fileName }
                assertTrue(editedFiles.getValue(rootFile.fileName).content.contains("// root edit"))
                assertTrue(editedFiles.getValue(nestedFile.fileName).content.contains("// nested edit"))
            } finally {
                dialog.close(0)
            }
        }
    }

    fun testModuleSelectorDefaultsAndClearsPackageForOtherModule() {
        ApplicationManager.getApplication().invokeAndWait {
            val dialog = newDialog(sampleJson)
            val currentModule = ModuleManager.getInstance(project).modules.first().name
            try {
                // 模块默认当前模块，输入框内嵌省略号可打开模块选择
                assertEquals(1, dialog.moduleEllipsisCountForTest())
                assertTrue(dialog.moduleEllipsisHasActionForTest())
                assertEquals(currentModule, dialog.moduleNameForTest())
                assertEquals(currentModule, dialog.moduleFieldTextForTest())

                // 包名默认当前方法所在包 + response，包选择默认定位到当前模块与方法所在包
                assertEquals("com.example.response", dialog.packageTextForTest())
                assertEquals("com.example", dialog.packageChooserAnchorForTest())
                assertEquals(currentModule, dialog.packageChooserPreferredModuleForTest())
                assertEquals("com.example", dialog.packageChooserPreferredPackageForTest())
                assertNotNull(dialog.plan)
                assertEquals("com.example.response", dialog.plan!!.config.packageName)
                assertEquals(currentModule, dialog.plan!!.config.moduleName)

                // 选择非当前模块：包名清空并成为必填项，即时提示；包选择默认展示所选模块
                dialog.setModuleForTest("other-module")
                assertEquals("other-module", dialog.moduleNameForTest())
                assertEquals("other-module", dialog.moduleFieldTextForTest())
                assertEquals("other-module", dialog.packageChooserPreferredModuleForTest())
                assertEquals("", dialog.packageChooserPreferredPackageForTest())
                assertTrue(dialog.packageTextForTest().isEmpty())
                assertTrue(dialog.packagePlaceholderForTest().contains("Required"))
                assertNull(dialog.plan)
                assertTrue(dialog.validateInputsForTest()!!.startsWith("Package name "))
                assertTrue(dialog.packageErrorForTest().startsWith("Package name "))
                assertTrue(dialog.codePreviewTextForTest().startsWith("// Package name "))

                // 填写包名后可以生成，计划记录所选模块
                dialog.setPackageTextForTest("com.other.response")
                assertTrue(dialog.packageErrorForTest().isEmpty())
                val otherPlan = dialog.plan
                assertNotNull(otherPlan)
                assertEquals("other-module", otherPlan!!.config.moduleName)
                assertEquals("com.other.response", otherPlan.config.packageName)
                assertTrue(otherPlan.outcome.files.single().content.startsWith("package com.other.response;"))

                // 切回当前模块且包名为空时恢复默认包
                dialog.setPackageTextForTest("")
                assertNull(dialog.plan)
                dialog.setModuleForTest(currentModule)
                assertEquals(currentModule, dialog.moduleNameForTest())
                assertEquals("com.example.response", dialog.packageTextForTest())
                assertNotNull(dialog.plan)

                // 从包树选择其他模块下的包：目标模块同步切换并写入包名
                dialog.selectPackageForTest("third-module", "com.third.response")
                assertEquals("third-module", dialog.moduleNameForTest())
                assertEquals("third-module", dialog.moduleFieldTextForTest())
                assertEquals("com.third.response", dialog.packageTextForTest())
                assertEquals("third-module", dialog.packageChooserPreferredModuleForTest())
                assertEquals("", dialog.packageChooserPreferredPackageForTest())
                assertTrue(dialog.packageErrorForTest().isEmpty())
                val thirdPlan = dialog.plan
                assertNotNull(thirdPlan)
                assertEquals("third-module", thirdPlan!!.config.moduleName)
                assertEquals("com.third.response", thirdPlan.config.packageName)
            } finally {
                dialog.close(0)
            }
        }
    }

    fun testPackageAndClassNameValidatePromptlyAgainstJavaRules() {
        ApplicationManager.getApplication().invokeAndWait {
            val dialog = newDialog(sampleJson)
            try {
                // 包名不合法：实时错误提示并阻止生成
                dialog.setPackageTextForTest("com.1bad.pkg")
                assertNull(dialog.plan)
                assertTrue(dialog.packageErrorForTest().contains("invalid"))
                assertTrue(dialog.codePreviewTextForTest().startsWith("// Package name "))
                assertTrue(dialog.validateInputsForTest()!!.startsWith("Package name "))

                // 包名为空
                dialog.setPackageTextForTest("")
                assertTrue(dialog.packageErrorForTest().contains("must not be empty"))
                assertNull(dialog.plan)

                // 恢复合法包名
                dialog.setPackageTextForTest("com.example.response")
                assertTrue(dialog.packageErrorForTest().isEmpty())
                assertNotNull(dialog.plan)

                // 类名不合法：数字开头、关键字、保留类型名、空值均即时提示
                dialog.setClassNameTextForTest("1BadName")
                assertNull(dialog.plan)
                assertTrue(dialog.classNameErrorForTest().contains("Java identifier"))
                assertTrue(dialog.codePreviewTextForTest().startsWith("// Class name "))

                dialog.setClassNameTextForTest("class")
                assertTrue(dialog.classNameErrorForTest().contains("Java identifier"))
                assertNull(dialog.plan)

                dialog.setClassNameTextForTest("String")
                assertTrue(dialog.classNameErrorForTest().contains("reserved"))
                assertNull(dialog.plan)

                dialog.setClassNameTextForTest("")
                assertTrue(dialog.classNameErrorForTest().contains("must not be empty"))
                assertNull(dialog.plan)

                // 恢复合法类名
                dialog.setClassNameTextForTest("GetUserResponse")
                assertTrue(dialog.classNameErrorForTest().isEmpty())
                assertNotNull(dialog.plan)
            } finally {
                dialog.close(0)
            }
        }
    }

    fun testModuleChooserTreeShowsProjectAndModules() {
        ApplicationManager.getApplication().invokeAndWait {
            val modules = ModuleManager.getInstance(project).modules.toList()
            val currentModule = modules.first()
            val dialog = EntityModuleChooserDialog(project, modules, currentModule.name)
            try {
                assertNotNull(dialog.createCenterPanelForTest())
                assertEquals(project.name, dialog.projectRootNameForTest())
                assertTrue(
                    "tree modules=${dialog.moduleNamesInTreeForTest()}",
                    dialog.moduleNamesInTreeForTest().containsAll(modules.map { it.name })
                )
                assertEquals(currentModule.name, dialog.selectedModuleNameForTest())
                assertTrue(dialog.okEnabledForTest())
            } finally {
                dialog.close(0)
            }

            // 首选模块不存在时回退选中树中的第一个模块
            val fallback = EntityModuleChooserDialog(project, modules, "missing-module")
            try {
                assertEquals(
                    modules.map { it.name }.minOrNull(),
                    fallback.selectedModuleNameForTest()
                )
            } finally {
                fallback.close(0)
            }
        }
    }

    fun testPackageChooserTreeShowsModulesAndDefaultSelection() {
        ApplicationManager.getApplication().invokeAndWait {
            val modulePackages = listOf(
                EntityModulePackages(
                    "auth-server",
                    listOf(
                        "com.lucklike.auth.trace",
                        "com.lucklike.auth.trace.response",
                        "org.demo"
                    )
                ),
                EntityModulePackages("ldemo", listOf("com.ldemo.api"))
            )

            // 顶层为项目模块，模块下按层级展示包；默认定位到当前模块与方法所在包
            val dialog = EntityPackageChooserDialog(
                project,
                modulePackages,
                "auth-server",
                "com.lucklike.auth.trace"
            )
            try {
                dialog.createCenterPanelForTest()
                assertEquals(listOf("auth-server", "ldemo"), dialog.topLevelModuleNamesForTest())
                assertEquals(listOf("com", "org"), dialog.childPackageSegmentsForTest("auth-server", null))
                assertEquals(listOf("lucklike"), dialog.childPackageSegmentsForTest("auth-server", "com"))
                assertEquals(listOf("auth"), dialog.childPackageSegmentsForTest("auth-server", "com.lucklike"))
                assertEquals(
                    listOf("trace"),
                    dialog.childPackageSegmentsForTest("auth-server", "com.lucklike.auth")
                )
                assertEquals(
                    listOf("response"),
                    dialog.childPackageSegmentsForTest("auth-server", "com.lucklike.auth.trace")
                )
                assertEquals(listOf("api"), dialog.childPackageSegmentsForTest("ldemo", "com.ldemo"))
                assertTrue(dialog.isModuleExpandedForTest("auth-server"))
                assertEquals("auth-server", dialog.selectedModuleNameForTest())
                assertEquals("com.lucklike.auth.trace", dialog.selectedPackageNameForTest())
                assertEquals(
                    EntityPackageSelection("auth-server", "com.lucklike.auth.trace"),
                    dialog.selectedSelection
                )
                assertTrue(dialog.okEnabledForTest())
            } finally {
                dialog.close(0)
            }

            // 目标模块与方法所在模块不同：默认展开并展示用户选择的模块，不预选包
            val otherModule = EntityPackageChooserDialog(project, modulePackages, "ldemo", "")
            try {
                otherModule.createCenterPanelForTest()
                assertTrue(otherModule.isModuleExpandedForTest("ldemo"))
                assertEquals("ldemo", otherModule.selectedModuleNameForTest())
                assertNull(otherModule.selectedPackageNameForTest())
                assertNull(otherModule.selectedSelection)
                assertFalse(otherModule.okEnabledForTest())
            } finally {
                otherModule.close(0)
            }
        }
    }

    fun testPackageIndexCollectsPackagesFromModuleSourceRoots() {
        val module = ModuleManager.getInstance(project).modules.first()
        myFixture.addFileToProject(
            "com/lucklike/auth/trace/PackageIndexProbeApi.java",
            "package com.lucklike.auth.trace;\n\npublic class PackageIndexProbeApi {\n}"
        )
        ApplicationManager.getApplication().invokeAndWait {
            val collected = EntityPackageIndex.collect(project, listOf(module))
            assertEquals(listOf(module.name), collected.map { it.moduleName })
            val packages = collected.single().packages
            assertTrue("packages=$packages", packages.contains("com.lucklike.auth.trace"))
            assertTrue("packages=$packages", packages.contains("com.lucklike.auth"))
            assertTrue("packages=$packages", packages.contains("com.lucklike"))
        }
    }

    fun testLombokAndSerializationChipsSupportRemoval() {
        ApplicationManager.getApplication().invokeAndWait {
            val dialog = newDialog(sampleJson)
            try {
                // Lombok 胶囊右侧带删除区域；删除后立即取消该选项并重新生成
                assertEquals(listOf("@Data"), dialog.lombokSummaryChipsForTest())
                assertTrue(dialog.lombokChipHasRemoveAreaForTest(0))
                dialog.removeLombokChipForTest(0)
                assertEquals("None", dialog.lombokSummaryForTest())
                assertTrue(dialog.lombokSummaryChipsForTest().isEmpty())
                assertFalse(dialog.lombokChipHasRemoveAreaForTest(0))
                val noLombokPlan = dialog.plan!!
                assertFalse(noLombokPlan.config.useLombok)
                val noLombokCode = noLombokPlan.outcome.files.single().content
                assertFalse(noLombokCode.contains("@Data"))
                assertTrue(noLombokCode.contains("public String getUser_name()"))
                assertTrue(noLombokCode.contains("public void setUser_name(String user_name)"))
                assertTrue(noLombokCode.contains("@Override\n    public String toString()"))

                // 多个 Lombok 胶囊时只删除点中的那一个，其余注解与自动方法按需保留
                dialog.toggleLombokForTest(LombokAnnotation.GETTER)
                dialog.toggleLombokForTest(LombokAnnotation.SETTER)
                assertEquals(listOf("@Getter", "@Setter"), dialog.lombokSummaryChipsForTest())
                assertTrue(dialog.lombokChipHasRemoveAreaForTest(0))
                assertTrue(dialog.lombokChipHasRemoveAreaForTest(1))
                dialog.removeLombokChipForTest(0)
                assertEquals(listOf("@Setter"), dialog.lombokSummaryChipsForTest())
                assertFalse(dialog.lombokChipHasRemoveAreaForTest(1))
                val setterOnlyPlan = dialog.plan!!
                assertEquals(setOf(LombokAnnotation.SETTER), setterOnlyPlan.config.lombokAnnotations)
                val setterOnlyCode = setterOnlyPlan.outcome.files.single().content
                assertTrue(setterOnlyCode.contains("@Setter"))
                assertFalse(setterOnlyCode.contains("@Getter"))
                assertTrue(setterOnlyCode.contains("public String getUser_name()"))
                assertFalse(setterOnlyCode.contains("public void setUser_name("))

                // 序列化胶囊同样支持删除：删除 Jackson 后仅保留 Gson 注解
                dialog.toggleSerializationForTest(SerializationFramework.JACKSON)
                dialog.toggleSerializationForTest(SerializationFramework.GSON)
                assertEquals(listOf("Jackson", "Gson"), dialog.serializationSummaryChipsForTest())
                assertTrue(dialog.serializationChipHasRemoveAreaForTest(0))
                assertTrue(dialog.serializationChipHasRemoveAreaForTest(1))
                dialog.removeSerializationChipForTest(0)
                assertEquals("Gson", dialog.serializationSummaryForTest())
                assertEquals(listOf("Gson"), dialog.serializationSummaryChipsForTest())
                assertFalse(dialog.serializationChipHasRemoveAreaForTest(1))
                val gsonPlan = dialog.plan!!
                assertEquals(
                    setOf(SerializationFramework.GSON),
                    gsonPlan.config.serializationFrameworks
                )
                val gsonCode = gsonPlan.outcome.files.single().content
                assertTrue(gsonCode.contains("@SerializedName(\"user_name\")"))
                assertFalse(gsonCode.contains("@JsonProperty"))

                // 字段名与 key 不一致时必须保留序列化框架：删除最后一个胶囊后提示并阻止生成
                dialog.setNamingForTest(FieldNamingStrategy.CAMEL_CASE)
                dialog.removeSerializationChipForTest(0)
                assertEquals("None", dialog.serializationSummaryForTest())
                assertTrue(dialog.serializationSummaryChipsForTest().isEmpty())
                assertNull(dialog.plan)
                assertTrue(dialog.serializationErrorForTest().isNotEmpty())
            } finally {
                dialog.close(0)
            }
        }
    }

    fun testClassSelectorShowsAllClassesAndSwitchesClassFields() {
        ApplicationManager.getApplication().invokeAndWait {
            val dialog = newDialog(sampleJson)
            val currentModule = ModuleManager.getInstance(project).modules.first().name
            try {
                // 多类结构时头部展示类选择下拉框，默认主类且包含全部子类
                assertTrue(dialog.classSelectorVisibleForTest())
                assertTrue(dialog.classSelectorEnabledForTest())
                assertEquals(listOf("GetUserResponse", "AddressInfo"), dialog.classSelectorItemsForTest())
                assertEquals("GetUserResponse", dialog.classSelectorSelectedNameForTest())
                assertEquals(0, dialog.selectedClassIdForTest())
                assertEquals("GetUserResponse", dialog.classNameTextForTest())
                assertEquals("com.example.response", dialog.packageTextForTest())
                assertEquals(currentModule, dialog.moduleNameForTest())
                assertTrue(dialog.moduleFieldEnabledForTest())
                assertTrue(dialog.packageFieldEnabledForTest())
                assertTrue(dialog.nestedComboEnabledForTest())
                assertTrue(dialog.classNameFieldEnabledForTest())
                assertEquals(1, dialog.classNameEllipsisCountForTest())

                // 切换到子类：左侧字段随之更新为子类信息
                dialog.selectClassForTest(1)
                assertEquals(1, dialog.selectedClassIdForTest())
                assertEquals("AddressInfo", dialog.classSelectorSelectedNameForTest())
                assertEquals("AddressInfo", dialog.classNameTextForTest())
                assertEquals("com.example.response", dialog.packageTextForTest())
                assertEquals(currentModule, dialog.moduleNameForTest())
                assertEquals(currentModule, dialog.moduleFieldTextForTest())
                assertFalse(dialog.moduleFieldEnabledForTest())
                assertFalse(dialog.packageFieldEnabledForTest())
                assertFalse(dialog.nestedComboEnabledForTest())
                assertTrue(dialog.classNameFieldEnabledForTest())
                assertEquals(1, dialog.classNameEllipsisCountForTest())
                assertEquals("GetUserResponse.java", codePreviewPsiFileName(dialog))

                // 切回主类：主类可编辑选项恢复，继承省略号始终展示
                dialog.selectClassForTest(0)
                assertEquals(0, dialog.selectedClassIdForTest())
                assertEquals("GetUserResponse", dialog.classNameTextForTest())
                assertEquals("com.example.response", dialog.packageTextForTest())
                assertTrue(dialog.moduleFieldEnabledForTest())
                assertTrue(dialog.packageFieldEnabledForTest())
                assertTrue(dialog.nestedComboEnabledForTest())
                assertEquals(1, dialog.classNameEllipsisCountForTest())
            } finally {
                dialog.close(0)
            }

            // 单一类结构时不展示类选择下拉框
            val simpleDialog = newDialog("""{"id": 1, "name": "a"}""")
            try {
                assertFalse(simpleDialog.classSelectorVisibleForTest())
            } finally {
                simpleDialog.close(0)
            }
        }
    }

    fun testClassSelectorOptionsShowKindPillIconAndJumpPreviewToClass() {
        ApplicationManager.getApplication().invokeAndWait {
            val dialog = newDialog(sampleJson)
            try {
                assertNotNull(dialog.codePreviewEditorForTest())

                // 下拉选项区分主类与衍生类：胶囊标签 + 类图标 + 类名
                assertEquals(listOf("Main", "Derived"), dialog.classSelectorItemTagsForTest())
                val rootOption = dialog.classSelectorRenderedOptionForTest(0)
                assertNotNull(rootOption)
                val rootLabels = collectLabels(rootOption!!)
                assertTrue(rootLabels.any { it.text == "Main" })
                assertTrue(rootLabels.any { it.text == "GetUserResponse" })
                assertTrue(rootLabels.any { it.icon != null })
                assertTrue(rootLabels.none { it.text == "Derived" })

                val childOption = dialog.classSelectorRenderedOptionForTest(1)
                assertNotNull(childOption)
                val childLabels = collectLabels(childOption!!)
                assertTrue(childLabels.any { it.text == "Derived" })
                assertTrue(childLabels.any { it.text == "AddressInfo" })
                assertTrue(childLabels.any { it.icon != null })
                assertTrue(childLabels.none { it.text == "Main" })

                val selectedView = dialog.classSelectorRenderedSelectedForTest()
                assertNotNull(selectedView)
                val selectedLabels = collectLabels(selectedView!!)
                assertTrue(selectedLabels.any { it.text == "Main" })
                assertTrue(selectedLabels.any { it.icon != null })

                // 切换类时预览光标、滚动目标与类声明图标标记同步跳到对应类声明
                val innerText = dialog.codePreviewTextForTest()
                val rootOffset = innerText.indexOf("class GetUserResponse") + "class ".length
                val childOffset = innerText.indexOf("class AddressInfo") + "class ".length

                dialog.selectClassForTest(1)
                assertEquals(childOffset, dialog.codePreviewCaretOffsetForTest())
                assertEquals(childOffset, dialog.selectedClassGutterOffsetForTest())
                assertEquals("Derived class: AddressInfo", dialog.selectedClassGutterTooltipForTest())

                dialog.selectClassForTest(0)
                assertEquals(rootOffset, dialog.codePreviewCaretOffsetForTest())
                assertEquals(rootOffset, dialog.selectedClassGutterOffsetForTest())
                assertEquals("Main class: GetUserResponse", dialog.selectedClassGutterTooltipForTest())

                // 独立类模式切换类：切到对应文件并定位到该文件的类声明
                dialog.setNestedModeForTest(NestedClassMode.SEPARATE_CLASS)
                dialog.selectClassForTest(1)
                val childFileText = dialog.codePreviewTextForTest()
                val childFileOffset = childFileText.indexOf("class AddressInfo") + "class ".length
                assertTrue(childFileText.startsWith("package com.example.response;"))
                assertEquals(childFileOffset, dialog.codePreviewCaretOffsetForTest())
                assertEquals(childFileOffset, dialog.selectedClassGutterOffsetForTest())
                assertEquals("Derived class: AddressInfo", dialog.selectedClassGutterTooltipForTest())

                dialog.selectClassForTest(0)
                val rootFileText = dialog.codePreviewTextForTest()
                val rootFileOffset = rootFileText.indexOf("class GetUserResponse") + "class ".length
                assertEquals(rootFileOffset, dialog.codePreviewCaretOffsetForTest())
                assertEquals(rootFileOffset, dialog.selectedClassGutterOffsetForTest())
                assertEquals("Main class: GetUserResponse", dialog.selectedClassGutterTooltipForTest())
            } finally {
                dialog.close(0)
            }
        }
    }

    fun testInnerClassModeRenamesNestedClassAndKeepsPackageModuleLocked() {
        ApplicationManager.getApplication().invokeAndWait {
            val dialog = newDialog(sampleJson)
            val currentModule = ModuleManager.getInstance(project).modules.first().name
            try {
                dialog.selectClassForTest(1)
                assertFalse(dialog.moduleFieldEnabledForTest())
                assertFalse(dialog.packageFieldEnabledForTest())
                assertFalse(dialog.nestedComboEnabledForTest())

                // 内部类模式下非主类不可修改模块与包
                dialog.setModuleForTest("other-module")
                assertEquals(currentModule, dialog.moduleNameForTest())
                assertEquals("com.example.response", dialog.packageTextForTest())

                // 重命名内部类：类声明与引用类型同步更新，仍为单文件
                dialog.setClassNameTextForTest("AddressDetail")
                val plan = dialog.plan
                assertNotNull(plan)
                val file = plan!!.outcome.files.single()
                assertEquals("GetUserResponse.java", file.fileName)
                assertTrue(file.content.contains("public static class AddressDetail {"))
                assertTrue(file.content.contains("private AddressDetail address;"))
                assertFalse(file.content.contains("AddressInfo"))
                assertEquals("AddressDetail", dialog.classNameTextForTest())
                assertEquals(
                    listOf("GetUserResponse", "AddressDetail"),
                    dialog.classSelectorItemsForTest()
                )
                assertEquals("AddressDetail", dialog.classSelectorSelectedNameForTest())
                assertEquals(1, dialog.selectedClassIdForTest())
                assertEquals("AddressDetail", plan.config.classOverrides[1]?.className)
                assertNull(plan.config.classOverrides[1]?.packageName)
                assertNull(plan.config.classOverrides[1]?.moduleName)

                // 与主类重名时校验阻止生成
                dialog.setClassNameTextForTest("GetUserResponse")
                assertNull(dialog.plan)
                assertTrue(dialog.validateInputsForTest()!!.startsWith("Class name "))
                assertTrue(
                    dialog.validateInputsForTest()!!.contains("conflicts with another generated class")
                )
                assertTrue(dialog.classNameErrorForTest().contains("conflicts with another generated class"))

                dialog.setClassNameTextForTest("AddressDetail")
                assertNotNull(dialog.plan)
            } finally {
                dialog.close(0)
            }
        }
    }

    fun testSeparateClassModeEditsPackageClassNameAndModuleForEachClass() {
        ApplicationManager.getApplication().invokeAndWait {
            val dialog = newDialog(sampleJson)
            val currentModule = ModuleManager.getInstance(project).modules.first().name
            try {
                dialog.setNestedModeForTest(NestedClassMode.SEPARATE_CLASS)
                assertEquals(0, dialog.selectedClassIdForTest())
                assertTrue(dialog.classSelectorVisibleForTest())
                assertEquals(listOf("GetUserResponse", "AddressInfo"), dialog.classSelectorItemsForTest())
                val initialPlan = dialog.plan
                assertNotNull(initialPlan)
                assertTrue(initialPlan!!.outcome.files.all { it.moduleName == currentModule })
                assertTrue(initialPlan.outcome.files.all { it.packageName == "com.example.response" })

                // 切换子类：默认展示主类的模块与包名，且所有选项可编辑
                dialog.selectClassForTest(1)
                assertEquals(1, dialog.selectedClassIdForTest())
                assertEquals("AddressInfo", dialog.classNameTextForTest())
                assertEquals(currentModule, dialog.moduleNameForTest())
                assertEquals(currentModule, dialog.moduleFieldTextForTest())
                assertEquals("com.example.response", dialog.packageTextForTest())
                assertTrue(dialog.moduleFieldEnabledForTest())
                assertTrue(dialog.packageFieldEnabledForTest())
                assertTrue(dialog.nestedComboEnabledForTest())
                assertTrue(dialog.classNameFieldEnabledForTest())
                assertEquals(1, dialog.classNameEllipsisCountForTest())
                assertTrue(dialog.codePreviewTextForTest().startsWith("package com.example.response;"))
                assertEquals("AddressInfo.java", codePreviewPsiFileName(dialog))

                // 修改子类包名：主类补 import，子类文件包名与预览同步
                dialog.setPackageTextForTest("com.example.model")
                val packagePlan = dialog.plan
                assertNotNull(packagePlan)
                val rootAfterPackage = packagePlan!!.outcome.files.first { it.className == "GetUserResponse" }
                assertTrue(rootAfterPackage.content.contains("import com.example.model.AddressInfo;"))
                assertTrue(rootAfterPackage.content.contains("private AddressInfo address;"))
                val childAfterPackage = packagePlan.outcome.files.first { it.className == "AddressInfo" }
                assertTrue(childAfterPackage.content.startsWith("package com.example.model;"))
                assertEquals("com.example.model", childAfterPackage.packageName)
                assertTrue(dialog.codePreviewTextForTest().startsWith("package com.example.model;"))

                // 重命名子类：子类文件名、主类引用与 import 同步更新
                dialog.setClassNameTextForTest("AddressDetail")
                val renamePlan = dialog.plan
                assertNotNull(renamePlan)
                val rootAfterRename = renamePlan!!.outcome.files.first { it.className == "GetUserResponse" }
                assertTrue(rootAfterRename.content.contains("import com.example.model.AddressDetail;"))
                assertTrue(rootAfterRename.content.contains("private AddressDetail address;"))
                val childAfterRename = renamePlan.outcome.files.first { it.className == "AddressDetail" }
                assertEquals("com.example.model", childAfterRename.packageName)
                assertEquals("AddressDetail.java", childAfterRename.fileName)
                assertEquals(
                    listOf("GetUserResponse", "AddressDetail"),
                    dialog.classSelectorItemsForTest()
                )
                assertEquals("AddressDetail", dialog.classSelectorSelectedNameForTest())
                assertEquals("AddressDetail.java", codePreviewPsiFileName(dialog))

                // 修改子类模块：包名清空并必填，填写后生成到各自模块
                dialog.setModuleForTest("other-module")
                assertEquals("other-module", dialog.moduleNameForTest())
                assertTrue(dialog.packageTextForTest().isEmpty())
                assertNull(dialog.plan)
                assertTrue(dialog.packageErrorForTest().contains("required for module"))
                dialog.setPackageTextForTest("com.other.response")
                val modulePlan = dialog.plan
                assertNotNull(modulePlan)
                val rootAfterModule = modulePlan!!.outcome.files.first { it.className == "GetUserResponse" }
                val childAfterModule = modulePlan.outcome.files.first { it.className == "AddressDetail" }
                assertEquals(currentModule, rootAfterModule.moduleName)
                assertEquals("other-module", childAfterModule.moduleName)
                assertEquals("com.other.response", childAfterModule.packageName)
                assertTrue(rootAfterModule.content.contains("import com.other.response.AddressDetail;"))

                // 重命名主类：主类文件名与头部下拉同步更新，子类独立配置保留
                dialog.selectClassForTest(0)
                assertEquals("GetUserResponse", dialog.classNameTextForTest())
                assertEquals(currentModule, dialog.moduleNameForTest())
                dialog.setClassNameTextForTest("NewResponse")
                val rootRenamePlan = dialog.plan
                assertNotNull(rootRenamePlan)
                val rootFile = rootRenamePlan!!.outcome.files.first { it.className == "NewResponse" }
                assertEquals("NewResponse.java", rootFile.fileName)
                assertTrue(rootFile.content.contains("public class NewResponse {"))
                assertEquals(listOf("NewResponse", "AddressDetail"), dialog.classSelectorItemsForTest())
                assertEquals("NewResponse", dialog.classSelectorSelectedNameForTest())
                assertEquals("NewResponse.java", codePreviewPsiFileName(dialog))
                val preservedChild = rootRenamePlan.outcome.files.first { it.className == "AddressDetail" }
                assertEquals("other-module", preservedChild.moduleName)
                assertEquals("com.other.response", preservedChild.packageName)
            } finally {
                dialog.close(0)
            }
        }
    }

    fun testSeparateClassModuleAndPackageAreIndependent() {
        ApplicationManager.getApplication().invokeAndWait {
            val dialog = newDialog(sampleJson)
            try {
                val currentModule = ModuleManager.getInstance(project).modules.first().name
                // 先在内部类模式修改主类模块与包名，再切到独立类模式
                dialog.selectClassForTest(0)
                dialog.setModuleForTest("other-module")
                assertTrue(dialog.packageTextForTest().isEmpty())
                dialog.setPackageTextForTest("com.root.response")
                dialog.setNestedModeForTest(NestedClassMode.SEPARATE_CLASS)

                // 独立类模式初始默认展示主类的模块与包名
                dialog.selectClassForTest(1)
                assertEquals("other-module", dialog.moduleNameForTest())
                assertEquals("com.root.response", dialog.packageTextForTest())

                // 修改主类包名不影响已快照的子类模块与包名
                dialog.selectClassForTest(0)
                dialog.setPackageTextForTest("com.main.response")
                val rootEditPlan = dialog.plan
                assertNotNull(rootEditPlan)
                val rootFile = rootEditPlan!!.outcome.files.first { it.className == "GetUserResponse" }
                val untouchedChild = rootEditPlan.outcome.files.first { it.className == "AddressInfo" }
                assertEquals("other-module", rootFile.moduleName)
                assertEquals("com.main.response", rootFile.packageName)
                assertEquals("other-module", untouchedChild.moduleName)
                assertEquals("com.root.response", untouchedChild.packageName)
                assertTrue(rootFile.content.contains("import com.root.response.AddressInfo;"))
                dialog.selectClassForTest(1)
                assertEquals("other-module", dialog.moduleNameForTest())
                assertEquals("com.root.response", dialog.packageTextForTest())

                // 修改子类模块与包名不影响主类
                dialog.setModuleForTest("child-module")
                assertTrue(dialog.packageTextForTest().isEmpty())
                dialog.setPackageTextForTest("com.child.response")
                val childEditPlan = dialog.plan
                assertNotNull(childEditPlan)
                val rootAfterChild = childEditPlan!!.outcome.files.first { it.className == "GetUserResponse" }
                val childAfterEdit = childEditPlan.outcome.files.first { it.className == "AddressInfo" }
                assertEquals("other-module", rootAfterChild.moduleName)
                assertEquals("com.main.response", rootAfterChild.packageName)
                assertEquals("child-module", childAfterEdit.moduleName)
                assertEquals("com.child.response", childAfterEdit.packageName)
                assertTrue(rootAfterChild.content.contains("import com.child.response.AddressInfo;"))
                dialog.selectClassForTest(0)
                assertEquals("other-module", dialog.moduleNameForTest())
                assertEquals("com.main.response", dialog.packageTextForTest())
                assertEquals(currentModule, ModuleManager.getInstance(project).modules.first().name)

                // 切回内部类模式：回到主类、恢复单文件，非主类不可编辑包名与模块并共享主类信息
                dialog.setNestedModeForTest(NestedClassMode.INNER_CLASS)
                assertEquals(0, dialog.selectedClassIdForTest())
                assertTrue(dialog.classSelectorVisibleForTest())
                assertEquals(listOf("GetUserResponse", "AddressInfo"), dialog.classSelectorItemsForTest())
                val innerPlan = dialog.plan
                assertNotNull(innerPlan)
                assertEquals(1, innerPlan!!.outcome.files.size)
                val innerFile = innerPlan.outcome.files.single()
                assertTrue(innerFile.content.startsWith("package com.main.response;"))
                assertEquals("other-module", innerFile.moduleName)
                assertEquals("GetUserResponse.java", codePreviewPsiFileName(dialog))
                dialog.selectClassForTest(1)
                assertFalse(dialog.moduleFieldEnabledForTest())
                assertFalse(dialog.packageFieldEnabledForTest())
                assertFalse(dialog.nestedComboEnabledForTest())
                assertEquals("other-module", dialog.moduleNameForTest())
                assertEquals("com.main.response", dialog.packageTextForTest())
            } finally {
                dialog.close(0)
            }
        }
    }

    fun testMergedClassesShareOneTypeInDialogPreview() {
        ApplicationManager.getApplication().invokeAndWait {
            val dialog = newDialog(
                """{"dict":{"url":"a"},"webdict":{"url":"b"}}"""
            )
            try {
                val plan = dialog.plan
                assertNotNull(plan)
                val content = plan!!.outcome.files.single().content
                assertFalse(content.contains("WebdictInfo"))
                assertTrue(content.contains("private DictInfo dict;"))
                assertTrue(content.contains("private DictInfo webdict;"))
                assertEquals(listOf("GetUserResponse", "DictInfo"), dialog.classSelectorItemsForTest())
                assertTrue(dialog.classSelectorVisibleForTest())

                dialog.setNestedModeForTest(NestedClassMode.SEPARATE_CLASS)
                val separatePlan = dialog.plan
                assertNotNull(separatePlan)
                assertEquals(
                    listOf("GetUserResponse.java", "DictInfo.java"),
                    separatePlan!!.outcome.files.map { it.fileName }
                )
                assertEquals(listOf("GetUserResponse", "DictInfo"), dialog.classSelectorItemsForTest())
            } finally {
                dialog.close(0)
            }
        }
    }

    fun testNonRootClassInheritanceIsPerClassAndSurvivesModeSwitch() {
        ApplicationManager.getApplication().invokeAndWait {
            val dialog = newDialog(sampleJson)
            try {
                // 主类先配置继承
                dialog.setInheritanceForTest("com.example.BaseEntity", listOf("java.io.Serializable"))
                assertEquals("com.example.BaseEntity", dialog.superClassNameForTest())

                // 切到非主类：初始无继承，有独立省略号，可单独配置父类与接口
                dialog.selectClassForTest(1)
                assertEquals(1, dialog.classNameEllipsisCountForTest())
                assertTrue(dialog.classNameEllipsisHasActionForTest())
                assertNull(dialog.superClassNameForTest())
                assertTrue(dialog.interfaceNamesForTest().isEmpty())
                assertEquals(
                    "Extend a class or implement interfaces",
                    dialog.classNameEllipsisTooltipForTest()
                )
                dialog.setInheritanceForTest(
                    "com.example.AddressBase",
                    listOf("java.io.Serializable", "com.example.Marker")
                )
                assertEquals("com.example.AddressBase", dialog.superClassNameForTest())
                assertEquals(
                    listOf("java.io.Serializable", "com.example.Marker"),
                    dialog.interfaceNamesForTest()
                )
                assertTrue(
                    dialog.classNameEllipsisTooltipForTest()!!.contains("com.example.AddressBase")
                )

                // 预览中只修改当前类的声明，主类声明保持原继承
                val innerPlan = dialog.plan
                assertNotNull(innerPlan)
                val innerContent = innerPlan!!.outcome.files.single().content
                assertTrue(
                    innerContent.contains(
                        "public class GetUserResponse extends BaseEntity implements Serializable {"
                    )
                )
                assertTrue(
                    innerContent.contains(
                        "public static class AddressInfo extends AddressBase implements Serializable, Marker {"
                    )
                )
                assertTrue(innerContent.contains("import com.example.AddressBase;"))
                assertTrue(innerContent.contains("import com.example.Marker;"))
                val childConfig = innerPlan.config.classOverrides[1]
                assertNotNull(childConfig)
                assertEquals("com.example.AddressBase", childConfig!!.superClassName)
                assertEquals(
                    listOf("java.io.Serializable", "com.example.Marker"),
                    childConfig.interfaceNames
                )

                // 切回主类：主类继承不变且工具提示展示自己的配置
                dialog.selectClassForTest(0)
                assertEquals("com.example.BaseEntity", dialog.superClassNameForTest())
                assertEquals(listOf("java.io.Serializable"), dialog.interfaceNamesForTest())
                assertTrue(dialog.classNameEllipsisTooltipForTest()!!.contains("com.example.BaseEntity"))
                assertFalse(dialog.classNameEllipsisTooltipForTest()!!.contains("AddressBase"))

                // 独立类模式：非主类继承保留并写入独立文件
                dialog.setNestedModeForTest(NestedClassMode.SEPARATE_CLASS)
                assertEquals(0, dialog.selectedClassIdForTest())
                dialog.selectClassForTest(1)
                assertEquals("com.example.AddressBase", dialog.superClassNameForTest())
                assertEquals(
                    listOf("java.io.Serializable", "com.example.Marker"),
                    dialog.interfaceNamesForTest()
                )
                val separatePlan = dialog.plan
                assertNotNull(separatePlan)
                val childFile = separatePlan!!.outcome.files.first { it.className == "AddressInfo" }
                assertTrue(
                    childFile.content.contains(
                        "public class AddressInfo extends AddressBase implements Serializable, Marker {"
                    )
                )
                assertTrue(childFile.content.contains("import com.example.AddressBase;"))
                assertTrue(childFile.content.contains("import com.example.Marker;"))
                val rootFile = separatePlan.outcome.files.first { it.className == "GetUserResponse" }
                assertTrue(
                    rootFile.content.contains(
                        "public class GetUserResponse extends BaseEntity implements Serializable {"
                    )
                )

                // 切回内部类模式：非主类继承仍然保留
                dialog.setNestedModeForTest(NestedClassMode.INNER_CLASS)
                dialog.selectClassForTest(1)
                assertEquals("com.example.AddressBase", dialog.superClassNameForTest())
                assertEquals(
                    listOf("java.io.Serializable", "com.example.Marker"),
                    dialog.interfaceNamesForTest()
                )
                val innerAgain = dialog.plan!!.outcome.files.single().content
                assertTrue(
                    innerAgain.contains(
                        "public static class AddressInfo extends AddressBase implements Serializable, Marker {"
                    )
                )

                // 非主类继承名与当前类名冲突时校验失败
                dialog.setInheritanceForTest("com.other.AddressInfo", emptyList())
                assertNull(dialog.plan)
                assertTrue(
                    dialog.validateInputsForTest()!!.contains(
                        "conflicts with the superclass or interface names"
                    )
                )
            } finally {
                dialog.close(0)
            }
        }
    }

    fun testSerializationChipOutlineIsPaintedFullyOnAllSides() {
        ApplicationManager.getApplication().invokeAndWait {
            val dropdown = createChipOutlineTestDropdown()
            val chip = dropdown.chipComponentForTest(0)
            assertNotNull(chip)
            val size = chip!!.preferredSize
            chip.setSize(size.width, size.height)
            val image = BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_ARGB)
            val graphics = image.createGraphics()
            try {
                chip.paint(graphics)
            } finally {
                graphics.dispose()
            }

            // 上下直边与左右圆弧切点都应保持完整且左右/上下对称，不能被边界裁掉描边
            val midX = size.width / 2
            val midY = size.height / 2
            val top = image.getRGB(midX, 0)
            val bottom = image.getRGB(midX, size.height - 1)
            val left = image.getRGB(0, midY)
            val right = image.getRGB(size.width - 1, midY)
            assertEquals("top outline must be opaque", 0xFF shl 24, top and -0x1000000)
            assertEquals("top outline should match bottom", bottom, top)
            assertEquals("left outline should match right", right, left)
            val interior = image.getRGB(JBUI.scale(4), midY)
            assertTrue("left outline should differ from interior fill", left != interior)
        }
    }

    fun testDropdownOptionRowsShowHoverEffect() {
        ApplicationManager.getApplication().invokeAndWait {
            val dropdown = createHoverTestDropdown()
            val row = dropdown.optionRowForTest(0)
            assertNotNull(row)
            assertFalse(dropdown.optionRowHoveredForTest(row!!))

            row.dispatchEvent(
                MouseEvent(row, MouseEvent.MOUSE_ENTERED, System.currentTimeMillis(), 0, 4, 4, 0, false)
            )
            assertTrue(dropdown.optionRowHoveredForTest(row))

            row.dispatchEvent(
                MouseEvent(row, MouseEvent.MOUSE_EXITED, System.currentTimeMillis(), 0, -1, 4, 0, false)
            )
            assertFalse(dropdown.optionRowHoveredForTest(row))
            assertNull(dropdown.optionRowForTest(2))
        }
    }

    fun testMainAndPreviewSplittersAreAdjustable() {
        ApplicationManager.getApplication().invokeAndWait {
            val dialog = newDialog(sampleJson)
            try {
                val main = dialog.mainSplitterForTest()
                // 左侧类信息与右侧预览之间为水平可拖拽分栏
                assertFalse(main.isVertical)
                assertNotNull(main.firstComponent)
                assertNotNull(main.divider)
                val preview = dialog.previewSplitterForTest()
                assertSame(preview, main.secondComponent)
                assertTrue(preview.isVertical)
                assertNotNull(preview.firstComponent)
                assertNotNull(preview.secondComponent)
                assertNotNull(preview.divider)
                // 分隔比例支持手动调整
                main.proportion = 0.5f
                assertEquals(0.5f, main.proportion, 0.001f)
                preview.proportion = 0.6f
                assertEquals(0.6f, preview.proportion, 0.001f)
            } finally {
                dialog.close(0)
            }
        }
    }

    fun testGenericWrapperModeBuildsWrapperClassAndReturnHint() {
        val envelopeJson =
            """{"code":0,"message":"ok","data":{"category":"Video","dataSource":{"mode":"DUCKDB"}}}"""
        ApplicationManager.getApplication().invokeAndWait {
            val dialog = newDialog(envelopeJson)
            try {
                assertEquals("Array results are returned as List<GetUserResponse>.", dialog.replaceHintTextForTest())

                dialog.setNestedModeForTest(NestedClassMode.GENERIC_WRAPPER)
                val plan = dialog.plan
                assertNotNull(plan)
                assertEquals(NestedClassMode.GENERIC_WRAPPER, plan!!.config.nestedMode)
                assertEquals("BaseResult", plan.config.wrapperClassName)
                assertEquals(
                    listOf("GetUserResponse.java", "BaseResult.java", "DataSourceInfo.java"),
                    plan.outcome.files.map { it.fileName }
                )
                assertTrue(plan.outcome.files[1].content.contains("public class BaseResult<T> {"))
                assertTrue(plan.outcome.files[1].content.contains("private T data;"))
                assertEquals("BaseResult<GetUserResponse>", plan.outcome.returnTypeDisplay())

                // 类选择下拉框把包装类标为 Wrapper，泛型模式下每个类都可单独编辑
                assertTrue(dialog.classSelectorVisibleForTest())
                assertEquals(
                    listOf("GetUserResponse", "BaseResult", "DataSourceInfo"),
                    dialog.classSelectorItemsForTest()
                )
                assertEquals(listOf("Main", "Wrapper", "Derived"), dialog.classSelectorItemTagsForTest())
                assertTrue(dialog.nestedModeTooltipForTest().contains("BaseResult<T>"))
                assertEquals(
                    "Return type will be BaseResult<GetUserResponse> (\"data\" becomes the type argument).",
                    dialog.replaceHintTextForTest()
                )

                // 包装类改名走逐类覆盖，返回值提示与生成配置同步
                dialog.selectClassForTest(1)
                assertEquals(1, dialog.selectedClassIdForTest())
                assertTrue(dialog.packageFieldEnabledForTest())
                dialog.setClassNameTextForTest("ApiResponse")
                val renamed = dialog.plan
                assertNotNull(renamed)
                assertEquals("ApiResponse", renamed!!.config.wrapperClassName)
                assertEquals("ApiResponse<GetUserResponse>", renamed.outcome.returnTypeDisplay())
                assertEquals(
                    "Return type will be ApiResponse<GetUserResponse> (\"data\" becomes the type argument).",
                    dialog.replaceHintTextForTest()
                )

                // 回到内部类模式：提示恢复默认文案
                dialog.selectClassForTest(0)
                dialog.setNestedModeForTest(NestedClassMode.INNER_CLASS)
                assertEquals("Array results are returned as List<GetUserResponse>.", dialog.replaceHintTextForTest())
                assertTrue(dialog.classSelectorItemsForTest().contains("DataInfo"))
            } finally {
                dialog.close(0)
            }
        }
    }

    fun testGenericWrapperModeSwitchResetsNonRootClassIds() {
        val json = """{"id":1,"address":{"city":"Shanghai"},"items":[{"sku":"x"}]}"""
        ApplicationManager.getApplication().invokeAndWait {
            val dialog = newDialog(json)
            try {
                dialog.setNestedModeForTest(NestedClassMode.SEPARATE_CLASS)
                dialog.selectClassForTest(1)
                dialog.setClassNameTextForTest("AddressDetail")
                assertEquals(
                    listOf("GetUserResponse", "AddressDetail", "Item"),
                    dialog.classSelectorItemsForTest()
                )

                // 进入泛型模式：id 1 换成包装类，旧的子类重命名不能错配到它
                dialog.setNestedModeForTest(NestedClassMode.GENERIC_WRAPPER)
                assertEquals(0, dialog.selectedClassIdForTest())
                assertEquals(
                    listOf("GetUserResponse", "BaseResult", "Item"),
                    dialog.classSelectorItemsForTest()
                )
                assertEquals(listOf("Main", "Wrapper", "Derived"), dialog.classSelectorItemTagsForTest())
                val genericPlan = dialog.plan
                assertNotNull(genericPlan)
                assertEquals("BaseResult<GetUserResponse>", genericPlan!!.outcome.returnTypeDisplay())
                // 旧的 AddressDetail 重命名不会跟着 id 1 漂移到包装类上
                assertNull(genericPlan.config.classOverrides[1]?.className)

                // 退出泛型模式：主类换回完整信封结构，类名回到默认分配
                dialog.setNestedModeForTest(NestedClassMode.SEPARATE_CLASS)
                assertEquals(
                    listOf("GetUserResponse", "AddressInfo", "Item"),
                    dialog.classSelectorItemsForTest()
                )
                assertNull(dialog.plan!!.outcome.genericReturnType)
            } finally {
                dialog.close(0)
            }
        }
    }

    fun testGenericWrapperModeWithoutObjectFieldBlocksGeneration() {
        ApplicationManager.getApplication().invokeAndWait {
            val dialog = newDialog("""{"code":0,"message":"ok"}""")
            try {
                assertNotNull(dialog.plan)
                dialog.setNestedModeForTest(NestedClassMode.GENERIC_WRAPPER)
                // 没有对象字段可泛型化：预览提示原因并阻止生成
                assertNull(dialog.plan)
                assertTrue(
                    dialog.codePreviewTextForTest()
                        .startsWith("// Generic wrapper mode needs an object field")
                )

                // 切回其他模式后恢复生成
                dialog.setNestedModeForTest(NestedClassMode.SEPARATE_CLASS)
                assertNotNull(dialog.plan)
                assertNull(dialog.plan!!.outcome.genericReturnType)
            } finally {
                dialog.close(0)
            }
        }
    }

    private fun createChipOutlineTestDropdown(): MultiSelectDropdown<SerializationFramework> =
        MultiSelectDropdown(
            availableItems = listOf(SerializationFramework.FASTJSON2),
            initialSelection = setOf(SerializationFramework.FASTJSON2),
            optionText = { it.displayName },
            optionIcon = { EntityFrameworkIcons.iconFor(it) }
        )

    private fun createHoverTestDropdown(): MultiSelectDropdown<LombokAnnotation> =
        MultiSelectDropdown(
            availableItems = listOf(LombokAnnotation.DATA, LombokAnnotation.GETTER),
            optionText = { it.displayName }
        )

    private fun newDialog(json: String, format: DebugDataFormat = DebugDataFormat.JSON): EntityGenerateDialog {
        // 数据树统一按 JSON 解析；format 决定数据预览的展示格式，与弹窗实际调用一致
        val root: JsonElement = EntityDataParser.parse(json, DebugDataFormat.JSON)!!
        val module = ModuleManager.getInstance(project).modules.first()
        val context = EntityGenerationContext(
            project = project,
            module = module,
            target = DebugTarget(
                moduleName = module.name,
                className = "com.example.UserApi",
                methodName = "getUser",
                parameters = emptyList(),
                signature = "getUser()"
            ),
            sourceRoot = myFixture.tempDirFixture.findOrCreateDir("src"),
            interfacePackage = "com.example",
            defaultPackageName = "com.example.response",
            defaultClassName = "GetUserResponse",
            canReplaceReturnType = true,
            sourceDescription = "com.example.UserApi#getUser (${EntityDataParser.displayName(format)})",
            dataFormat = format
        )
        return EntityGenerateDialog(project, context, root)
    }

    private fun collectLabels(component: Component): List<JLabel> {
        val labels = ArrayList<JLabel>()
        fun visit(current: Component) {
            if (current is JLabel) {
                labels.add(current)
            }
            if (current is Container) {
                current.components.forEach { visit(it) }
            }
        }
        visit(component)
        return labels
    }

    private fun foldRegions(editor: Editor): List<FoldRegion> =
        ApplicationManager.getApplication().runReadAction(
            Computable { editor.foldingModel.allFoldRegions.toList() }
        )
}
