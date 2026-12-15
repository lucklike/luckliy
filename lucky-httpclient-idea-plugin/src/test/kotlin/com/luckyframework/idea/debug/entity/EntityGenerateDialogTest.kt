package com.luckyframework.idea.debug.entity

import com.google.gson.JsonElement
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.FoldRegion
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.util.Computable
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.luckyframework.idea.debug.invoke.DebugTarget
import com.luckyframework.idea.debug.ui.DebugDataFormat

/**
 * 实体生成弹窗交互：
 *
 * - 数据预览只读，使用声明格式的编辑器，带折叠区，可折叠/展开与格式化；
 * - 代码预览可编辑，使用 Java PSI 文档，折叠区随文本重建，可格式化；
 * - 编辑内容进入生成计划，切换命名规范或选项时重新生成并丢弃旧编辑；
 * - Lombok 与序列化框架下拉驱动生成配置，字段名与 key 不一致时标注序列化注解；
 * - 独立文件模式下可在多文件间切换预览，各文件的编辑分别合并进计划。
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

    private fun foldRegions(editor: Editor): List<FoldRegion> =
        ApplicationManager.getApplication().runReadAction(
            Computable { editor.foldingModel.allFoldRegions.toList() }
        )
}
