package com.luckyframework.idea.async

import com.intellij.lang.documentation.DocumentationProvider
import com.intellij.model.Pointer
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.util.text.StringUtil
import com.intellij.platform.backend.documentation.DocumentationResult
import com.intellij.platform.backend.documentation.DocumentationTarget
import com.intellij.platform.backend.documentation.DocumentationTargetProvider
import com.intellij.platform.backend.presentation.TargetPresentation
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiLiteralExpression
import com.intellij.psi.util.PsiTreeUtil
import com.luckyframework.idea.spel.activation.LuckyHttpClientPresence
import com.luckyframework.idea.spel.documentation.SpelDocumentation
import com.luckyframework.idea.spel.documentation.SpelDocumentationRenderer
import com.luckyframework.idea.spel.environment.SpringEnvironmentModel
import com.luckyframework.idea.spel.environment.SpringEnvironmentService
import com.luckyframework.idea.spel.environment.SpringPropertyDefinition
import com.luckyframework.idea.spel.reference.SpelDeclaration

/**
 * `@Async("name")` / `@AsyncExecutor("name")` 备用池名的悬停文档。
 *
 * 2026.3 起悬停与 Quick Doc 优先走 `DocumentationTarget` 体系，这里按池名
 * 偏移产出目标；旧版平台回退到 [AsyncExecutorDocumentationProvider] 给出的
 * 虚拟声明。两条链路展示同一份内容：池的配置键、配置文件与各线程池参数
 * （含 `ThreadPoolParam` 默认值），以及代码注册位置。
 */
class AsyncExecutorDocumentationTargetProvider : DocumentationTargetProvider {

    override fun documentationTargets(file: PsiFile, offset: Int): List<DocumentationTarget> {
        val hit = asyncExecutorPoolAt(file, offset) ?: return emptyList()
        return listOf(AsyncExecutorPoolDocumentationTarget(hit.literal, hit.name, hit.pool))
    }
}

/** 备用池名的文档目标：悬停提示压缩为一行参数，完整内容由 Quick Doc 展示。 */
class AsyncExecutorPoolDocumentationTarget(
    private val literal: PsiLiteralExpression,
    private val name: String,
    private val pool: AsyncExecutorPool
) : DocumentationTarget {

    override fun createPointer(): Pointer<out DocumentationTarget> = Pointer.hardPointer(this)

    override fun computePresentation(): TargetPresentation =
        TargetPresentation.builder("备用线程池 $name").presentation()

    override fun computeDocumentationHint(): String = AsyncExecutorPoolDocumentation.hintOf(pool)

    override fun computeDocumentation(): DocumentationResult =
        DocumentationResult.documentation(AsyncExecutorPoolDocumentation.render(pool, literal))
}

/**
 * 旧版文档链：把池名位置包装成虚拟声明，由平台按 Java 文档提供器渲染。
 *
 * 只处理备用池名字面量，其它元素一律返回 null，不影响平台内置的 Java 文档。
 */
class AsyncExecutorDocumentationProvider : DocumentationProvider {

    override fun getCustomDocumentationElement(
        editor: Editor,
        file: PsiFile,
        contextElement: PsiElement?,
        targetOffset: Int
    ): PsiElement? {
        val hit = asyncExecutorPoolAt(file, targetOffset) ?: return null
        return SpelDeclaration(
            project = file.project,
            name = hit.name,
            kindLabel = KIND_LABEL,
            typeLabel = AsyncExecutorPoolDocumentation.POOL_TYPE_LABEL,
            anchor = hit.literal,
            documentation = AsyncExecutorPoolDocumentation.documentationOf(hit.pool, hit.literal)
        )
    }

    override fun generateDoc(element: PsiElement?, originalElement: PsiElement?): String? {
        val declaration = element as? SpelDeclaration ?: return null
        if (declaration.kindLabel != KIND_LABEL) {
            return null
        }
        val documentation = declaration.documentation ?: return null
        return SpelDocumentationRenderer.render(documentation)
    }

    private companion object {
        const val KIND_LABEL = "备用线程池"
    }
}

/** 光标处的备用池：字面量、池名与索引中的池信息。 */
internal class PoolHit(
    val literal: PsiLiteralExpression,
    val name: String,
    val pool: AsyncExecutorPool
)

/**
 * 光标位于备用池名文本内时返回命中信息，否则返回 null。
 *
 * 补全、着色与跳转同样排除 `#{...}` / `${...}`，悬停也保持一致，避免在
 * SpEL 与占位符上叠加线程池文档。
 */
internal fun asyncExecutorPoolAt(file: PsiFile, offset: Int): PoolHit? {
    if (DumbService.isDumb(file.project)) {
        return null
    }
    val literal = literalAt(file, offset) ?: return null
    val name = AsyncAnnotationSupport().poolNameOf(literal) ?: return null
    val start = literal.textRange.startOffset + 1
    if (offset < start || offset > start + name.length) {
        return null
    }
    if (!LuckyHttpClientPresence.getInstance(file.project).isEnabledFor(literal)) {
        return null
    }
    val pool = AsyncExecutorPoolIndex.poolsOf(literal).firstOrNull { it.name == name } ?: return null
    return PoolHit(literal, name, pool)
}

private fun literalAt(file: PsiFile, offset: Int): PsiLiteralExpression? {
    if (file.textLength == 0) {
        return null
    }
    val element = file.findElementAt(offset.coerceIn(0, file.textLength - 1)) ?: return null
    return PsiTreeUtil.getParentOfType(element, PsiLiteralExpression::class.java, false)
}

/**
 * 备用池的文档内容与悬停提示。
 *
 * 配置项与 `ThreadPoolParam`（`LazyThreadPoolParam` 的父类）字段一一对应；
 * 配置中缺失的属性展示运行期默认值，便于不打开配置文件也能确认池参数。
 * 池由代码注册时没有配置项，只展示注册位置，避免展示与运行期无关的默认值。
 */
internal object AsyncExecutorPoolDocumentation {

    const val POOL_TYPE_LABEL = "LazyThreadPoolParam"

    /** 配置项后缀、展示标签与 `ThreadPoolParam` 默认值。 */
    private class Property(val suffix: String, val label: String, val defaultValue: String)

    private class ConfiguredProperty(val name: String, val definition: SpringPropertyDefinition)

    /** 与 `ThreadPoolParam` / `LazyThreadPoolParam` 的字段保持同一顺序。 */
    private val PROPERTIES = listOf(
        Property("core-pool-size", "核心线程数", "10"),
        Property("maximum-pool-size", "最大线程数", "15"),
        Property("blocking-queue-size", "阻塞队列长度", "200"),
        Property("keep-alive-time", "保活时间", "0"),
        Property("time-unit", "时间单位", "MILLISECONDS"),
        Property("name-format", "线程名格式", "thread-pool-"),
        Property(
            "blocking-queue-factory",
            "阻塞队列工厂",
            "RunnableBlockingQueueFactory.DEFAULT_INSTANCE"
        ),
        Property(
            "rejected-execution-handler-factory",
            "拒绝策略工厂",
            "RejectedExecutionHandlerFactory.DEFAULT_INSTANCE"
        ),
        Property("lazy", "延迟创建", "true")
    )

    /** 悬停提示：池名、主要参数与配置来源，完整信息由 Quick Doc 展示。 */
    fun hintOf(pool: AsyncExecutorPool): String {
        val configured = configuredProperties(pool)
        if (configured.isEmpty()) {
            return "备用线程池 ${pool.name}（代码注册）"
        }
        val pairs = listOf(
            "core-pool-size" to "核心",
            "maximum-pool-size" to "最大",
            "blocking-queue-size" to "队列"
        ).mapNotNull { (suffix, label) ->
            configured[normalize(suffix)]?.let { label + "=" + it.definition.value }
        }
        return buildString {
            append("备用线程池 ").append(pool.name)
            if (pairs.isNotEmpty()) {
                append("（").append(pairs.joinToString(", ")).append("）")
            }
            pool.primaryDefinition?.let { append(" — ").append(it.fileName) }
        }
    }

    /** 平台文档 HTML：定义行 + 说明 + 配置项/注册位置表格。 */
    fun render(pool: AsyncExecutorPool, element: PsiElement): String =
        SpelDocumentationRenderer.render(documentationOf(pool, element))

    fun documentationOf(pool: AsyncExecutorPool, element: PsiElement): SpelDocumentation {
        val configured = configuredProperties(pool)
        val model = SpringEnvironmentService.getInstance(element.project).modelFor(element)
        val rows = ArrayList<Pair<String, String>>()
        if (configured.isNotEmpty()) {
            rows += "配置键" to escape(CONFIG_PREFIX + pool.name)
            pool.primaryDefinition?.let { rows += "配置文件" to escape(sourceLabelOf(it)) }
            val known = HashSet<String>()
            for (property in PROPERTIES) {
                known += normalize(property.suffix)
                val definition = configured[normalize(property.suffix)]?.definition
                rows += property.label to if (definition == null) {
                    "未配置（默认：${property.defaultValue}）"
                } else {
                    escape(valueOf(model, definition))
                }
            }
            // 元数据之外的自定义键同样展示，避免漏掉项目自己的扩展字段
            for ((normalized, property) in configured) {
                if (normalized in known) {
                    continue
                }
                rows += property.name to escape(valueOf(model, property.definition))
            }
        }
        for (registration in pool.registrations) {
            rows += "注册位置" to escape(locationOf(registration))
        }
        return SpelDocumentation(
            name = pool.name,
            category = "备用线程池",
            type = if (configured.isEmpty()) "Executor" else POOL_TYPE_LABEL,
            description = if (configured.isEmpty()) {
                "通过 addAlternativeAsyncExecutor 注册，线程池参数由注册方提供"
            } else {
                "运行期按名称查找该备用线程池；@Async / @AsyncExecutor 的线程池属性填入此名称即可引用"
            },
            extraRows = rows
        )
    }

    /** 每个属性键取生效定义：已激活 profile 优先，同一档位取最后加载的一份。 */
    private fun configuredProperties(pool: AsyncExecutorPool): Map<String, ConfiguredProperty> {
        val result = LinkedHashMap<String, ConfiguredProperty>()
        for (definition in pool.definitions) {
            val name = relativeProperty(pool.name, definition.key) ?: continue
            val normalized = normalize(name)
            val current = result[normalized]
            if (current == null || preferred(definition, current.definition)) {
                result[normalized] = ConfiguredProperty(name, definition)
            }
        }
        return result
    }

    private fun preferred(candidate: SpringPropertyDefinition, current: SpringPropertyDefinition): Boolean {
        if ((candidate.rank != null) != (current.rank != null)) {
            return candidate.rank != null
        }
        return candidate.order >= current.order
    }

    /** `lucky.http-client.thread-pool.alternative.<name>` 之后的属性名。 */
    private fun relativeProperty(poolName: String, key: String): String? {
        val segments = key.split('.')
        if (segments.size <= POOL_PREFIX_SIZE) {
            return null
        }
        if (segments[POOL_PREFIX_SIZE - 1] != poolName) {
            return null
        }
        return segments.drop(POOL_PREFIX_SIZE).joinToString(".")
    }

    /** 配置值；占位符能解析时展示解析结果，否则展示原始文本。 */
    private fun valueOf(model: SpringEnvironmentModel?, definition: SpringPropertyDefinition): String =
        model?.resolveValue(definition.key) ?: definition.value

    private fun sourceLabelOf(definition: SpringPropertyDefinition): String =
        definition.profileLabel?.let { "${definition.fileName}（profile: $it）" } ?: definition.fileName

    /** 代码注册位置：`AppConfig.java:12`。 */
    private fun locationOf(element: PsiElement): String {
        val file = element.containingFile ?: return "代码"
        val document = PsiDocumentManager.getInstance(element.project).getDocument(file)
        val line = document?.getLineNumber(element.textRange.startOffset) ?: return file.name
        return "${file.name}:${line + 1}"
    }

    /** Spring Boot 宽松绑定：忽略大小写、`-` 与 `_` 后比较属性名。 */
    private fun normalize(property: String): String =
        property.replace("-", "").replace("_", "").lowercase()

    private fun escape(text: String): String = StringUtil.escapeXmlEntities(text)

    private const val CONFIG_PREFIX = "lucky.http-client.thread-pool.alternative."

    /** 配置键前缀段数：lucky / http-client / thread-pool / alternative / <name>。 */
    private const val POOL_PREFIX_SIZE = 5
}
