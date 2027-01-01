package com.luckyframework.idea.navigator

import com.intellij.codeInsight.daemon.LineMarkerProvider
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.lang.Language
import com.intellij.lang.LanguageExtension
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.psi.PsiAnnotation
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiMethod
import java.util.concurrent.ConcurrentHashMap
import javax.swing.Icon

/**
 * 读取方法行在编辑器 gutter 上由其他插件提供的图标。
 *
 * gutter 渲染结果没有 API 反查，只能按编辑器同一口径重跑一遍
 * [LineMarkerProvider]：多数 provider 只对叶子元素（方法名 identifier）
 * 响应，因此依次试 nameIdentifier 与方法本身。
 *
 * 只采集 Spring 系列与 Mybatis 两类插件的标记图标，Spring 优先；
 * 本插件自己的 provider（调试小飞机）、平台核心的结构标记
 * （实现/重写箭头等）与其他插件的图标一律不采，都取不到时返回 null，
 * 由视图层回退通用方法图标。
 *
 * Spring 的 provider 全部注册在 `language="UAST"`（不是 JAVA），而且依赖
 * Spring 模型与 JAM 索引，后台建模时不可靠；所以 Spring 图标先按方法上的
 * MVC 映射注解直接取官方同一枚 `SpringApiIcons.Gutter.RequestMapping`，
 * provider 重跑只作为其他 Spring 标记（`@Bean`、监听器等）的补充。
 */
internal object LuckyGutterIcons {

    /** 本插件 ID，自己的 gutter 图标不参与采集。 */
    private const val THIS_PLUGIN = "com.luckyframework.idea.httpclient"

    /** 应用级 provider（平台无公开 EP 常量，按注册名自建）。 */
    private val APP_PROVIDERS =
        ExtensionPointName.create<LineMarkerProvider>("com.intellij.lineMarkerProvider")

    /** 按语言注册的 provider（本插件的小飞机就在这里）。 */
    private val LANG_PROVIDERS =
        LanguageExtension<LineMarkerProvider>("com.intellij.codeInsight.lineMarkerProvider")

    /** 采集优先级：数值越小越优先，[UNSUPPORTED] 表示该 provider 的图标不用。 */
    private const val SPRING = 0
    private const val MYBATIS = 1
    private const val UNSUPPORTED = Int.MAX_VALUE

    /** UAST 语言 ID：Spring 系列 provider 就注册在这个语言下。 */
    private const val UAST_LANGUAGE_ID = "UAST"

    /** Spring Web 注解包名与映射注解类名（含 `@RequestMapping` 的组合注解）。 */
    private const val SPRING_WEB_PACKAGE = "org.springframework.web.bind.annotation."
    private val SPRING_MAPPINGS = setOf(
        "RequestMapping",
        "GetMapping",
        "PostMapping",
        "PutMapping",
        "DeleteMapping",
        "PatchMapping"
    )

    /**
     * Spring 的 RequestMapping gutter 图标（与编辑器同一枚 SVG）。
     *
     * 反射读 `SpringApiIcons.Gutter`，只加载图标类不碰 Spring 模型 API；
     * 社区版没有 Spring 插件时为 null，Spring 图标整体不参与。
     */
    private val springRequestMappingIcon: Icon? by lazy {
        runCatching {
            Class.forName("com.intellij.spring.SpringApiIcons\$Gutter", false, javaClass.classLoader)
                .getField("RequestMapping")
                .get(null) as? Icon
        }.getOrNull()
    }

    /**
     * 方法行的 gutter 标记图标：Spring 系列优先，其次 Mybatis，都没有时 null。
     *
     * 必须在 read action 中调用；单个 provider 抛错只跳过它，
     * 取消信号继续向上传播。同一类里有多个 provider 时取先命中的。
     */
    fun iconOf(method: PsiMethod): Icon? {
        if (!method.isValid) {
            return null
        }
        springIconOf(method)?.let { return it }
        return providerIconOf(method)
    }

    /** 方法（或其组合注解）带 Spring MVC 映射声明时取 Spring 的 gutter 图标。 */
    private fun springIconOf(method: PsiMethod): Icon? {
        val icon = springRequestMappingIcon ?: return null
        return icon.takeIf { hasMappingAnnotation(method, 0) }
    }

    /**
     * 方法上是否有 Spring MVC 映射声明。
     *
     * 组合注解（自定义注解元标注 `@GetMapping` 等）多展开一层，
     * 避免在建模的读锁里递归解析整棵注解链。
     */
    private fun hasMappingAnnotation(method: PsiMethod, depth: Int): Boolean {
        if (depth > 1) {
            return false
        }
        return method.annotations.any { isMappingAnnotation(it, depth) }
    }

    private fun isMappingAnnotation(annotation: PsiAnnotation, depth: Int): Boolean {
        // 未解析时（没有 Spring 依赖）退到写法上的简单名，不会误伤其他包的同名注解
        val qualified = runCatching { annotation.qualifiedName }.getOrNull()
        val simple = (qualified ?: annotation.text.removePrefix("@").substringBefore("(").substringBefore("."))
            .substringAfterLast('.')
        if (simple in SPRING_MAPPINGS && (qualified == null || qualified.startsWith(SPRING_WEB_PACKAGE))) {
            return true
        }
        if (depth >= 1) {
            return false
        }
        // 组合注解：回到注解声明看它自己的元注解
        val declared = runCatching { annotation.resolveAnnotationType() }.getOrNull() ?: return false
        return declared.annotations.any { isMappingAnnotation(it, depth + 1) }
    }

    /** 重跑 provider 取图标：Spring 优先，其次 Mybatis。 */
    private fun providerIconOf(method: PsiMethod): Icon? {
        val elements = listOfNotNull<PsiElement>(method.nameIdentifier, method)
        var best: Icon? = null
        var bestPriority = UNSUPPORTED
        // 单测/裁剪环境下 EP 可能不存在，按没有第三方标记处理
        val providers = buildList {
            runCatching { addAll(APP_PROVIDERS.extensionList) }
            runCatching { addAll(LANG_PROVIDERS.allForLanguage(method.language)) }
            // Spring 系列挂在 UAST 语言下，按 Java 取会全部漏掉
            runCatching {
                val uast = uastLanguage()
                if (uast != null && uast != method.language) {
                    addAll(LANG_PROVIDERS.allForLanguage(uast))
                }
            }
        }
        for (provider in providers) {
            val priority = priorityOf(provider)
            if (priority >= bestPriority) {
                continue
            }
            for (element in elements) {
                val icon = runCatching { provider.getLineMarkerInfo(element)?.icon }
                    .onFailure { if (it is ProcessCanceledException) throw it }
                    .getOrNull() ?: continue
                best = icon
                bestPriority = priority
                break
            }
        }
        return best
    }

    /** 按注册表查 UAST 语言实例；没有 UAST（非 Java 工程）时 null。 */
    private fun uastLanguage(): Language? = runCatching {
        Language.getRegisteredLanguages().firstOrNull { it.id == UAST_LANGUAGE_ID }
    }.getOrNull()

    /**
     * provider 类 → 图标类别的缓存。
     *
     * [PluginManagerCore.getPluginByClassName] 会遍历全部插件类加载器做
     * native 的已加载类查找，单个 provider 类结果恒定，但每个 API 项都会
     * 重查一次，后台建模时是主要的耗时来源（冻结转储中整棵树的构建都卡
     * 在这条栈上），因此按类缓存。
     */
    private val priorityCache = ConcurrentHashMap<Class<*>, Int>()

    /**
     * provider 所属的图标类别，不采集的返回 [UNSUPPORTED]。
     *
     * 按插件 ID 判定；[PluginManagerCore.getPluginByClassName] 在测试与
     * 动态插件环境下会对未命中集合抛 NoSuchElementException，查不到时
     * 退化为按类名判定，两者都不认识即不采集，避免误收平台结构标记。
     */
    private fun priorityOf(provider: LineMarkerProvider): Int =
        priorityCache.getOrPut(provider.javaClass) {
            val pluginId = runCatching {
                PluginManagerCore.getPluginByClassName(provider.javaClass.name)?.idString
            }.getOrNull()
            val identity = (pluginId ?: provider.javaClass.name).lowercase()
            when {
                identity == THIS_PLUGIN || identity == "com.intellij" || identity == "com.intellij.java" -> UNSUPPORTED
                identity.startsWith("com.intellij.spring") -> SPRING
                identity.contains("mybatis") -> MYBATIS
                else -> UNSUPPORTED
            }
        }
}
