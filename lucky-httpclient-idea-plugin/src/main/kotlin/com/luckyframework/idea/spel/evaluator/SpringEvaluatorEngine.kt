package com.luckyframework.idea.spel.evaluator

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy
import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.DecimalFormat
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAccessor
import java.util.Base64
import java.util.Date
import java.util.stream.Stream

/**
 * 基于项目 classpath 中 `spring-expression` 的真实求值引擎（design D11）。
 *
 * 全部通过反射调用，插件不依赖 Spring 编译期 API：
 * - 解析器与上下文按需创建，类由 [loader] 提供；
 * - `TypeLocator` 与 `MethodResolver` 用动态代理换成白名单实现，
 *   被拒绝的访问抛出 [EvaluatorForbiddenException]；
 * - 反射边界异常由上层统一解包。
 */
class SpringEvaluatorEngine(private val loader: ClassLoader) : EvaluatorEngine {

    /** 内置方法序列化 JSON 用；与结果展示共用同一套 Gson 语义。 */
    private val gson = Gson()

    /** 美化输出用；不转义 HTML 字符，便于直接查看。 */
    private val prettyGson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()

    private val parserClass = loadClass("org.springframework.expression.spel.standard.SpelExpressionParser")
    private val expressionClass = loadClass("org.springframework.expression.Expression")
    private val contextClass =
        loadClass("org.springframework.expression.spel.support.StandardEvaluationContext")
    private val evaluationContextClass = loadClass("org.springframework.expression.EvaluationContext")
    private val typeLocatorClass = loadClass("org.springframework.expression.TypeLocator")
    private val methodResolverClass = loadClass("org.springframework.expression.MethodResolver")
    private val methodExecutorClass = loadClass("org.springframework.expression.MethodExecutor")
    private val typedValueClass = loadClass("org.springframework.expression.TypedValue")
    private val propertyAccessorClass = loadClass("org.springframework.expression.PropertyAccessor")
    private val reflectivePropertyAccessorClass =
        loadClass("org.springframework.expression.spel.support.ReflectivePropertyAccessor")

    private val parseExpression = parserClass.getMethod("parseExpression", String::class.java)
    private val expressionGetValue = expressionClass.getMethod("getValue", evaluationContextClass)
    private val contextSetVariable = contextClass.getMethod("setVariable", String::class.java, Any::class.java)
    private val contextSetTypeLocator = contextClass.getMethod("setTypeLocator", typeLocatorClass)
    private val contextSetMethodResolvers =
        contextClass.getMethod("setMethodResolvers", java.util.List::class.java)
    private val contextSetRootObject = contextClass.getMethod("setRootObject", Any::class.java)
    private val contextSetPropertyAccessors =
        contextClass.getMethod("setPropertyAccessors", java.util.List::class.java)

    override fun evaluate(expression: String, variables: Map<String, Any?>): Any? =
        doEvaluate(expression, variables, root = null, withRoot = false)

    /**
     * 以 [root] 作为 `#root` 求值，供结果表达式的 `#root.xxx` 使用。
     *
     * 额外注册 Map 属性访问器：JSON 对象解析后是 Gson 的 Map，
     * 默认反射访问器读不到 key；反射访问器保留，普通 Java Bean 的 getter 仍可用。
     */
    fun evaluate(expression: String, variables: Map<String, Any?>, root: Any?): Any? =
        doEvaluate(expression, variables, root, withRoot = true)

    private fun doEvaluate(
        expression: String,
        variables: Map<String, Any?>,
        root: Any?,
        withRoot: Boolean
    ): Any? {
        val parser = parserClass.getConstructor().newInstance()
        val parsed = parseExpression.invoke(parser, expression)
        val context = contextClass.getConstructor().newInstance()

        for ((name, value) in variables) {
            contextSetVariable.invoke(context, name, value)
        }
        contextSetTypeLocator.invoke(context, newTypeLocator())
        contextSetMethodResolvers.invoke(context, listOf(newMethodResolver(withRoot)))
        if (withRoot) {
            contextSetRootObject.invoke(context, root)
            contextSetPropertyAccessors.invoke(
                context,
                listOf(newMapPropertyAccessor(), newReflectivePropertyAccessor())
            )
        }

        return expressionGetValue.invoke(parsed, context)
    }

    private fun newReflectivePropertyAccessor(): Any =
        reflectivePropertyAccessorClass.getConstructor().newInstance()

    /** `Map` 属性访问代理：JSON 对象的 key 按属性读取，不支持写入与嵌套路径。 */
    private fun newMapPropertyAccessor(): Any = Proxy.newProxyInstance(
        loader,
        arrayOf(propertyAccessorClass)
    ) { proxy, method, args ->
        when (method.name) {
            "getSpecificTargetClasses" -> arrayOf<Class<*>>(Map::class.java)
            "canRead" -> canReadMap(args?.getOrNull(1), args?.getOrNull(2) as? String)
            "read" -> readMap(args?.getOrNull(1), args?.getOrNull(2) as? String)
            "canWrite" -> false
            "write" -> null
            else -> proxyDefault(proxy, method, args)
        }
    }

    private fun canReadMap(target: Any?, name: String?): Boolean {
        val map = jsonMap(target) ?: return false
        return name != null && map.containsKey(name)
    }

    private fun readMap(target: Any?, name: String?): Any {
        val map = jsonMap(target)
        if (map == null || name == null || !map.containsKey(name)) {
            throw IllegalStateException("无法读取属性 $name")
        }
        val value: Any? = map[name]
        return typedValueClass.getConstructor(Any::class.java).newInstance(value)
    }

    @Suppress("UNCHECKED_CAST")
    private fun jsonMap(target: Any?): Map<Any?, Any?>? = target as? Map<Any?, Any?>

    /** `T(...)` 类型引用的白名单代理。 */
    private fun newTypeLocator(): Any = Proxy.newProxyInstance(
        loader,
        arrayOf(typeLocatorClass)
    ) { proxy, method, args ->
        when (method.name) {
            "findType" -> resolveType(args?.getOrNull(0) as? String)
            else -> proxyDefault(proxy, method, args)
        }
    }

    /**
     * `T(...)` 类型引用：简单类名按白名单中的常用包依次补全，再做白名单校验。
     *
     * 与 Spring StandardTypeLocator 的 `java.lang` 语义对齐，并扩展到
     * `java.util`、`java.time`、`java.math`、`java.text`，让 `T(String)`、
     * `T(BigDecimal)`、`T(LocalDate)` 这类常用写法直接可用。
     * 补全不放松限制：`T(Runtime)` 仍会按 `java.lang.Runtime` 命中黑名单。
     */
    private fun resolveType(typeName: String?): Any? {
        if (typeName.isNullOrBlank()) {
            return null
        }
        val raw = typeName.trim()
        val candidates = if (raw.contains('.')) {
            listOf(raw)
        } else {
            EvaluatorPolicy.SIMPLE_TYPE_PACKAGES.map { "$it.$raw" }
        }
        var denied: EvaluatorForbiddenException? = null
        for (candidate in candidates) {
            if (!EvaluatorPolicy.isTypeAllowed(candidate)) {
                if (denied == null) {
                    denied = EvaluatorForbiddenException(EvaluatorPolicy.typeDenialMessage(candidate))
                }
                continue
            }
            try {
                return Class.forName(candidate, false, loader)
            } catch (e: ClassNotFoundException) {
                // 当前包下不存在，继续尝试下一个候选包
            }
        }
        // 黑名单命中的候选优先于「找不到类型」报错，保留具体禁止原因
        denied?.let { throw it }
        if (candidates.size == 1) {
            throw IllegalArgumentException("无法加载类型 $raw")
        }
        throw IllegalArgumentException(
            "找不到类型 $raw（已在 ${EvaluatorPolicy.SIMPLE_TYPE_PACKAGES.joinToString("、")} 下查找）"
        )
    }

    /** `MethodResolver` 白名单代理；具体方法在调用时按实参类型解析。 */
    private fun newMethodResolver(resultContext: Boolean): Any = Proxy.newProxyInstance(
        loader,
        arrayOf(methodResolverClass)
    ) { proxy, method, args ->
        when (method.name) {
            "resolve" -> newMethodExecutor(args?.getOrNull(2) as? String ?: "", resultContext)
            else -> proxyDefault(proxy, method, args)
        }
    }

    private fun newMethodExecutor(name: String, resultContext: Boolean): Any = Proxy.newProxyInstance(
        loader,
        arrayOf(methodExecutorClass)
    ) { proxy, method, args ->
        when (method.name) {
            "execute" -> executeProperty(args?.getOrNull(1), name, args?.getOrNull(2), resultContext)
            else -> proxyDefault(proxy, method, args)
        }
    }

    /** 执行方法：先做白名单检查，再反射调用；只暴露 public 方法。 */
    private fun executeProperty(target: Any?, name: String, arguments: Any?, resultContext: Boolean): Any {
        val values = arguments as? Array<*> ?: emptyArray<Any?>()
        val holder = target as? Class<*>
        val targetClass = holder ?: target?.javaClass
            ?: throw IllegalStateException("无法确定方法 $name 的接收者类型")

        val found = findMethod(targetClass, name, values)
        if (found == null) {
            // Result 表达式（`#root` 求值）额外提供一组开箱即用方法；
            // 只有真实方法解析失败后才尝试，不会影子化 JDK 同名方法。
            // 注解 SpEL 保持与真实 Spring 运行一致的语义，不启用
            if (resultContext) {
                val builtin = builtinValue(target, name, values)
                if (builtin !== NotHandled) {
                    return typedValue(builtin)
                }
            }
            throw IllegalStateException(
                "找不到方法 $name(${values.joinToString { it?.javaClass?.simpleName ?: "null" }})"
            )
        }
        val candidate = accessibleMethod(targetClass, found, name, values)

        if (!EvaluatorPolicy.isMethodAllowed(candidate.declaringClass.name, candidate.name)) {
            throw EvaluatorForbiddenException(
                EvaluatorPolicy.methodDenialMessage(candidate.declaringClass.name, candidate.name)
            )
        }
        if (!Modifier.isPublic(candidate.modifiers)) {
            throw EvaluatorForbiddenException("方法 ${candidate.declaringClass.name}.${candidate.name} 不是 public")
        }

        val result = try {
            // 只有非 public 类型上的方法才需要放开访问；JDK 内部类
            // （如 Stream 的 ReferencePipeline）默认不 open，放开会抛
            // InaccessibleObjectException，失败时交给 invoke 统一提示
            runCatching {
                if (!Modifier.isPublic(candidate.declaringClass.modifiers)) {
                    candidate.isAccessible = true
                }
            }
            val invokeArgs = if (candidate.isVarArgs) packVarArgs(candidate, values) else values
            if (Modifier.isStatic(candidate.modifiers) || holder != null) {
                candidate.invoke(null, *invokeArgs)
            } else {
                candidate.invoke(target, *invokeArgs)
            }
        } catch (e: InvocationTargetException) {
            throw e.targetException ?: e
        } catch (e: IllegalAccessException) {
            throw IllegalStateException(
                "方法 $name 在 ${candidate.declaringClass.name} 上无法通过反射调用"
            )
        }
        return typedValue(result)
    }

    /**
     * 把包私有实现类上的方法换成 public 父类型上的声明。
     *
     * `Stream`、`List.of` 等的运行时类（`ReferencePipeline$Head`、
     * `ImmutableCollections$ListN`）不对外开放，方法本身虽是 public，
     * 直接反射仍会被模块系统拒绝；在 `Stream`/`List` 接口上重新解析后，
     * 访问检查针对 public 接口，调用依旧按实现类虚分派。
     */
    private fun accessibleMethod(
        targetClass: Class<*>,
        method: Method,
        name: String,
        arguments: Array<*>
    ): Method {
        if (Modifier.isPublic(method.declaringClass.modifiers)) {
            return method
        }
        for (type in publicSupertypes(targetClass)) {
            val candidate = findMethod(type, name, arguments)
            if (candidate != null && Modifier.isPublic(candidate.declaringClass.modifiers)) {
                return candidate
            }
        }
        return method
    }

    /** public 父类型：先接口后父类，广度优先；包私有类型只作为中转不返回。 */
    private fun publicSupertypes(type: Class<*>): Sequence<Class<*>> = sequence {
        val queue = ArrayDeque<Class<*>>()
        val seen = HashSet<Class<*>>()
        type.interfaces.forEach { queue.addLast(it) }
        type.superclass?.let { queue.addLast(it) }
        while (queue.isNotEmpty()) {
            val next = queue.removeFirst()
            if (!seen.add(next)) {
                continue
            }
            if (Modifier.isPublic(next.modifiers)) {
                yield(next)
            }
            next.interfaces.forEach { queue.addLast(it) }
            next.superclass?.let { queue.addLast(it) }
        }
    }

    private fun typedValue(value: Any?): Any =
        typedValueClass.getConstructor(Any::class.java).newInstance(value)

    /**
     * Result 表达式专属的开箱即用方法。
     *
     * - 集合：`count/sum/average/avg/max/min`、`order/orderDesc`（可传一个或多个字段，按字段顺序逐级比较）、
     *   `orderBy/orderByDesc`、`distinct/distinctBy`（可传一个或多个字段）、`groupBy(字段...)`
     *   （多字段返回逐层嵌套的 Map）、`first/last`、`reverse`、`limit/skip`、
     *   `join`、`flatten`；按字段聚合 `sumBy/averageBy/maxBy/minBy/countBy`；
     *   切分与集合运算 `takeLast/dropLast/elementAt/chunk/union/intersect/difference`；
     * - 文本：截取/补齐/大小写/子串/计数、`drop/dropLast`、命名风格转换、正则
     *   `find/findAll/extract`、`isEmail/isUrl`、`toInt/toLong/toDouble/toDecimal/toBoolean`、
     *   `formatNumber`、`truncate`、`hex`、`sha1`；
     * - 数值：取整 `round/floor/ceil/truncate/roundUp/roundDown`、`clamp/between`、
     *   `toFixed/toPlainString/thousands`、`format`、`percent`、`pow/sqrt/sign/abs/negate`；
     * - 时间：`formatTime`、`toTimestamp`、`toDateString/toDateTimeString/toTimeString`，
     *   同时支持字符串时间、数字时间戳以及 `Date`/`TemporalAccessor` 对象；
     * - 编解码：`toJson/fromJson`、`prettyJson/toJsonPretty`、`base64/base64Decode`、
     *   `urlEncode/urlDecode`；嵌套取值 `jsonPath('a.b[0]')`；
     * - 签名：`md5`、`sha1`、`sha256`。
     *
     * 复杂结果（排序/去重/分组）统一返回 List/Map，便于继续链式取值。
     */
    private fun builtinValue(target: Any?, name: String, arguments: Array<*>): Any? {
        // 同名的集合/文本方法通过目标类型区分：String 不是集合，Map 不会落到文本分支
        val values = if (name in COLLECTION_METHODS) elementsOf(target) else null
        if (values != null) {
            return collectionBuiltin(values, name, arguments)
        }
        if (target is CharSequence && name in TEXT_METHODS) {
            return textBuiltin(target.toString(), name, arguments)
        }
        if (target is Number && name in NUMBER_METHODS) {
            return numberBuiltin(target, name, arguments)
        }
        if (target is Date || target is TemporalAccessor) {
            when (name) {
                "formatTime" -> return formatTime(target, arguments)
                "toTimestamp" -> return timeMillisOf(target, arguments.firstOrNull() as? String)
                "toDateString" -> return formatTime(target, arrayOf("yyyy-MM-dd"))
                "toDateTimeString" -> return formatTime(target, arrayOf("yyyy-MM-dd HH:mm:ss"))
                "toTimeString" -> return formatTime(target, arrayOf("HH:mm:ss"))
            }
        }
        return when (name) {
            "toJson" -> jsonOf(target)
            "fromJson" -> parseJson(requireText(target, name))
            "md5" -> digest("MD5", target)
            "sha256" -> digest("SHA-256", target)
            "sha1" -> digest("SHA-1", target)
            "base64" -> Base64.getEncoder().encodeToString(textOf(target).toByteArray(Charsets.UTF_8))
            "base64Decode" -> String(
                Base64.getDecoder().decode(requireText(target, name)),
                Charsets.UTF_8
            )

            "urlEncode" -> URLEncoder.encode(textOf(target), "UTF-8")
            "urlDecode" -> URLDecoder.decode(requireText(target, name), "UTF-8")
            "prettyJson", "toJsonPretty" -> prettyJsonOf(target)
            "jsonPath" -> jsonPathOf(target, stringArgument(arguments, name))
            else -> NotHandled
        }
    }

    /** 集合/数组/流的内置方法；元素级操作保持原顺序，便于链式继续处理。 */
    private fun collectionBuiltin(values: List<Any?>, name: String, arguments: Array<*>): Any? = when (name) {
        "count" -> values.size
        "sum" -> normalize(sumNumbers(values, name))
        "average", "avg" -> averageOf(values, name)
        "max" -> values.map { numberOf(it, name) }.maxOrNull()?.let(::normalize)
        "min" -> values.map { numberOf(it, name) }.minOrNull()?.let(::normalize)
        "order", "sort" -> orderValues(values, arguments, name, descending = false)
        "orderDesc", "sortDesc" -> orderValues(values, arguments, name, descending = true)

        "distinct", "unique" -> distinctValues(values, arguments, name)
        "groupBy" -> groupValues(values, arguments)
        "first" -> values.firstOrNull()
        "last" -> values.lastOrNull()
        "reverse" -> values.reversed()
        "limit" -> values.take(intArgument(arguments, name))
        "skip" -> values.drop(intArgument(arguments, name))
        "join" -> values.joinToString(arguments.firstOrNull() as? String ?: ",") { textOf(it) }
        "takeLast" -> values.takeLast(intArgument(arguments, name))
        "dropLast" -> values.dropLast(intArgument(arguments, name))
        "elementAt" -> values.getOrNull(intArgument(arguments, name))
        "chunk" -> values.chunked(intArgument(arguments, name).coerceAtLeast(1))
        "sumBy" -> normalize(sumNumbers(fieldValues(values, arguments, name), name))
        "averageBy" -> averageOf(fieldValues(values, arguments, name), name)
        "maxBy" -> maxByField(values, arguments, name, max = true)
        "minBy" -> maxByField(values, arguments, name, max = false)
        "countBy" -> countByField(values, arguments, name)
        "union" -> (values + collectionArgument(arguments, name)).distinctBy(::identityKey)
        "intersect" -> {
            val keys = collectionArgument(arguments, name).map(::identityKey).toSet()
            values.filter { identityKey(it) in keys }.distinctBy(::identityKey)
        }

        "difference" -> {
            val keys = collectionArgument(arguments, name).map(::identityKey).toSet()
            values.filterNot { identityKey(it) in keys }.distinctBy(::identityKey)
        }

        "orderBy" -> orderByField(values, arguments, name, descending = false)
        "orderByDesc" -> orderByField(values, arguments, name, descending = true)
        "distinctBy" -> distinctValues(values, arguments, name)

        "flatten" -> values.flatMap { elementsOf(it) ?: listOf(it) }
        else -> NotHandled
    }

    /** 集合、数组与流的元素列表；其它类型交给“找不到方法”。 */
    private fun elementsOf(target: Any?): List<Any?>? = when {
        target is Stream<*> -> ArrayList<Any?>().also { list -> target.forEach { list += it } }
        target is Iterable<*> -> target.toList()
        target is Array<*> -> target.toList()
        target != null && target.javaClass.isArray ->
            (0 until java.lang.reflect.Array.getLength(target))
                .map { java.lang.reflect.Array.get(target, it) }

        else -> null
    }

    /** 文本内置方法：截取、补齐、转换、格式化与签名。 */
    private fun textBuiltin(text: String, name: String, arguments: Array<*>): Any? = when (name) {
        "take" -> text.take(intArgument(arguments, name))
        "takeLast" -> text.takeLast(intArgument(arguments, name))
        "drop" -> text.drop(intArgument(arguments, name))
        "dropLast" -> text.dropLast(intArgument(arguments, name))
        "padStart" -> padText(text, arguments, name, start = true)
        "padEnd" -> padText(text, arguments, name, start = false)
        "removePrefix" -> text.removePrefix(stringArgument(arguments, name))
        "removeSuffix" -> text.removeSuffix(stringArgument(arguments, name))
        "capitalize" -> text.replaceFirstChar { it.uppercaseChar() }
        "uncapitalize" -> text.replaceFirstChar { it.lowercaseChar() }
        "normalizeSpace" -> normalizeSpace(text)
        "toCamel" -> toCamel(text)
        "toSnake" -> toSnake(text)
        "toKebab" -> toKebab(text)
        "containsIgnoreCase" -> text.contains(stringArgument(arguments, name), ignoreCase = true)
        "startsWithIgnoreCase" -> text.startsWith(stringArgument(arguments, name), ignoreCase = true)
        "endsWithIgnoreCase" -> text.endsWith(stringArgument(arguments, name), ignoreCase = true)
        "find" -> Regex(stringArgument(arguments, name)).find(text)?.value
        "findAll" -> Regex(stringArgument(arguments, name)).findAll(text).map { it.value }.toList()
        "extract" -> extractText(text, arguments, name)
        "isEmail" -> EMAIL_PATTERN.matches(text.trim())
        "isUrl" -> URL_PATTERN.matches(text.trim())
        "reverse" -> text.reversed()
        "substringBefore" -> text.substringBefore(stringArgument(arguments, name))
        "substringAfter" -> text.substringAfter(stringArgument(arguments, name))
        "substringBeforeLast" -> text.substringBeforeLast(stringArgument(arguments, name))
        "substringAfterLast" -> text.substringAfterLast(stringArgument(arguments, name))
        "count" -> countOccurrences(text, stringArgument(arguments, name))
        "toInt" -> text.trim().toIntOrNull()
            ?: throw IllegalStateException("无法把 \"$text\" 转为整数")

        "toLong" -> text.trim().toLongOrNull()
            ?: throw IllegalStateException("无法把 \"$text\" 转为长整数")

        "toDouble" -> text.trim().toDoubleOrNull()
            ?: throw IllegalStateException("无法把 \"$text\" 转为小数")

        "toDecimal" -> text.trim().toBigDecimalOrNull()
            ?: throw IllegalStateException("无法把 \"$text\" 转为数字")

        "toBoolean" -> text.trim().toBooleanStrictOrNull()
            ?: throw IllegalStateException("无法把 \"$text\" 转为布尔值")

        "isNumber" -> text.trim().toBigDecimalOrNull() != null
        "truncate" -> truncateText(text, intArgument(arguments, name))
        "formatNumber" -> formatNumberText(text, stringArgument(arguments, name))
        "formatTime" -> formatTime(text, arguments)
        "toTimestamp" -> toTimestamp(text, arguments)
        "toDateString" -> formatTime(text, arrayOf("yyyy-MM-dd"))
        "toDateTimeString" -> formatTime(text, arrayOf("yyyy-MM-dd HH:mm:ss"))
        "toTimeString" -> formatTime(text, arrayOf("HH:mm:ss"))
        "sha1" -> digest("SHA-1", text)
        "hex" -> hexOf(text)
        else -> NotHandled
    }

    /** 数值内置方法：取整、格式化、百分比与常用数学运算。 */
    private fun numberBuiltin(number: Number, name: String, arguments: Array<*>): Any? {
        val value = numberOf(number, name)
        return when (name) {
            "abs" -> normalize(value.abs())
            "negate" -> normalize(value.negate())
            "round" -> normalize(value.setScale(scaleArgument(arguments) ?: 0, RoundingMode.HALF_UP))
            "floor" -> normalize(value.setScale(0, RoundingMode.FLOOR))
            "ceil" -> normalize(value.setScale(0, RoundingMode.CEILING))
            "truncate" -> normalize(value.setScale(0, RoundingMode.DOWN))
            "toFixed" -> value.setScale(scaleArgument(arguments) ?: 2, RoundingMode.HALF_UP)
                .toPlainString()

            "format" -> decimalFormat(arguments.firstOrNull() as? String ?: "#,##0.##")
                .format(value)

            "percent" -> percentOf(value, scaleArgument(arguments) ?: 2)
            "pow" -> normalize(
                BigDecimal.valueOf(Math.pow(value.toDouble(), intArgument(arguments, name).toDouble()))
            )

            "sqrt" -> normalize(BigDecimal.valueOf(Math.sqrt(value.toDouble())))
            "sign" -> value.signum()
            "roundUp" -> normalize(
                value.setScale(scaleArgument(arguments) ?: 0, RoundingMode.CEILING)
            )

            "roundDown" -> normalize(
                value.setScale(scaleArgument(arguments) ?: 0, RoundingMode.FLOOR)
            )

            "clamp" -> normalize(
                value.max(numberOf(arguments.getOrNull(0), name))
                    .min(numberOf(arguments.getOrNull(1), name))
            )

            "between" -> value >= numberOf(arguments.getOrNull(0), name) &&
                value <= numberOf(arguments.getOrNull(1), name)

            "isInteger" -> value.stripTrailingZeros().scale() <= 0
            "toPlainString" -> value.toPlainString()
            "thousands" -> decimalFormat("#,##0.##").format(value)
            "formatTime" -> formatTime(value.toLong(), arguments)
            "toTimestamp" -> value.toLong()
            "toDateString" -> formatTime(value.toLong(), arrayOf("yyyy-MM-dd"))
            "toDateTimeString" -> formatTime(value.toLong(), arrayOf("yyyy-MM-dd HH:mm:ss"))
            "toTimeString" -> formatTime(value.toLong(), arrayOf("HH:mm:ss"))
            else -> NotHandled
        }
    }

    /** `formatTime(pattern[, inputPattern])`：字符串按常见格式或指定格式解析，数字按时间戳。 */
    private fun formatTime(value: Any?, arguments: Array<*>): String {
        val outputPattern = arguments.firstOrNull() as? String
            ?: throw IllegalStateException(
                "formatTime() 需要输出格式，例如 formatTime('yyyy-MM-dd HH:mm:ss')"
            )
        val millis = timeMillisOf(value, arguments.getOrNull(1) as? String)
        return Instant.ofEpochMilli(millis)
            .atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern(outputPattern))
    }

    private fun toTimestamp(value: Any?, arguments: Array<*>): Long =
        timeMillisOf(value, arguments.firstOrNull() as? String)

    private fun timeMillisOf(value: Any?, inputPattern: String?): Long = when (value) {
        is Number -> epochMillis(value.toLong())
        is CharSequence -> parseTimeText(value.toString(), inputPattern)
        is Date -> value.time
        is TemporalAccessor -> temporalMillis(value)
        else -> throw IllegalStateException(
            "无法把 ${value?.javaClass?.name ?: "null"} 当作时间处理"
        )
    }

    /** `java.time` 时间对象转毫秒；日期按当天 0 点，时间按今天。 */
    private fun temporalMillis(value: TemporalAccessor): Long = when (value) {
        is Instant -> value.toEpochMilli()
        is LocalDateTime -> value.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        is LocalDate -> value.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        is java.time.ZonedDateTime -> value.toInstant().toEpochMilli()
        is java.time.OffsetDateTime -> value.toInstant().toEpochMilli()
        is java.time.LocalTime -> LocalDate.now().atTime(value)
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

        else -> throw IllegalStateException("无法把 ${value.javaClass.name} 当作时间处理")
    }

    /** 10 位数字按秒级时间戳处理，其余（13 位）按毫秒。 */
    private fun epochMillis(raw: Long): Long =
        if (raw in 1_000_000_000L..9_999_999_999L) raw * 1000 else raw

    private fun parseTimeText(text: String, inputPattern: String?): Long {
        val trimmed = text.trim()
        trimmed.toLongOrNull()?.let { return epochMillis(it) }
        if (inputPattern != null) {
            return parseTimeWith(trimmed, inputPattern)
        }
        runCatching { Instant.parse(trimmed) }.getOrNull()?.let { return it.toEpochMilli() }
        for (pattern in TIME_PATTERNS) {
            runCatching { parseTimeWith(trimmed, pattern) }.getOrNull()?.let { return it }
        }
        throw IllegalStateException("无法识别的时间文本：$text")
    }

    private fun parseTimeWith(text: String, pattern: String): Long {
        val formatter = DateTimeFormatter.ofPattern(pattern)
        runCatching { LocalDateTime.parse(text, formatter) }.getOrNull()?.let {
            return it.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        }
        return LocalDate.parse(text, formatter)
            .atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
    }

    private fun averageOf(values: List<Any?>, method: String): Any? {
        if (values.isEmpty()) {
            return null
        }
        return sumNumbers(values, method)
            .divide(BigDecimal(values.size), 10, RoundingMode.HALF_UP)
            .stripTrailingZeros()
            .toDouble()
    }

    /** 排序比较：数值按大小，其它按文本；null 固定排最后。 */
    private fun compareValues(left: Any?, right: Any?): Int {
        if (left === right) {
            return 0
        }
        if (left == null) {
            return 1
        }
        if (right == null) {
            return -1
        }
        if (left is Number && right is Number) {
            return numberOf(left, "order").compareTo(numberOf(right, "order"))
        }
        return textOf(left).compareTo(textOf(right))
    }

    /** 去重键：转成 JsonElement 比较，Map 字段顺序不同也视为同一个值。 */
    private fun identityKey(value: Any?): Any =
        runCatching { gson.toJsonTree(value) }.getOrNull() ?: value.toString()

    /** 按对象字段分组：单字段返回 `{key: [...]}`，多字段逐层嵌套。 */
    private fun groupValues(values: List<Any?>, arguments: Array<*>): Any {
        val fields = stringArguments(arguments, "groupBy")
        if (fields.isEmpty()) {
            throw IllegalStateException("groupBy() 需要至少一个字段名，例如 groupBy('type')")
        }
        return groupByFields(values, fields, 0)
    }

    private fun groupByFields(
        values: List<Any?>,
        fields: List<String>,
        index: Int
    ): Map<String, Any> {
        val field = fields[index]
        val groups = LinkedHashMap<String, MutableList<Any?>>()
        for (value in values) {
            val map = value as? Map<*, *>
                ?: throw IllegalStateException(
                    "groupBy() 要求元素是 JSON 对象，实际含 ${value?.javaClass?.name ?: "null"}"
                )
            val key = map[field]?.toString() ?: "null"
            groups.getOrPut(key) { ArrayList() }.add(value)
        }
        if (index == fields.lastIndex) {
            return groups
        }
        return groups.mapValuesTo(LinkedHashMap()) { (_, group) ->
            groupByFields(group, fields, index + 1)
        }
    }

    /** 排序：无字段时按元素自身，指定字段时按字段顺序逐级比较。 */
    private fun orderValues(
        values: List<Any?>,
        arguments: Array<*>,
        method: String,
        descending: Boolean
    ): List<Any?> {
        val fields = stringArguments(arguments, method)
        return values.sortedWith { left, right ->
            val result = if (fields.isEmpty()) {
                compareValues(left, right)
            } else {
                compareFields(left, right, fields, method)
            }
            if (descending) -result else result
        }
    }

    private fun compareFields(
        left: Any?,
        right: Any?,
        fields: List<String>,
        method: String
    ): Int {
        for (field in fields) {
            val result = compareValues(
                fieldValue(left, field, method),
                fieldValue(right, field, method)
            )
            if (result != 0) {
                return result
            }
        }
        return 0
    }

    /** 去重：无字段时按整体结构，指定字段时按字段值组合。 */
    private fun distinctValues(
        values: List<Any?>,
        arguments: Array<*>,
        method: String
    ): List<Any?> {
        val fields = stringArguments(arguments, method)
        return if (fields.isEmpty()) {
            values.distinctBy(::identityKey)
        } else {
            values.distinctBy { fieldKey(it, fields, method) }
        }
    }

    private fun fieldKey(value: Any?, fields: List<String>, method: String): List<Any> =
        fields.map { identityKey(fieldValue(value, it, method)) }

    /** 字段名参数列表：顺序即比较优先级；允许为空。 */
    private fun stringArguments(arguments: Array<*>, method: String): List<String> =
        arguments.map {
            it as? String ?: throw IllegalStateException(
                "$method() 的字段名参数必须是字符串，实际为 ${it?.javaClass?.name ?: "null"}"
            )
        }

    /** 按对象字段排序：`records.orderBy('id')`；支持多个字段，字段缺失视为 null 排最后。 */
    private fun orderByField(
        values: List<Any?>,
        arguments: Array<*>,
        method: String,
        descending: Boolean
    ): List<Any?> = orderValues(values, arguments, method, descending)

    private fun fieldValue(value: Any?, field: String, method: String): Any? {
        val map = value as? Map<*, *>
            ?: throw IllegalStateException(
                "$method() 要求元素是 JSON 对象，实际含 ${value?.javaClass?.name ?: "null"}"
            )
        return map[field]
    }

    private fun intArgument(arguments: Array<*>, method: String): Int =
        (arguments.firstOrNull() as? Number)?.toInt()
            ?: throw IllegalStateException("$method() 需要一个整数参数")

    private fun scaleArgument(arguments: Array<*>): Int? =
        (arguments.firstOrNull() as? Number)?.toInt()

    private fun stringArgument(arguments: Array<*>, method: String): String =
        arguments.firstOrNull() as? String
            ?: throw IllegalStateException("$method() 需要一个字符串参数")

    private fun padText(text: String, arguments: Array<*>, method: String, start: Boolean): String {
        val target = intArgument(arguments, method)
        val pad = arguments.getOrNull(1) as? String ?: " "
        if (text.length >= target || pad.isEmpty()) {
            return text
        }
        val missing = target - text.length
        val builder = StringBuilder()
        while (builder.length < missing) {
            builder.append(pad)
        }
        val padding = builder.substring(0, missing)
        return if (start) padding + text else text + padding
    }

    private fun countOccurrences(text: String, sub: String): Int {
        if (sub.isEmpty()) {
            return 0
        }
        var count = 0
        var index = text.indexOf(sub)
        while (index >= 0) {
            count++
            index = text.indexOf(sub, index + sub.length)
        }
        return count
    }

    private fun truncateText(text: String, maxLength: Int): String =
        if (text.length <= maxLength) text else text.take(maxLength) + "..."

    /** 空白归一：去掉首尾并把连续空白压成一个空格。 */
    private fun normalizeSpace(text: String): String = text.trim().replace(Regex("\\s+"), " ")

    /** 单词拆分：下划线/中划线/空白分隔，且在小写转大写处断开。 */
    private fun wordsOf(text: String): List<String> =
        text.split(Regex("[^A-Za-z0-9]+|(?<=[a-z0-9])(?=[A-Z])")).filter { it.isNotEmpty() }

    private fun toCamel(text: String): String {
        val words = wordsOf(text)
        if (words.isEmpty()) {
            return text
        }
        return words.first().lowercase() + words.drop(1).joinToString("") {
            it.lowercase().replaceFirstChar { char -> char.uppercaseChar() }
        }
    }

    private fun toSnake(text: String): String = wordsOf(text).joinToString("_") { it.lowercase() }

    private fun toKebab(text: String): String = wordsOf(text).joinToString("-") { it.lowercase() }

    /** 正则提取：默认取第一个捕获组，没有捕获组或指定 0 时取整个匹配。 */
    private fun extractText(text: String, arguments: Array<*>, method: String): String? {
        val match = Regex(stringArgument(arguments, method)).find(text) ?: return null
        val group = (arguments.getOrNull(1) as? Number)?.toInt() ?: 1
        return match.groupValues.getOrNull(group) ?: match.value
    }

    private fun formatNumberText(text: String, pattern: String): String {
        val value = text.trim().toBigDecimalOrNull()
            ?: throw IllegalStateException("formatNumber() 要求字符串是数字，实际为 \"$text\"")
        return decimalFormat(pattern).format(value)
    }

    private fun decimalFormat(pattern: String): DecimalFormat = DecimalFormat(pattern).apply {
        roundingMode = RoundingMode.HALF_UP
    }

    private fun percentOf(value: BigDecimal, scale: Int): String =
        value.multiply(BigDecimal(100))
            .setScale(scale, RoundingMode.HALF_UP)
            .stripTrailingZeros()
            .toPlainString() + "%"

    private fun hexOf(text: String): String =
        text.toByteArray(Charsets.UTF_8).joinToString("") { "%02x".format(it.toInt() and 0xff) }

    /** 按 `a.b[0].c` / `$.a.b` 路径取 JSON 值；字符串先按 JSON 解析。 */
    private fun jsonPathOf(target: Any?, path: String): Any? {
        val root = when (target) {
            is CharSequence -> runCatching { JsonParser.parseString(target.toString()) }
                .getOrElse {
                    throw IllegalStateException("jsonPath() 要求合法的 JSON 文本：${it.message}")
                }

            else -> gson.toJsonTree(target)
        }
        var current: JsonElement? = root
        for (token in jsonPathTokens(path)) {
            current = when (token) {
                is Int -> current?.takeIf { it.isJsonArray }
                    ?.asJsonArray
                    ?.takeIf { token in 0 until it.size() }
                    ?.get(token)
                else -> current?.takeIf { it.isJsonObject }?.asJsonObject?.get(token as String)
            }
        }
        return current?.let { gson.fromJson(it, Any::class.java) }
    }

    /** 路径分词：支持 `$` 前缀、`.name`、`['name']` 与 `[0]`。 */
    private fun jsonPathTokens(path: String): List<Any> {
        val text = path.trim()
        val tokens = ArrayList<Any>()
        var index = if (text.startsWith("$")) 1 else 0
        while (index < text.length) {
            when (text[index]) {
                '.' -> index++
                '[' -> {
                    val end = text.indexOf(']', index)
                    if (end < 0) {
                        throw IllegalStateException("jsonPath() 路径缺少 ']'：$path")
                    }
                    val raw = text.substring(index + 1, end).trim().trim('\'', '"')
                    tokens += raw.toIntOrNull() ?: raw
                    index = end + 1
                }

                else -> {
                    val start = index
                    while (index < text.length && text[index] != '.' && text[index] != '[') {
                        index++
                    }
                    tokens += text.substring(start, index)
                }
            }
        }
        return tokens
    }

    /** 美化 JSON；字符串先按 JSON 解析，解析失败时按普通字符串输出。 */
    private fun prettyJsonOf(value: Any?): String = try {
        val element = if (value is CharSequence) {
            runCatching { JsonParser.parseString(value.toString()) }.getOrNull()
                ?: gson.toJsonTree(value.toString())
        } else {
            gson.toJsonTree(value)
        }
        prettyGson.toJson(element)
    } catch (e: Throwable) {
        textOf(value)
    }

    /** 集合参数：支持内联列表 `{'a', 'b'}`、数组与流。 */
    private fun collectionArgument(arguments: Array<*>, method: String): List<Any?> =
        elementsOf(arguments.firstOrNull())
            ?: throw IllegalStateException("$method() 需要一个集合参数，例如 $method({'a', 'b'})")

    private fun fieldValues(values: List<Any?>, arguments: Array<*>, method: String): List<Any?> {
        val field = stringArgument(arguments, method)
        return values.map { fieldValue(it, field, method) }
    }

    /** 按字段取最值：返回原始元素，字段值按数值或文本比较。 */
    private fun maxByField(
        values: List<Any?>,
        arguments: Array<*>,
        method: String,
        max: Boolean
    ): Any? {
        val field = stringArgument(arguments, method)
        val comparator = Comparator<Any?> { left, right ->
            compareValues(fieldValue(left, field, method), fieldValue(right, field, method))
        }
        return if (max) values.maxWithOrNull(comparator) else values.minWithOrNull(comparator)
    }

    /** 按字段计数：保持字段值首次出现的顺序，缺失字段计为 `null`。 */
    private fun countByField(
        values: List<Any?>,
        arguments: Array<*>,
        method: String
    ): Map<String, Int> {
        val field = stringArgument(arguments, method)
        val counts = LinkedHashMap<String, Int>()
        for (value in values) {
            val key = fieldValue(value, field, method)?.toString() ?: "null"
            counts[key] = (counts[key] ?: 0) + 1
        }
        return counts
    }

    /** 序列化为 JSON；无法序列化时退化为 `toString()`，与结果展示保持一致。 */
    private fun jsonOf(value: Any?): String = try {
        gson.toJson(value)
    } catch (e: Throwable) {
        value.toString()
    }

    private fun parseJson(text: String): Any? = try {
        gson.fromJson(text, Any::class.java)
    } catch (e: Throwable) {
        throw IllegalStateException("JSON 反序列化失败：${e.message ?: e.javaClass.name}")
    }

    /** 签名/编码的输入文本：字符串原样，其它值先转 JSON。 */
    private fun textOf(value: Any?): String = when (value) {
        null -> "null"
        is CharSequence -> value.toString()
        else -> jsonOf(value)
    }

    private fun requireText(target: Any?, method: String): String = when (target) {
        is CharSequence -> target.toString()
        else -> throw IllegalStateException(
            "$method() 只能用于字符串，实际为 ${target?.javaClass?.name ?: "null"}"
        )
    }

    private fun digest(algorithm: String, value: Any?): String =
        MessageDigest.getInstance(algorithm)
            .digest(textOf(value).toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun sumNumbers(values: List<Any?>, method: String): BigDecimal =
        values.fold(BigDecimal.ZERO) { total, value -> total.add(numberOf(value, method)) }

    private fun numberOf(value: Any?, method: String): BigDecimal = when (value) {
        is BigDecimal -> value
        is BigInteger -> BigDecimal(value)
        is Byte, is Short, is Int, is Long -> BigDecimal((value as Number).toLong())
        is Float, is Double -> BigDecimal(value.toString())
        is Number -> BigDecimal(value.toString())
        else -> throw IllegalStateException(
            "$method() 要求元素都是数值，实际含 ${value?.javaClass?.name ?: "null"}"
        )
    }

    /** 整数结果还原成 Int/Long，避免求和后显示成 `20.0`。 */
    private fun normalize(value: BigDecimal): Any {
        val stripped = value.stripTrailingZeros()
        if (stripped.scale() > 0) {
            return stripped.toDouble()
        }
        val integer = stripped.toBigIntegerExact()
        return when {
            integer.bitLength() < 32 -> integer.toInt()
            integer.bitLength() < 64 -> integer.toLong()
            else -> integer
        }
    }

    private fun findMethod(targetClass: Class<*>, name: String, arguments: Array<*>): Method? {
        val candidates = targetClass.methods.filter { it.name == name }
        if (candidates.isEmpty()) {
            return null
        }
        if (arguments.isEmpty()) {
            // 零实参只能是零参数方法：回退到任意同名重载会误中
            // `Stream.max(Comparator)` 这类方法，调用时必然失败
            return candidates.firstOrNull { it.parameterCount == 0 }
        }
        val exact = candidates.firstOrNull { method ->
            val parameters = method.parameterTypes
            parameters.size == arguments.size &&
                parameters.indices.all { index ->
                    boxed(parameters[index]).isAssignableFrom(boxed(argumentClass(arguments[index])))
                }
        }
        return exact
            ?: candidates.firstOrNull { method -> matchesVarArgs(method, arguments) }
            ?: candidates.firstOrNull { it.parameterCount == arguments.size }
    }

    /** 可变参数方法：固定参数逐个匹配，剩余实参可以放入末尾数组。 */
    private fun matchesVarArgs(method: Method, arguments: Array<*>): Boolean {
        if (!method.isVarArgs || arguments.size < method.parameterCount - 1) {
            return false
        }
        val fixed = method.parameterTypes.dropLast(1)
        if (!fixed.withIndex().all { (index, parameter) ->
                boxed(parameter).isAssignableFrom(boxed(argumentClass(arguments[index])))
            }
        ) {
            return false
        }
        val component = boxed(method.parameterTypes.last().componentType)
        return arguments.drop(fixed.size).all { value ->
            component.isAssignableFrom(boxed(argumentClass(value)))
        }
    }

    /** 把多余的实参打包进末尾的数组参数。 */
    private fun packVarArgs(method: Method, arguments: Array<*>): Array<Any?> {
        val fixedCount = method.parameterCount - 1
        if (arguments.size < fixedCount) {
            return arguments.toList().toTypedArray()
        }
        val component = method.parameterTypes.last().componentType
        val rest = arguments.drop(fixedCount)
        val array = java.lang.reflect.Array.newInstance(component, rest.size)
        rest.forEachIndexed { index, value -> java.lang.reflect.Array.set(array, index, value) }
        return (arguments.take(fixedCount) + array).toTypedArray()
    }

    private fun argumentClass(value: Any?): Class<*> = value?.javaClass ?: Any::class.java

    private fun boxed(type: Class<*>): Class<*> = when (type) {
        java.lang.Boolean.TYPE -> java.lang.Boolean::class.java
        java.lang.Byte.TYPE -> java.lang.Byte::class.java
        java.lang.Character.TYPE -> java.lang.Character::class.java
        java.lang.Short.TYPE -> java.lang.Short::class.java
        java.lang.Integer.TYPE -> java.lang.Integer::class.java
        java.lang.Long.TYPE -> java.lang.Long::class.java
        java.lang.Float.TYPE -> java.lang.Float::class.java
        java.lang.Double.TYPE -> java.lang.Double::class.java
        java.lang.Void.TYPE -> java.lang.Void::class.java
        else -> type
    }

    private fun proxyDefault(proxy: Any, method: Method, args: Array<Any?>?): Any? = when (method.name) {
        "equals" -> proxy === args?.getOrNull(0)
        "hashCode" -> System.identityHashCode(proxy)
        "toString" -> "SpelEvaluatorProxy"
        else -> null
    }

    private fun loadClass(name: String): Class<*> =
        Class.forName(name, false, loader)

    private companion object {
        /** 聚合未命中的哨兵：与“结果是 null”区分。 */
        private val NotHandled = Any()

        private val AGGREGATE_METHODS = setOf("sum", "average", "avg", "max", "min")

        /** 作用于集合/数组/流的内置方法；其余内置方法作用于任意值。 */
        private val COLLECTION_METHODS = AGGREGATE_METHODS + setOf(
            "count", "order", "orderDesc", "sort", "sortDesc",
            "distinct", "unique", "groupBy",
            "first", "last", "reverse", "limit", "skip", "join",
            "orderBy", "orderByDesc", "distinctBy", "flatten",
            "takeLast", "dropLast", "elementAt", "chunk",
            "sumBy", "averageBy", "maxBy", "minBy", "countBy",
            "union", "intersect", "difference"
        )

        /** 文本内置方法：目标必须是 CharSequence。 */
        private val TEXT_METHODS = setOf(
            "take", "takeLast", "drop", "dropLast", "padStart", "padEnd",
            "removePrefix", "removeSuffix", "capitalize", "uncapitalize", "normalizeSpace",
            "toCamel", "toSnake", "toKebab", "containsIgnoreCase", "startsWithIgnoreCase",
            "endsWithIgnoreCase", "find", "findAll", "extract", "isEmail", "isUrl",
            "reverse", "substringBefore", "substringAfter", "substringBeforeLast",
            "substringAfterLast", "count", "toInt", "toLong", "toDouble", "toDecimal",
            "toBoolean", "isNumber", "truncate", "formatNumber", "formatTime", "toTimestamp",
            "toDateString", "toDateTimeString", "toTimeString", "sha1", "hex"
        )

        /** 数值内置方法：目标必须是 Number。 */
        private val NUMBER_METHODS = setOf(
            "round", "floor", "ceil", "truncate", "roundUp", "roundDown",
            "abs", "negate", "clamp", "between", "isInteger", "toPlainString", "thousands",
            "toFixed", "format", "percent", "pow", "sqrt", "sign",
            "formatTime", "toTimestamp", "toDateString", "toDateTimeString", "toTimeString"
        )

        /** 常用正则校验；保持与业务无关的通用语义。 */
        private val EMAIL_PATTERN = Regex("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$")
        private val URL_PATTERN = Regex(
            "^(https?|ftp)://[^\\s/$.?#].[^\\s]*$",
            RegexOption.IGNORE_CASE
        )

        /** 字符串时间的默认解析格式：覆盖常见日期与日期时间写法。 */
        private val TIME_PATTERNS = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSS",
            "yyyy-MM-dd'T'HH:mm:ss",
            "yyyy-MM-dd HH:mm:ss.SSS",
            "yyyy-MM-dd HH:mm:ss",
            "yyyy-MM-dd HH:mm",
            "yyyy-MM-dd",
            "yyyy/MM/dd HH:mm:ss",
            "yyyy/MM/dd",
            "yyyyMMddHHmmss",
            "yyyyMMdd"
        )
    }
}
