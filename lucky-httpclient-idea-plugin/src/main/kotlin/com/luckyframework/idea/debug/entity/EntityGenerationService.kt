package com.luckyframework.idea.debug.entity

import com.google.gson.JsonElement
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiTypes
import com.intellij.psi.codeStyle.JavaCodeStyleManager
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.util.concurrency.AppExecutorUtil
import com.luckyframework.idea.debug.invoke.DebugMethodLocator
import com.luckyframework.idea.debug.invoke.DebugTarget
import com.luckyframework.idea.debug.ui.DebugDataFormat

/** 弹窗与写文件阶段共享的上下文：接口位置、默认包名/类名与数据格式。 */
internal data class EntityGenerationContext(
    val project: Project,
    val module: Module,
    val target: DebugTarget,
    /** 当前接口所在模块的源码根目录（如 `src/main/java`）。 */
    val sourceRoot: VirtualFile,
    val interfacePackage: String,
    val defaultPackageName: String,
    val defaultClassName: String,
    /** 当前方法能否直接替换返回值（声明在当前 Java 接口中且不是 void）。 */
    val canReplaceReturnType: Boolean,
    /** 写进生成类 Javadoc 的来源说明。 */
    val sourceDescription: String,
    val dataFormat: DebugDataFormat
)

/** 用户在弹窗中确认的生成计划。 */
internal data class EntityGenerationPlan(
    val config: EntityGenerationConfig,
    val outcome: EntityGenerationOutcome,
    val replaceReturnType: Boolean,
    val overwriteExisting: Boolean
)

/**
 * 实体类生成的入口与落盘实现。
 *
 * [openDialog] 在后台读操作中解析接口 PSI 与源码根目录，再在 EDT 打开配置弹窗；
 * [applyPlan] 在写命令中创建包目录、写入/覆盖 Java 文件，并按需要替换接口方法返回值；
 * 完成后打开主实体类文件并发出气泡通知。
 */
internal object EntityGenerationService {

    private const val TITLE = "Generate Entity Class"
    private const val NOTIFICATION_GROUP_ID = "Lucky.HttpClient.Notifications"

    /** 后台读操作解析出的接口位置信息。 */
    private data class InterfaceLookup(
        val error: String? = null,
        val interfacePackage: String = "",
        val canReplaceReturnType: Boolean = false,
        val sourceRoot: VirtualFile? = null
    )

    /**
     * 弹出生成配置弹窗，用户确认后写入文件并按选择替换方法返回值。
     *
     * [dataText] 是当前 Result 正文（或 JSON 数据模型），[dataFormat] 是它的首选格式；
     * 解析失败时会依次尝试其他结构化格式，兼容格式转换后的正文。
     */
    fun openDialog(
        project: Project,
        module: Module?,
        target: DebugTarget,
        dataText: String,
        dataFormat: DebugDataFormat
    ) {
        if (project.isDisposed) {
            return
        }
        val (root, anyParsed) = resolveRoot(dataText, dataFormat)
        if (root == null) {
            val message = if (anyParsed) {
                "Only object data or arrays of objects can generate entity classes."
            } else {
                "Cannot parse the current ${EntityDataParser.displayName(dataFormat)} result. " +
                    "Only JSON, XML, YAML or Properties object data can generate entity classes."
            }
            Messages.showWarningDialog(project, message, TITLE)
            return
        }
        val resolvedModule = module?.takeIf { !it.isDisposed }
            ?: ModuleManager.getInstance(project).findModuleByName(target.moduleName)
        if (resolvedModule == null) {
            Messages.showWarningDialog(
                project,
                "Cannot find the module of the current interface (${target.moduleName}).",
                TITLE
            )
            return
        }
        ReadAction.nonBlocking<InterfaceLookup> {
            lookupInterface(project, resolvedModule, target)
        }.finishOnUiThread(ModalityState.nonModal()) { lookup ->
            if (project.isDisposed) {
                return@finishOnUiThread
            }
            val error = lookup.error
            val sourceRoot = lookup.sourceRoot
            if (error != null || sourceRoot == null) {
                Messages.showWarningDialog(
                    project,
                    error ?: "Cannot locate the source root of the current interface.",
                    TITLE
                )
                return@finishOnUiThread
            }
            val context = EntityGenerationContext(
                project = project,
                module = resolvedModule,
                target = target,
                sourceRoot = sourceRoot,
                interfacePackage = lookup.interfacePackage,
                defaultPackageName = EntityJavaNames.defaultPackageName(lookup.interfacePackage),
                defaultClassName = EntityJavaNames.defaultClassName(target.methodName),
                canReplaceReturnType = lookup.canReplaceReturnType,
                sourceDescription = "${target.className}#${target.methodName} " +
                    "(${EntityDataParser.displayName(dataFormat)})",
                dataFormat = dataFormat
            )
            val dialog = EntityGenerateDialog(project, context, root)
            if (dialog.showAndGet()) {
                val plan = dialog.plan ?: return@finishOnUiThread
                applyPlan(context, plan)
            }
        }.submit(AppExecutorUtil.getAppExecutorService())
    }

    /**
     * 解析生成目标模块的源码根目录。
     *
     * 当前模块直接复用接口定位出的源码根目录；其他模块优先取 `src/main/java`
     * 或 Java 源码根，无法确定时返回 null。
     */
    fun resolveSourceRoot(context: EntityGenerationContext, moduleName: String): VirtualFile? {
        val name = moduleName.trim()
        if (name.isEmpty() || name == context.module.name) {
            return context.sourceRoot
        }
        val module = ModuleManager.getInstance(context.project).findModuleByName(name)
            ?: return null
        if (module.isDisposed) {
            return null
        }
        if (module == context.module) {
            return context.sourceRoot
        }
        return findModuleSourceRoot(module)
    }

    private fun findModuleSourceRoot(module: Module): VirtualFile? {
        val rootManager = ModuleRootManager.getInstance(module)
        val sourceRoots = rootManager.sourceRoots.filter { it.isDirectory }
        sourceRoots.firstOrNull { root ->
            val path = root.path.replace('\\', '/')
            path.endsWith("/src/main/java") || path == "src/main/java"
        }?.let { return it }
        sourceRoots.firstOrNull { it.path.replace('\\', '/').endsWith("/java") }?.let { return it }
        if (sourceRoots.isNotEmpty()) {
            return sourceRoots.first()
        }
        rootManager.contentRoots.forEach { root ->
            val candidate = root.findFileByRelativePath("src/main/java")
            if (candidate != null && candidate.isDirectory) {
                return candidate
            }
        }
        return rootManager.contentRoots.firstOrNull { it.isDirectory }
    }

    /** 目标位置已存在的文件（相对各自目标模块源码根目录的路径）。 */
    fun conflicts(
        context: EntityGenerationContext,
        files: List<GeneratedJavaFile>,
        moduleName: String = context.module.name
    ): List<String> {
        val defaultModule = moduleName.trim().ifEmpty { context.module.name }
        val roots = HashMap<String, VirtualFile?>()
        val conflicts = LinkedHashSet<String>()
        files.forEach { file ->
            val targetModule = file.moduleName.trim().ifEmpty { defaultModule }
            val sourceRoot = roots.getOrPut(targetModule) {
                resolveSourceRoot(context, targetModule)
            } ?: return@forEach
            val existing = sourceRoot.findFileByRelativePath(file.relativePath)
            if (existing != null && !existing.isDirectory) {
                conflicts.add(file.relativePath)
            }
        }
        return conflicts.toList()
    }

    /** 把确认后的生成计划写入磁盘，并按需替换接口方法的返回值类型。 */
    fun applyPlan(context: EntityGenerationContext, plan: EntityGenerationPlan) {
        val defaultModuleName = plan.config.moduleName.trim().ifEmpty { context.module.name }
        val moduleByFile = HashMap<GeneratedJavaFile, String>()
        plan.outcome.files.forEach { file ->
            moduleByFile[file] = file.moduleName.trim().ifEmpty { defaultModuleName }
        }
        val sourceRoots = HashMap<String, VirtualFile>()
        moduleByFile.values.toSet().forEach { targetModule ->
            val root = resolveSourceRoot(context, targetModule)
            if (root == null) {
                Messages.showWarningDialog(
                    context.project,
                    "Cannot locate the source root of the target module: $targetModule",
                    TITLE
                )
                return
            }
            sourceRoots[targetModule] = root
        }
        val existing = conflicts(context, plan.outcome.files, defaultModuleName)
        if (existing.isNotEmpty() && !plan.overwriteExisting) {
            Messages.showWarningDialog(
                context.project,
                "The following files already exist:\n${existing.joinToString("\n")}\n\n" +
                    "Check \"Overwrite existing files\" to continue.",
                TITLE
            )
            return
        }
        var mainFile: VirtualFile? = null
        var failure: String? = null
        try {
            WriteCommandAction.runWriteCommandAction(context.project, "Generate Entity Classes", null, {
                val project = context.project
                val manager = PsiManager.getInstance(project)
                val rootDirectories = HashMap<String, PsiDirectory>()
                sourceRoots.forEach { (targetModule, sourceRoot) ->
                    rootDirectories[targetModule] = manager.findDirectory(sourceRoot)
                        ?: throw EntityGenerationException(
                            "Cannot find source root directory: ${sourceRoot.path}"
                        )
                }
                val packageDirectories = HashMap<String, PsiDirectory>()
                val docManager = PsiDocumentManager.getInstance(project)
                for (file in plan.outcome.files) {
                    val targetModule = moduleByFile.getValue(file)
                    val rootDirectory = rootDirectories.getValue(targetModule)
                    val cacheKey = "$targetModule|${file.packageName}"
                    val packageDirectory = packageDirectories.getOrPut(cacheKey) {
                        ensurePackageDirectory(rootDirectory, file.packageName)
                    }
                    val psiFile = writeJavaFile(
                        project,
                        packageDirectory,
                        file,
                        plan.overwriteExisting,
                        docManager
                    )
                    if (mainFile == null && file.className == plan.outcome.rootClassName) {
                        mainFile = psiFile.virtualFile
                    }
                }
                if (plan.replaceReturnType) {
                    replaceReturnType(context, plan)
                }
            })
        } catch (e: EntityGenerationException) {
            failure = e.message ?: "Cannot generate entity classes."
        } catch (e: Throwable) {
            failure = e.message ?: e.javaClass.name
        }
        if (failure != null) {
            Messages.showErrorDialog(
                context.project,
                "Failed to generate entity classes: $failure\n" +
                    "Some files may already have been written; check the target directory.",
                TITLE
            )
            return
        }
        val mainEntityFile = mainFile ?: plan.outcome.files
            .firstOrNull { it.className == plan.outcome.rootClassName }
            ?.let { rootFile ->
                val targetModule = moduleByFile[rootFile] ?: defaultModuleName
                sourceRoots[targetModule]?.findFileByRelativePath(rootFile.relativePath)
            }
        if (mainEntityFile != null && !context.project.isDisposed) {
            FileEditorManager.getInstance(context.project).openFile(mainEntityFile, true)
        }
        notifyGenerated(context, plan)
    }

    // ===== 数据解析 =====

    /**
     * 依次尝试首选格式与其他结构化格式，返回第一个能作为实体根的数据；
     * 第二个返回值表示是否有任意格式成功解析（用于区分「无法解析」与「结构不支持」）。
     */
    private fun resolveRoot(text: String, preferred: DebugDataFormat): Pair<JsonElement?, Boolean> {
        val order = listOf(preferred) + DebugDataFormat.values().filter { it != preferred }
        var anyParsed = false
        for (candidate in order) {
            val root = EntityDataParser.parse(text, candidate) ?: continue
            anyParsed = true
            if (EntityCodeGenerator.supportsRoot(root)) {
                return root to true
            }
        }
        return null to anyParsed
    }

    // ===== 接口定位 =====

    /** 后台读操作：解析接口类、所在包、方法是否可替换返回值以及源码根目录。 */
    private fun lookupInterface(project: Project, module: Module, target: DebugTarget): InterfaceLookup {
        val psiClass = JavaPsiFacade.getInstance(project)
            .findClass(target.className, GlobalSearchScope.allScope(project))
            ?: return InterfaceLookup(error = "Cannot find interface class: ${target.className}")
        val javaFile = psiClass.containingFile as? PsiJavaFile
        val interfaceFile = javaFile?.virtualFile
        if (javaFile == null || interfaceFile == null) {
            return InterfaceLookup(
                error = "The current interface is not an editable Java source file."
            )
        }
        val interfacePackage = javaFile.packageName
        val method = DebugMethodLocator.find(psiClass, target.methodName, target.displayParameterTypes)
            ?: DebugMethodLocator.find(psiClass, target.methodName, target.parameterTypes)
        val canReplace = isReplaceableMethod(psiClass, method)
        val sourceRoot = findSourceRoot(project, module, interfaceFile, interfacePackage)
            ?: return InterfaceLookup(
                error = "Cannot locate the source root directory of the current interface.",
                interfacePackage = interfacePackage
            )
        return InterfaceLookup(
            interfacePackage = interfacePackage,
            canReplaceReturnType = canReplace,
            sourceRoot = sourceRoot
        )
    }

    /** 只有直接声明在当前 Java 接口中、且返回类型不是 void 的方法才替换返回值。 */
    private fun isReplaceableMethod(psiClass: PsiClass, method: PsiMethod?): Boolean {
        if (method == null || !method.isValid || method.isConstructor) {
            return false
        }
        if (method.containingClass != psiClass) {
            return false
        }
        if (method.containingFile !is PsiJavaFile) {
            return false
        }
        val returnType = method.returnType
        return method.returnTypeElement != null &&
            returnType != null &&
            returnType != PsiTypes.voidType()
    }

    /**
     * 按接口文件路径反推源码根目录：去掉包路径与文件名后的相对目录即源码根。
     *
     * 不查询 `ProjectFileIndex`（EDT/后台读操作下可能触发慢操作）；先扫描目标模块，
     * 再扫描项目内其他模块，最后退回目标模块的 `src/main/java`。
     */
    private fun findSourceRoot(
        project: Project,
        module: Module,
        interfaceFile: VirtualFile,
        packageName: String
    ): VirtualFile? {
        val packagePath = packageName.replace('.', '/')
        val expectedTail = if (packagePath.isEmpty()) {
            interfaceFile.name
        } else {
            "$packagePath/${interfaceFile.name}"
        }
        val roots = ArrayList<VirtualFile>()
        ModuleRootManager.getInstance(module).contentRoots.forEach { roots.add(it) }
        ModuleManager.getInstance(project).modules.forEach { other ->
            if (other == module) {
                return@forEach
            }
            ModuleRootManager.getInstance(other).contentRoots.forEach { roots.add(it) }
        }
        val filePath = interfaceFile.path
        for (root in roots) {
            if (!root.isDirectory) {
                continue
            }
            val rootPath = root.path
            if (!filePath.startsWith("$rootPath/")) {
                continue
            }
            val relative = filePath.substring(rootPath.length + 1)
            if (relative == expectedTail) {
                return root
            }
            val tail = "/$expectedTail"
            if (!relative.endsWith(tail)) {
                continue
            }
            val sourceRootRelative = relative.removeSuffix(tail)
            if (sourceRootRelative.isEmpty()) {
                return root
            }
            val candidate = root.findFileByRelativePath(sourceRootRelative)
            if (candidate != null && candidate.isDirectory) {
                return candidate
            }
        }
        val moduleRoots = ModuleRootManager.getInstance(module).contentRoots
        for (root in moduleRoots) {
            if (!root.isDirectory) {
                continue
            }
            val javaRoot = root.findFileByRelativePath("src/main/java")
            if (javaRoot != null && javaRoot.isDirectory) {
                return javaRoot
            }
        }
        return moduleRoots.firstOrNull { it.isDirectory }
    }

    // ===== 写文件与替换返回值 =====

    /** 逐级创建包目录；包名为空时直接写到源码根目录。 */
    private fun ensurePackageDirectory(rootDirectory: PsiDirectory, packageName: String): PsiDirectory {
        var directory = rootDirectory
        if (packageName.isBlank()) {
            return directory
        }
        packageName.split('.').forEach { segment ->
            if (segment.isEmpty()) {
                return@forEach
            }
            directory = directory.findSubdirectory(segment) ?: directory.createSubdirectory(segment)
        }
        return directory
    }

    /**
     * 写入单个 Java 文件。
     *
     * 目标文件已存在且允许覆盖时优先更新其文档，保留已打开的编辑器与撤销历史；
     * 否则删除后重新创建，保证新文件获得正确的 Java 文件类型与 PSI 结构。
     */
    private fun writeJavaFile(
        project: Project,
        directory: PsiDirectory,
        file: GeneratedJavaFile,
        overwrite: Boolean,
        docManager: PsiDocumentManager
    ): PsiFile {
        val existing = directory.findFile(file.fileName)
        if (existing != null) {
            if (!overwrite) {
                throw EntityGenerationException("Target file already exists: ${file.relativePath}")
            }
            if (existing is PsiJavaFile) {
                val document = docManager.getDocument(existing)
                if (document != null) {
                    document.setText(file.content)
                    docManager.commitDocument(document)
                    return existing
                }
            }
            try {
                existing.delete()
            } catch (e: Exception) {
                throw EntityGenerationException(
                    "Cannot overwrite existing file: ${file.relativePath}: " +
                        (e.message ?: e.javaClass.simpleName)
                )
            }
        }
        val created = try {
            directory.createFile(file.fileName)
        } catch (e: Exception) {
            throw EntityGenerationException(
                "Cannot create file ${file.relativePath}: ${e.message ?: e.javaClass.simpleName}"
            )
        }
        val document = docManager.getDocument(created)
            ?: throw EntityGenerationException("Cannot write file: ${file.relativePath}")
        document.setText(file.content)
        docManager.commitDocument(document)
        return created
    }

    /**
     * 将接口方法的返回值类型替换为生成的实体类。
     *
     * 根为数组时套一层 `List`；泛型包装模式下替换为 `BaseResult<数据类>`。
     */
    private fun replaceReturnType(context: EntityGenerationContext, plan: EntityGenerationPlan) {
        val project = context.project
        val target = context.target
        val psiClass = JavaPsiFacade.getInstance(project)
            .findClass(target.className, GlobalSearchScope.allScope(project))
            ?: throw EntityGenerationException("Cannot find the interface class to replace its return type.")
        val method = DebugMethodLocator.find(psiClass, target.methodName, target.displayParameterTypes)
            ?: DebugMethodLocator.find(psiClass, target.methodName, target.parameterTypes)
            ?: throw EntityGenerationException("Cannot find the interface method to replace its return type.")
        val returnTypeElement = method.returnTypeElement
            ?: throw EntityGenerationException("The current method has no return type to replace.")
        val elementFactory = JavaPsiFacade.getElementFactory(project)
        val outcome = plan.outcome
        val typeText = outcome.genericReturnType?.let { generic ->
            val wrapped = "${generic.wrapperQualifiedName}<${generic.argumentText}>"
            if (outcome.rootIsArray) "java.util.List<$wrapped>" else wrapped
        } ?: if (outcome.rootIsArray) {
            "java.util.List<${plan.config.qualifiedName}>"
        } else {
            plan.config.qualifiedName
        }
        val newType = elementFactory.createTypeFromText(typeText, method)
        returnTypeElement.replace(elementFactory.createTypeElement(newType))
        // 自动缩短全限定名并补充 import；新类尚未进入索引时保留全限定名，仍可正常编译
        JavaCodeStyleManager.getInstance(project).shortenClassReferences(method)
    }

    /** 右下角气泡通知生成结果与返回值替换情况。 */
    private fun notifyGenerated(context: EntityGenerationContext, plan: EntityGenerationPlan) {
        val project = context.project
        if (project.isDisposed) {
            return
        }
        val files = plan.outcome.files
        val message = buildString {
            append("Generated ")
            append(files.size)
            append(if (files.size == 1) " file" else " files")
            if (plan.config.packageName.isNotBlank()) {
                append(" in package ").append(plan.config.packageName)
            }
            append('.')
            if (plan.replaceReturnType) {
                append(" Return type replaced with ")
                append(plan.outcome.returnTypeDisplay())
                append('.')
            }
        }
        runCatching {
            NotificationGroupManager.getInstance()
                .getNotificationGroup(NOTIFICATION_GROUP_ID)
                .createNotification("Entity Class Generated", message, NotificationType.INFORMATION)
                .notify(project)
        }
    }
}
