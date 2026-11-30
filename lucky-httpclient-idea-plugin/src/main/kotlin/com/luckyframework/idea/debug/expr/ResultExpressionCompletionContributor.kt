package com.luckyframework.idea.debug.expr

import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionProvider
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.completion.InsertHandler
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.icons.AllIcons
import com.intellij.patterns.PlatformPatterns
import com.intellij.util.ProcessingContext
import com.luckyframework.idea.debug.expr.ResultJsonModel.ArrayNode
import com.luckyframework.idea.debug.expr.ResultJsonModel.Node
import com.luckyframework.idea.debug.expr.ResultJsonModel.ObjectNode
import com.luckyframework.idea.debug.expr.ResultJsonModel.ScalarKind
import com.luckyframework.idea.debug.expr.ResultJsonModel.ScalarNode
import com.luckyframework.idea.spel.completion.SpelCompletionAnalyzer
import com.luckyframework.idea.spel.completion.SpelCompletionMode
import com.luckyframework.idea.spel.completion.SpelCompletionSite
import com.luckyframework.idea.spel.completion.SpelOrderedElement
import com.luckyframework.idea.spel.completion.SpelPrefixMatcher
import com.luckyframework.idea.spel.completion.currentWordProvider
import com.luckyframework.idea.spel.completion.spelSorter

/**
 * 结果表达式（纯文本编辑器）的补全入口。
 *
 * 不限定语言：`EditorTextField` 使用纯文本文件，注册在具体语言上会漏掉；
 * provider 首行按虚拟文件名查 [ResultExpressionRegistry]，普通文件直接退出。
 */
class ResultExpressionCompletionContributor : CompletionContributor() {

    init {
        extend(
            CompletionType.BASIC,
            PlatformPatterns.psiElement(),
            ResultExpressionCompletionProvider()
        )
    }
}

/**
 * 结果表达式的智能提示：`#root`/`#this`、JSON 字段与 JDK 方法。
 *
 * 结构与候选都来自结果 JSON 的实际值，字段名不依赖方法签名的泛型信息；
 * 运行时结构缺失时回退到方法返回值的静态字段树。
 */
private class ResultExpressionCompletionProvider : CompletionProvider<CompletionParameters>() {

    private val analyzer = SpelCompletionAnalyzer()

    override fun addCompletions(
        parameters: CompletionParameters,
        context: ProcessingContext,
        result: CompletionResultSet
    ) {
        // 补全在 EDT 上执行：词法分析或模型解析的任何异常都会变成平台内部错误弹窗，
        // 表达式正在编辑时结构天然不完整，这里整体兜底，失败时只是不提供候选
        runCatching { fillCompletions(parameters, result) }
    }

    private fun fillCompletions(
        parameters: CompletionParameters,
        result: CompletionResultSet
    ) {
        val file = parameters.originalFile
        val completionContext = ResultExpressionRegistry.find(file.name) ?: return
        val text = file.text
        val site = analyzer.analyzeBare(text, parameters.offset) ?: return
        // 替换范围要包含 `#`：变量候选的 lookup 文本以 `#` 开头，
        // 只删掉标识符会在光标前留下旧的 `#`（`#ro` → `##root`）。
        val prefix = text.substring(
            site.prefixOffset.coerceIn(0, text.length),
            parameters.offset.coerceIn(0, text.length)
        )

        val target = result
            .withRelevanceSorter(spelSorter(currentWordProvider(parameters.editor)))
            .withPrefixMatcher(SpelPrefixMatcher(SpelPrefixMatcher.wordOf(prefix), prefix))

        when (site.mode) {
            SpelCompletionMode.VARIABLE -> addVariables(site, completionContext, target)
            SpelCompletionMode.ROOT -> addRoot(completionContext, target)
            SpelCompletionMode.MEMBER -> addMembers(site, completionContext, target)
            SpelCompletionMode.ELEMENT -> addElementMembers(site, completionContext, target)
            else -> Unit
        }
    }

    /** `#` 之后：`#root` 与选择/投影内的 `#this`。 */
    private fun addVariables(
        site: SpelCompletionSite,
        context: ResultExpressionRegistry.Context,
        target: CompletionResultSet
    ) {
        target.addElement(variableElement("#root", "当前结果", rootNode(context)))
        if (site.elementScopes.isNotEmpty()) {
            target.addElement(
                variableElement("#this", "当前集合元素", elementNode(context, site))
            )
        }
    }

    /**
     * 表达式起始位置：`#root` 变量与根对象的字段/方法。
     *
     * SpEL 允许省略 `#root`（`records` 等价于 `#root.records`），
     * 因此裸标识符位置必须给出根对象的成员，而不是只列 `#root`。
     */
    private fun addRoot(
        context: ResultExpressionRegistry.Context,
        target: CompletionResultSet
    ) {
        val root = rootNode(context)
        target.addElement(variableElement("#root", "当前结果", root))
        addNodeMembers(root, target)
    }

    /** `.` 之后：qualifier 的字段与方法。 */
    private fun addMembers(
        site: SpelCompletionSite,
        context: ResultExpressionRegistry.Context,
        target: CompletionResultSet
    ) {
        val qualifier = site.qualifier ?: return
        addNodeMembers(resolve(context, qualifier, site), target)
    }

    /** 选择/投影方括号内的裸标识符：当前元素（`#this`）的字段与方法。 */
    private fun addElementMembers(
        site: SpelCompletionSite,
        context: ResultExpressionRegistry.Context,
        target: CompletionResultSet
    ) {
        val element = elementNode(context, site)
        target.addElement(variableElement("#this", "当前集合元素", element))
        addNodeMembers(element, target)
    }

    private fun addNodeMembers(node: Node?, target: CompletionResultSet) {
        if (node is ObjectNode) {
            for ((name, value) in node.fields) {
                if (!isIdentifier(name)) {
                    continue
                }
                target.addElement(
                    ordered(
                        LookupElementBuilder.create(name)
                            .withTypeText(typeText(value))
                            .withIcon(AllIcons.Nodes.Field),
                        name,
                        LAYER_FIELD
                    )
                )
            }
        }
        for (method in ResultJsonModel.methodsOf(node)) {
            target.addElement(
                ordered(
                    LookupElementBuilder.create(method.name)
                        .withPresentableText("${method.name}(${method.parameters})")
                        .withTypeText(method.displayType ?: typeText(method.returns))
                        .withIcon(AllIcons.Nodes.Method)
                        .withInsertHandler(functionCallHandler),
                    method.name,
                    LAYER_METHOD
                )
            )
        }
    }

    private fun variableElement(lookup: String, description: String, node: Node?): LookupElement =
        ordered(
            LookupElementBuilder.create(lookup)
                .withTailText("  $description", true)
                .withTypeText(typeText(node))
                .withIcon(AllIcons.Nodes.Variable),
            lookup.removePrefix("#"),
            LAYER_VARIABLE
        )

    private fun resolve(
        context: ResultExpressionRegistry.Context,
        expression: String,
        site: SpelCompletionSite
    ): Node? {
        for (model in listOfNotNull(context.runtime, context.declared)) {
            val element = model.resolveElement(site.elementScopes)
            model.resolve(expression, element)?.let { return it }
        }
        return null
    }

    private fun elementNode(
        context: ResultExpressionRegistry.Context,
        site: SpelCompletionSite
    ): Node? {
        for (model in listOfNotNull(context.runtime, context.declared)) {
            model.resolveElement(site.elementScopes)?.let { return it }
        }
        return null
    }

    private fun rootNode(context: ResultExpressionRegistry.Context): Node? =
        (context.runtime ?: context.declared)?.root

    private fun ordered(element: LookupElement, name: String, layer: String): LookupElement =
        SpelOrderedElement(element, name, layer)

    private fun typeText(node: Node?): String = when (node) {
        is ObjectNode -> "Map"
        is ArrayNode -> "List"
        is ScalarNode -> when {
            ScalarKind.STRING in node.kinds -> "String"
            ScalarKind.BOOLEAN in node.kinds -> "Boolean"
            ScalarKind.NUMBER in node.kinds -> "Number"
            else -> "null"
        }

        else -> "Object"
    }

    private fun isIdentifier(name: String): Boolean =
        name.isNotEmpty() && name.first().isJavaIdentifierStart() &&
            name.all { it.isJavaIdentifierPart() }

    private companion object {

        const val LAYER_VARIABLE = "00"
        const val LAYER_FIELD = "01"
        const val LAYER_METHOD = "02"

        /** 方法插入 `()` 并把光标放在括号内，与 Java 补全的调用体验一致。 */
        val functionCallHandler = InsertHandler<LookupElement> { context, _ ->
            val document = context.document
            val start = context.startOffset
            var end = context.tailOffset
            val inserted = document.text.substring(start, end)
            val name = inserted.substringBefore('(')
            if (name != inserted) {
                document.replaceString(start, end, name)
                end = start + name.length
            }
            if (end <= document.textLength - 1 && document.charsSequence[end] == '(') {
                context.editor.caretModel.moveToOffset(end + 1)
            } else {
                document.insertString(end, "()")
                context.editor.caretModel.moveToOffset(end + 1)
            }
        }
    }
}
