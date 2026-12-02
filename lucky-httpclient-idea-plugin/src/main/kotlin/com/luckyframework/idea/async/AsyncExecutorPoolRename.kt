package com.luckyframework.idea.async

import com.intellij.navigation.ItemPresentation
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Condition
import com.intellij.pom.Navigatable
import com.intellij.psi.ElementManipulators
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiLiteralExpression
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.SmartPointerManager
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.psi.impl.FakePsiElement
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.SearchScope
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.refactoring.listeners.RefactoringElementListener
import com.intellij.refactoring.rename.RenameDialog
import com.intellij.refactoring.rename.RenameHandler
import com.intellij.refactoring.rename.RenamePsiElementProcessor
import com.intellij.refactoring.rename.Renamer
import com.intellij.refactoring.rename.RenamerFactory
import com.intellij.usageView.UsageInfo
import com.intellij.util.IncorrectOperationException
import com.intellij.util.containers.MultiMap
import com.luckyframework.idea.spel.activation.LuckyHttpClientPresence
import com.luckyframework.idea.spel.environment.SpringPropertyDefinition
import javax.swing.Icon

/**
 * 备用池名的重命名声明。
 *
 * 池名没有独立的 PSI 元素：配置键、注解值、注册调用的参数分散在不同语言
 * 与文件中。这里把一次重命名包装成虚拟声明，[setName] 统一写回配置键与
 * 注册参数；注解引用由 [AsyncExecutorPoolReferenceSearcher] 收集后经
 * [AsyncExecutorPoolReference.handleElementRename] 写回。
 *
 * 配置定义用 VirtualFile + 偏移保存，不受 PSI 重建影响；注册位置用
 * SmartPointer 保存，注解先被改写时仍能定位到有效的参数元素。
 */
class AsyncExecutorPoolNameDeclaration(
    private val origin: PsiElement,
    val poolName: String,
    private val definitions: List<SpringPropertyDefinition>,
    registrations: List<PsiElement>
) : FakePsiElement(), PsiNamedElement, Navigatable {

    private val registrationPointers: List<SmartPsiElementPointer<PsiElement>> =
        registrations.mapNotNull { registration ->
            runCatching {
                SmartPointerManager.getInstance(origin.project).createSmartPsiElementPointer(registration)
            }.getOrNull()
        }

    override fun getParent(): PsiElement? = origin

    override fun isValid(): Boolean = origin.isValid

    override fun getName(): String = poolName

    override fun getText(): String = poolName

    override fun setName(name: String): PsiElement {
        val newName = name.trim()
        if (newName.isEmpty()) {
            throw IncorrectOperationException("备用线程池名不能为空")
        }
        if (!isValidPoolName(newName)) {
            throw IncorrectOperationException("备用线程池名不能包含 '.' 或空白字符")
        }
        if (newName != poolName) {
            renamePool(newName)
        }
        return this
    }

    /** 写回所有配置键与代码注册调用；注解引用由重命名流程单独处理。 */
    private fun renamePool(newName: String) {
        val project = origin.project
        ApplicationManager.getApplication().runWriteAction {
            // 配置文件可能还有未提交的编辑，先让 PSI 与文档对齐，键偏移才可靠
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            renameConfigKeys(project, newName)
            renameRegistrations(newName)
        }
    }

    private fun renameConfigKeys(project: Project, newName: String) {
        definitions.groupBy { it.file }.forEach { (virtualFile, group) ->
            val psiFile = PsiManager.getInstance(project).findFile(virtualFile) ?: return@forEach
            val document = PsiDocumentManager.getInstance(project).getDocument(psiFile) ?: return@forEach
            val text = psiFile.text
            if (text.isEmpty()) {
                return@forEach
            }
            // 同一池的多个子键会定位到同一行；从后往前替换避免偏移漂移
            val starts = group.mapNotNull { definition ->
                AsyncExecutorConfigLocator.poolNameOffset(text, poolName, definition.keyOffset)
            }.distinct().sortedDescending()
            if (starts.isEmpty()) {
                return@forEach
            }
            for (start in starts) {
                document.replaceString(start, start + poolName.length, newName)
            }
            PsiDocumentManager.getInstance(project).commitDocument(document)
        }
    }

    private fun renameRegistrations(newName: String) {
        for (pointer in registrationPointers) {
            val literal = pointer.element as? PsiLiteralExpression ?: continue
            if (!literal.isValid || literal.value == newName) {
                continue
            }
            ElementManipulators.handleContentChange(
                literal,
                ElementManipulators.getValueTextRange(literal),
                newName
            )
        }
    }

    override fun getProject(): Project = origin.project

    override fun getContainingFile(): PsiFile? = origin.containingFile

    override fun getTextOffset(): Int = origin.textRange.startOffset

    override fun getUseScope(): SearchScope = GlobalSearchScope.projectScope(origin.project)

    override fun canNavigate(): Boolean = origin.isValid

    override fun canNavigateToSource(): Boolean = origin.isValid

    override fun navigate(requestFocus: Boolean) {
        if (!origin.isValid) {
            return
        }
        val virtualFile = origin.containingFile?.virtualFile ?: return
        OpenFileDescriptor(origin.project, virtualFile, origin.textRange.startOffset)
            .navigate(requestFocus)
    }

    override fun getPresentation(): ItemPresentation = this

    override fun getPresentableText(): String = poolName

    override fun getLocationString(): String = "备用线程池"

    override fun getIcon(unused: Boolean): Icon? = null

    override fun toString(): String = "备用线程池 $poolName"
}

/**
 * 备用池名的重命名入口。
 *
 * 注解值、注册调用参数是池名的声明位置，Shift+F6 从这里发起；配置文件
 * 里的池名键由 [AsyncExecutorPoolRenamerFactory] 发起，两者都经本处理器
 * 在 [substituteElementToRename] 阶段替换成虚拟声明，从而把配置键、注解
 * 与注册调用一起改写。
 *
 * 新名字与已有池冲突时由平台中止并展示原因，避免两个池在运行期被合并。
 */
class AsyncExecutorPoolRenameProcessor : RenamePsiElementProcessor() {

    private val support = AsyncAnnotationSupport()

    override fun canProcessElement(element: PsiElement): Boolean = when {
        element is AsyncExecutorPoolNameDeclaration -> true
        element is PsiLiteralExpression -> poolTargetOf(element) != null
        else -> AsyncExecutorConfigLocator.poolAtElement(element) != null
    }

    override fun substituteElementToRename(element: PsiElement, editor: Editor?): PsiElement? {
        if (element is AsyncExecutorPoolNameDeclaration) {
            return element
        }
        val target = when (element) {
            is PsiLiteralExpression -> poolTargetOf(element)
            else -> AsyncExecutorConfigLocator.poolAtElement(element)?.let {
                PoolRenameTarget(it.name, it.pool)
            }
        } ?: return element
        return AsyncExecutorPoolNameDeclaration(
            origin = element,
            poolName = target.name,
            definitions = target.pool.definitions,
            registrations = target.pool.registrations
        )
    }

    override fun findExistingNameConflicts(
        element: PsiElement,
        newName: String,
        conflicts: MultiMap<PsiElement, String>
    ) {
        val declaration = element as? AsyncExecutorPoolNameDeclaration ?: return
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) {
            conflicts.putValue(element, "备用线程池名不能为空")
            return
        }
        if (!isValidPoolName(trimmed)) {
            conflicts.putValue(element, "备用线程池名不能包含 '.' 或空白字符")
            return
        }
        if (trimmed == declaration.poolName) {
            return
        }
        val pools = runCatching { AsyncExecutorPoolIndex.poolsOf(declaration) }.getOrNull().orEmpty()
        if (pools.any { it.name == trimmed }) {
            conflicts.putValue(element, "备用线程池 '$trimmed' 已存在")
        }
    }

    override fun findExistingNameConflicts(
        element: PsiElement,
        newName: String,
        conflicts: MultiMap<PsiElement, String>,
        allRenames: MutableMap<PsiElement, String>
    ) {
        findExistingNameConflicts(element, newName, conflicts)
    }

    override fun renameElement(
        element: PsiElement,
        newName: String,
        usages: Array<UsageInfo>,
        listener: RefactoringElementListener?
    ) {
        if (element is AsyncExecutorPoolNameDeclaration && !isValidPoolName(newName.trim())) {
            throw IncorrectOperationException("备用线程池名不能为空，也不能包含 '.' 或空白字符")
        }
        super.renameElement(element, newName, usages, listener)
    }

    /**
     * 字面量对应的池：注解属性按 [AsyncAnnotationSupport] 判定，注册调用
     * 参数按工厂方法判定；两者都要求插件在文件所在模块启用。
     */
    private fun poolTargetOf(literal: PsiLiteralExpression): PoolRenameTarget? {
        val project = literal.project
        if (DumbService.isDumb(project)) {
            return null
        }
        val name = support.poolNameOf(literal)
            ?: (literal.value as? String)
                ?.takeIf { AsyncExecutorPoolIndex.isRegistrationArgument(literal) }
            ?: return null
        if (!LuckyHttpClientPresence.getInstance(project).isEnabledFor(literal)) {
            return null
        }
        val pool = AsyncExecutorPoolIndex.poolsOf(literal).firstOrNull { it.name == name }
            ?: return null
        return PoolRenameTarget(name, pool)
    }

    private class PoolRenameTarget(val name: String, val pool: AsyncExecutorPool)
}

/** 池名会拼进配置键路径（`alternative.<name>.core-pool-size`），不能含分隔符。 */
internal fun isValidPoolName(name: String): Boolean =
    name.isNotEmpty() && name.none { it == '.' || it.isWhitespace() }

/**
 * 注解值与注册参数中的池名重命名动作。
 *
 * 这两处不是 `PsiNamedElement`，平台默认的重命名可用性判定为不可用；
 * 光标落在池名文本内时显式声明可用，实际流程交给 [RenameDialog] 与
 * [AsyncExecutorPoolRenameProcessor]。配置文件里的池名键由
 * [AsyncExecutorPoolRenamerFactory] 负责，这里不接管，避免两个入口
 * 同时可用时弹出选择框。
 */
class AsyncExecutorPoolRenameHandler : RenameHandler {

    private val support = AsyncAnnotationSupport()

    override fun isAvailableOnDataContext(dataContext: DataContext): Boolean =
        literalAt(dataContext) != null

    override fun invoke(
        project: Project,
        editor: Editor?,
        file: PsiFile?,
        dataContext: DataContext
    ) {
        val targetEditor = editor ?: dataContext.getData(CommonDataKeys.EDITOR) ?: return
        val targetFile = file ?: dataContext.getData(CommonDataKeys.PSI_FILE) ?: return
        val literal = literalAt(targetEditor, targetFile) ?: return
        showRenameDialog(project, literal, targetEditor)
    }

    override fun invoke(
        project: Project,
        elements: Array<out PsiElement>,
        dataContext: DataContext
    ) {
        val editor = dataContext.getData(CommonDataKeys.EDITOR) ?: return
        val file = dataContext.getData(CommonDataKeys.PSI_FILE) ?: return
        val literal = literalAt(editor, file) ?: return
        showRenameDialog(project, literal, editor)
    }

    /** 多个 handler 同时可用时菜单展示的标题；唯一 handler 时平台直接调用 [invoke]。 */
    override fun toString(): String = "重命名备用线程池"

    private fun literalAt(dataContext: DataContext): PsiLiteralExpression? {
        val editor = dataContext.getData(CommonDataKeys.EDITOR) ?: return null
        val file = dataContext.getData(CommonDataKeys.PSI_FILE) ?: return null
        return literalAt(editor, file)
    }

    private fun literalAt(editor: Editor, file: PsiFile): PsiLiteralExpression? {
        val element = file.findElementAt(editor.caretModel.offset) ?: return null
        val literal = PsiTreeUtil.getParentOfType(element, PsiLiteralExpression::class.java, false)
            ?: return null
        val name = support.poolNameOf(literal)
            ?: (literal.value as? String)
                ?.takeIf { AsyncExecutorPoolIndex.isRegistrationArgument(literal) }
            ?: return null
        // 光标必须落在池名文本内：引号或注解其它位置不接管
        val offset = editor.caretModel.offset - literal.textRange.startOffset
        return literal.takeIf { it.isValid && offset in 1..(1 + name.length) }
    }

    /**
     * 先把入口元素替换成虚拟声明再打开对话框。
     *
     * [RenameDialog] 只对传入的元素调用处理器，不会自己 substitute；直接
     * 传字面量时 [RenameDialog] 内部的 [com.intellij.refactoring.rename.RenameProcessor]
     * 会尝试对字面量本身重命名，导致无处理器可用而失败。
     */
    private fun showRenameDialog(project: Project, element: PsiElement, editor: Editor) {
        val declaration = AsyncExecutorPoolRenameProcessor()
            .substituteElementToRename(element, editor) ?: return
        RenameDialog(project, declaration, null, editor).show()
    }
}

/**
 * 配置文件池名键的重命名入口。
 *
 * 2024.1 起 Rename 动作的可用性由 [RenamerFactory] 汇聚：
 * [com.intellij.refactoring.actions.RenameElementAction] 只执行各工厂产出的
 * [Renamer]，不再直接查询 [RenameHandler]。普通 YAML 键不是
 * `PsiNamedElement`，YAML 插件的重命名处理器也只接受锚点，所以配置里的
 * 池名键没有任何 Renamer，菜单因此灰显。这里在光标位于池名文本或该池的
 * 属性行内时提供一个 Renamer，点击后与注解入口走同一个对话框与处理器。
 *
 * 注解值与注册参数由 [AsyncExecutorPoolRenameHandler] 负责；本工厂在 Java
 * 文件里不返回 Renamer，避免两个入口同时可用而弹出选择框。
 */
class AsyncExecutorPoolRenamerFactory : RenamerFactory {

    override fun createRenamers(dataContext: DataContext): Collection<Renamer> {
        val editor = dataContext.getData(CommonDataKeys.EDITOR) ?: return emptyList()
        val file = dataContext.getData(CommonDataKeys.PSI_FILE) ?: return emptyList()
        val hit = AsyncExecutorConfigLocator.poolAt(file, editor.caretModel.offset)
            ?: return emptyList()
        return listOf(AsyncExecutorPoolRenamer(editor, file, hit.startOffset))
    }
}

/** [AsyncExecutorPoolRenamerFactory] 的动作：打开与注解入口相同的重命名对话框。 */
private class AsyncExecutorPoolRenamer(
    private val editor: Editor,
    private val file: PsiFile,
    private val startOffset: Int
) : Renamer {

    override fun getPresentableText(): String = "重命名备用线程池"

    override fun performRename() {
        val element = file.findElementAt(startOffset) ?: return
        val declaration = AsyncExecutorPoolRenameProcessor()
            .substituteElementToRename(element, editor) ?: return
        RenameDialog(element.project, declaration, null, editor).show()
    }
}

/**
 * 池名位置显式 veto 平台默认的重命名入口。
 *
 * 注解值与注册参数不是 `PsiNamedElement`，YAML 普通键也不在 YAML 插件的
 * 处理器范围内，默认入口在这些位置本该不可用；个别编辑器上下文仍会把
 * 光标处元素填进 `PSI_ELEMENT`，使默认处理器与本插件的入口同时可用，
 * Rename 因此弹出两个动作的选择框。这里把池名位置屏蔽掉，保证动作直接
 * 进入本插件的重命名流程。
 */
class AsyncExecutorPoolRenameVetoCondition : Condition<PsiElement> {

    private val support = AsyncAnnotationSupport()

    override fun value(element: PsiElement): Boolean {
        if (!element.isValid) {
            return false
        }
        return when (element) {
            is PsiLiteralExpression ->
                support.poolNameOf(element) != null ||
                    AsyncExecutorPoolIndex.isRegistrationArgument(element)
            else -> AsyncExecutorConfigLocator.poolAtElement(element) != null
        }
    }
}
