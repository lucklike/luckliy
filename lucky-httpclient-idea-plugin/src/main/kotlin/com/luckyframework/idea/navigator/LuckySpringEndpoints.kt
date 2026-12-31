package com.luckyframework.idea.navigator

import com.intellij.psi.PsiAnnotation
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiModifierListOwner

/**
 * Spring MVC 的端点声明：`@RequestMapping` 与 `@Get/Post/Put/Delete/PatchMapping`。
 *
 * 导航树里 Spring Bean 的 controller 方法要和 Lucky 组件一样展示
 * 「方法名 + 请求路径」，而 [LuckyHttpAnnotations] 只认框架自己的
 * `@HttpRequest` 注解链，这里按 Spring 的注解口径单独解析：
 *
 * - 请求方法取注解名（`@PostMapping` → POST）；`@RequestMapping` 的方法写在
 *   `method` 属性上，未限定时返回 null（Spring 语义是所有方法都能访问）；
 * - 路径取 `value` 或 `path`（两者 `@AliasFor` 互指，使用处只会书写其一），
 *   类级与方法级各有一处时按 Spring 的规则拼接；
 * - 组合注解（自定义注解元标注 `@GetMapping`）沿元注解链递归，深度上限
 *   [MAX_DEPTH]，循环用 visited 集合截断。
 *
 * 只解析注解声明，不引入 Spring 模型 API：社区版或没有 Spring 依赖时
 * 表现就是匹配不到注解，不需要额外的能力探测。
 */
internal object LuckySpringEndpoints {

    private const val SPRING_WEB_PACKAGE = "org.springframework.web.bind.annotation."

    /** `@RequestMapping` 不表达具体请求方法，方法要从 `method` 属性读。 */
    private const val REQUEST_MAPPING = "RequestMapping"

    /** 短名直接确定请求方法的注解。 */
    private val SHORT_METHODS = mapOf(
        "GetMapping" to "GET",
        "PostMapping" to "POST",
        "PutMapping" to "PUT",
        "DeleteMapping" to "DELETE",
        "PatchMapping" to "PATCH"
    )

    private const val MAX_DEPTH = 4

    /** 一处声明的映射内容：请求方法（未限定为 null）与书写处的路径值。 */
    private data class Mapping(val httpMethod: String?, val path: HttpValue?)

    /**
     * 一个 Spring 端点的展示内容。
     *
     * [httpMethod] 为 null 表示 Spring 没限定请求方法；[path] 为 null 表示
     * 注解没有写路径，由调用方决定是否回退成 `/`。
     */
    data class Endpoint(val httpMethod: String?, val path: LuckyPathPresentation?)

    /**
     * 方法上的 Spring 端点声明；不是端点时返回 null。
     *
     * 必须在 read action 中调用。类级与方法级路径分别先做成富文本再交给
     * [LuckyNavigatorPath.concatOf] 拼接，`${...}` 的高亮、折叠与跳转不会因为
     * 字符串拼接而丢失定位信息。
     */
    fun of(method: PsiMethod, ownerClass: PsiClass): Endpoint? {
        val onMethod = mappingOf(method) ?: return null
        val onClass = mappingOf(ownerClass)
        val httpMethod = onMethod.httpMethod ?: onClass?.httpMethod
        val path = LuckyNavigatorPath.concatOf(
            onClass?.path?.let { LuckyNavigatorPath.presentationOf(it, null) },
            onMethod.path?.let { LuckyNavigatorPath.presentationOf(it, null) }
        ) ?: httpMethod?.let { LuckyNavigatorPath.plainPathOf(LuckyRequestInfo.EMPTY_HTTP_PATH) }
        return if (httpMethod == null && path == null) null else Endpoint(httpMethod, path)
    }

    /** 声明处（类或方法）的第一个 Spring 映射注解。 */
    private fun mappingOf(owner: PsiModifierListOwner): Mapping? =
        owner.modifierList?.annotations?.firstNotNullOfOrNull { mappingOf(it, HashSet(), 0) }

    /**
     * 注解本身或其元注解链上的 Spring 映射声明。
     *
     * 注解尚不可解析时（依赖未就绪）按短名匹配，与 [LuckyHttpAnnotations]
     * 对 legacy 注解的兜底口径一致。
     */
    private fun mappingOf(
        annotation: PsiAnnotation,
        visited: MutableSet<String>,
        depth: Int
    ): Mapping? {
        if (depth > MAX_DEPTH) {
            return null
        }
        val simpleName = simpleNameOf(annotation) ?: return null
        val qualified = runCatching { annotation.qualifiedName }.getOrNull()
        val fromSpring = qualified == null || qualified.startsWith(SPRING_WEB_PACKAGE)
        if (fromSpring && (simpleName == REQUEST_MAPPING || simpleName in SHORT_METHODS)) {
            return Mapping(
                httpMethod = SHORT_METHODS[simpleName] ?: methodAttributeOf(annotation),
                path = LuckyHttpAnnotations.attributeSourceOf(annotation, "value")
                    ?: LuckyHttpAnnotations.attributeSourceOf(annotation, "path")
            )
        }
        if (!visited.add(simpleName)) {
            return null
        }
        val declaration = runCatching { annotation.resolveAnnotationType() }.getOrNull() ?: return null
        return declaration.modifierList?.annotations
            ?.firstNotNullOfOrNull { mappingOf(it, visited, depth + 1) }
    }

    /** 注解短名：优先限定名的最后一段，未解析时回退书写处的引用名。 */
    private fun simpleNameOf(annotation: PsiAnnotation): String? =
        runCatching { annotation.qualifiedName }.getOrNull()?.substringAfterLast('.')
            ?: annotation.nameReferenceElement?.referenceName

    /** `method` 属性上的 `RequestMethod.GET`；数组写法取第一个。 */
    private fun methodAttributeOf(annotation: PsiAnnotation): String? {
        val declared = LuckyHttpAnnotations.declaredValueOf(annotation, "method") ?: return null
        return LuckyHttpAnnotations.methodName(declared)
    }
}
