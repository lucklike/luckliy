package com.luckyframework.idea.debug.invoke

import com.google.gson.JsonElement
import com.google.gson.JsonParser
import java.math.BigDecimal
import java.math.BigInteger
import java.util.Base64

/**
 * 参数值的本地校验：类型转换 + JSR-380/Hibernate Validator 约束。
 *
 * 插件进程不加载用户类型与校验实现，按 [DebugParameter] 里的类型标签与
 * 注解快照求值。表单、JSON、Label 三种输入共用同一套规则，保证同一份值
 * 在不同模式下得到一致的错误文案。
 */
object DebugParameterValidator {

    /**
     * 一条字段级错误。
     *
     * [jsonPath] 是从整段 JSON 根开始的路径（对象字段名，列表/数组用下标），
     * JSON 模式据此把错误提示挂到对应字段行尾；表单模式只用 [message]。
     */
    data class Issue(
        val parameterIndex: Int,
        val jsonPath: List<String>,
        val message: String
    )

    /** 表单/Label Simple 的单个输入：返回第一条错误，合法时返回 null。 */
    fun validateText(text: String, parameter: DebugParameter): String? {
        if (parameter.kind == DebugParameterKind.CODE ||
            parameter.kind == DebugParameterKind.UNSUPPORTED
        ) {
            return null
        }
        if (parameter.kind == DebugParameterKind.STRING) {
            // 顶层字符串留空编码为空串；对象字段留空会被省略，按 null 处理
            return rulesError(parameter, text, isNull = !parameter.required && text.isEmpty())
        }
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            if (parameter.required) {
                return "不能为空"
            }
            return rulesError(parameter, null, isNull = true)
        }
        typeErrorOf(trimmed, parameter)?.let { return valuePrefix(trimmed) + it }
        if (parameter.kind == DebugParameterKind.LIST ||
            parameter.kind == DebugParameterKind.MAP ||
            parameter.kind == DebugParameterKind.OBJECT
        ) {
            val element = parseOrNull(trimmed) ?: return "不是合法 JSON"
            val issues = mutableListOf<Issue>()
            validateValue(element, parameter, listOf(parameter.name), issues)
            return issues.firstOrNull()?.let { issue ->
                val relative = issue.jsonPath.drop(1).joinToString(".")
                if (relative.isEmpty()) issue.message else "$relative：${issue.message}"
            }
        }
        return rulesError(parameter, trimmed, isNull = false)
    }

    /** JSON 模式整段文本；解析失败返回空列表，语法错误由编辑器单独提示。 */
    fun validateJson(text: String, parameters: List<DebugParameter>): List<Issue> {
        val root = parseOrNull(DebugArgumentCodec.stripComments(text)) ?: return emptyList()
        val issues = mutableListOf<Issue>()
        when {
            root.isJsonObject -> parameters.forEach { parameter ->
                validateValue(
                    root.asJsonObject.get(parameter.name),
                    parameter,
                    listOf(parameter.name),
                    issues
                )
            }

            root.isJsonArray && root.asJsonArray.size() == parameters.size ->
                parameters.forEachIndexed { index, parameter ->
                    validateValue(
                        root.asJsonArray[index],
                        parameter,
                        listOf(index.toString()),
                        issues
                    )
                }
        }
        return issues
    }

    /** Label JSON 单参数文本。 */
    fun validateJsonValueText(text: String, parameter: DebugParameter): List<Issue> {
        if (parameter.kind == DebugParameterKind.CODE) {
            return emptyList()
        }
        val element = parseOrNull(DebugArgumentCodec.stripComments(text)) ?: return emptyList()
        val issues = mutableListOf<Issue>()
        validateValue(element, parameter, listOf(parameter.name), issues)
        return issues
    }

    private fun validateValue(
        value: JsonElement?,
        parameter: DebugParameter,
        path: List<String>,
        issues: MutableList<Issue>
    ) {
        if (parameter.kind == DebugParameterKind.CODE ||
            parameter.kind == DebugParameterKind.UNSUPPORTED
        ) {
            return
        }
        if (value == null || value.isJsonNull) {
            // 顶层字符串缺失/为 null 时编码器补空串；对象字段保留 null
            val treatAsEmptyString = parameter.kind == DebugParameterKind.STRING && parameter.required
            if (treatAsEmptyString) {
                rulesError(parameter, "", isNull = false)
                    ?.let { issues.add(issue(parameter, path, it)) }
            } else {
                val message = if (parameter.required) "不能为空"
                else rulesError(parameter, null, isNull = true)
                message?.let { issues.add(issue(parameter, path, it)) }
            }
            return
        }
        when (parameter.kind) {
            DebugParameterKind.LIST -> {
                if (!value.isJsonArray) {
                    issues.add(issue(parameter, path, "必须是 JSON 数组"))
                    return
                }
                val size = value.asJsonArray.size()
                rulesError(parameter, null, isNull = false, containerSize = size)
                    ?.let { issues.add(issue(parameter, path, it)) }
                parameter.element?.let { element ->
                    value.asJsonArray.forEachIndexed { index, item ->
                        validateValue(item, element, path + index.toString(), issues)
                    }
                }
            }

            DebugParameterKind.MAP -> {
                if (!value.isJsonObject) {
                    issues.add(issue(parameter, path, "必须是 JSON 对象"))
                    return
                }
                val size = value.asJsonObject.size()
                rulesError(parameter, null, isNull = false, containerSize = size)
                    ?.let { issues.add(issue(parameter, path, it)) }
                parameter.mapValue?.let { mapValue ->
                    for ((key, item) in value.asJsonObject.entrySet()) {
                        validateValue(item, mapValue, path + key, issues)
                    }
                }
            }

            DebugParameterKind.OBJECT -> {
                if (!value.isJsonObject) {
                    issues.add(issue(parameter, path, "必须是 JSON 对象"))
                    return
                }
                rulesError(parameter, null, isNull = false)
                    ?.let { issues.add(issue(parameter, path, it)) }
                val obj = value.asJsonObject
                for (field in parameter.fields) {
                    validateValue(obj.get(field.name), field, path + field.name, issues)
                }
            }

            else -> {
                if (!value.isJsonPrimitive) {
                    issues.add(issue(parameter, path, jsonTypeExpectation(parameter)))
                    return
                }
                val text = value.asString
                typeErrorOf(text.trim(), parameter)?.let {
                    issues.add(issue(parameter, path, valuePrefix(text) + it))
                    return
                }
                rulesError(parameter, text, isNull = false)
                    ?.let { issues.add(issue(parameter, path, it)) }
            }
        }
    }

    private fun issue(parameter: DebugParameter, path: List<String>, message: String) =
        Issue(parameter.index, path, message)

    /** 类型层面的转换校验；容器在 [validateValue] 中按 JSON 形状检查。 */
    private fun typeErrorOf(text: String, parameter: DebugParameter): String? = when (parameter.kind) {
        DebugParameterKind.STRING,
        DebugParameterKind.FILE,
        DebugParameterKind.CODE,
        DebugParameterKind.UNSUPPORTED,
        DebugParameterKind.LIST,
        DebugParameterKind.MAP,
        DebugParameterKind.OBJECT -> null

        DebugParameterKind.BOOLEAN ->
            if (text.lowercase() in setOf("true", "false")) null else "不是合法布尔值"

        DebugParameterKind.INT -> {
            val value = text.toLongOrNull()
            val bounds = intBoundsOf(parameter)
            when {
                value == null -> "不是合法整数"
                value !in bounds -> "超出 ${parameter.simpleTypeName} 的取值范围"
                else -> null
            }
        }

        DebugParameterKind.LONG ->
            if (text.toLongOrNull() == null) "不是合法长整数" else null

        DebugParameterKind.DOUBLE -> {
            val special = text in setOf("NaN", "Infinity", "-Infinity")
            if (!special && text.toDoubleOrNull() == null) "不是合法浮点数" else null
        }

        DebugParameterKind.CHAR ->
            if (text.length != 1) "不是单个字符" else null

        DebugParameterKind.DECIMAL ->
            if (text.toBigDecimalOrNull() == null) "不是合法小数" else null

        DebugParameterKind.BIGINT ->
            if (text.toBigIntegerOrNull() == null) "不是合法大整数" else null

        DebugParameterKind.ENUM ->
            if (parameter.enumConstants.isNotEmpty() && text !in parameter.enumConstants) {
                "不是有效的枚举值"
            } else {
                null
            }

        DebugParameterKind.BYTES ->
            if (runCatching { Base64.getDecoder().decode(text) }.isSuccess) null else "不是合法 Base64"
    }

    /** INT 统一承载 byte/short/int，按声明类型收窄取值范围。 */
    private fun intBoundsOf(parameter: DebugParameter): LongRange = when (parameter.displayTypeName) {
        "byte", "java.lang.Byte" -> Byte.MIN_VALUE.toLong()..Byte.MAX_VALUE.toLong()
        "short", "java.lang.Short" -> Short.MIN_VALUE.toLong()..Short.MAX_VALUE.toLong()
        else -> Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()
    }

    private fun jsonTypeExpectation(parameter: DebugParameter): String = when (parameter.kind) {
        DebugParameterKind.BOOLEAN -> "必须是布尔值"
        DebugParameterKind.INT,
        DebugParameterKind.LONG,
        DebugParameterKind.DOUBLE,
        DebugParameterKind.DECIMAL,
        DebugParameterKind.BIGINT -> "必须是数字"
        else -> "必须是字符串"
    }

    /**
     * JSR-380 / Hibernate 约束求值。
     *
     * [value] 是原始文本（字符串/数字字面量），[isNull] 表示表单留空或 JSON
     * null/缺失，[containerSize] 为列表/Map 的元素个数。类型错误已经提前
     * 返回，这里不再重复判断能否转换。
     */
    private fun rulesError(
        parameter: DebugParameter,
        value: String?,
        isNull: Boolean,
        containerSize: Int? = null
    ): String? {
        for (rule in parameter.validationRules) {
            val error = when (rule.kind) {
                DebugValidationKind.NOT_NULL ->
                    if (isNull) "不能为空" else null

                DebugValidationKind.NOT_EMPTY ->
                    when {
                        isNull -> "不能为空"
                        containerSize != null && containerSize == 0 -> "不能为空"
                        containerSize == null && value != null && value.isEmpty() -> "不能为空"
                        else -> null
                    }

                DebugValidationKind.NOT_BLANK ->
                    if (isNull || value.isNullOrBlank()) "不能为空白" else null

                DebugValidationKind.SIZE -> sizeError(rule, containerSize ?: value?.length)
                DebugValidationKind.LENGTH ->
                    if (isNull) null else boundsError(rule, value?.length ?: 0, "长度")
                DebugValidationKind.MIN -> decimalCompareError(rule, value, "value") { cmp ->
                    if (cmp < 0) "不能小于 ${rule.attributes["value"]}" else null
                }
                DebugValidationKind.MAX -> decimalCompareError(rule, value, "value") { cmp ->
                    if (cmp > 0) "不能大于 ${rule.attributes["value"]}" else null
                }
                DebugValidationKind.DECIMAL_MIN -> decimalCompareError(rule, value, "value") { cmp ->
                    val inclusive = rule.booleanAttribute("inclusive", true)
                    if (cmp < 0 || (!inclusive && cmp == 0)) {
                        "必须${if (inclusive) "大于等于" else "大于"} ${rule.attributes["value"]}"
                    } else null
                }
                DebugValidationKind.DECIMAL_MAX -> decimalCompareError(rule, value, "value") { cmp ->
                    val inclusive = rule.booleanAttribute("inclusive", true)
                    if (cmp > 0 || (!inclusive && cmp == 0)) {
                        "必须${if (inclusive) "小于等于" else "小于"} ${rule.attributes["value"]}"
                    } else null
                }
                DebugValidationKind.POSITIVE ->
                    if (signumOrNull(value)?.let { it <= 0 } == true) "必须大于 0" else null

                DebugValidationKind.POSITIVE_OR_ZERO ->
                    if (signumOrNull(value)?.let { it < 0 } == true) "必须大于等于 0" else null

                DebugValidationKind.NEGATIVE ->
                    if (signumOrNull(value)?.let { it >= 0 } == true) "必须小于 0" else null

                DebugValidationKind.NEGATIVE_OR_ZERO ->
                    if (signumOrNull(value)?.let { it > 0 } == true) "必须小于等于 0" else null

                DebugValidationKind.DIGITS -> digitsError(rule, value)
                DebugValidationKind.PATTERN -> patternError(rule, value)
                // 空串按“未填写”处理：参数模块直接提示，而不是像运行期校验器那样放过空值
                DebugValidationKind.EMAIL ->
                    if (value != null && (value.isEmpty() || !EMAIL_REGEX.matches(value))) {
                        "不是合法的邮箱地址"
                    } else null

                DebugValidationKind.RANGE -> rangeError(rule, value)
            }
            if (error != null) {
                // 只有格式/邮箱这类"值本身有问题"的提示回显输入；
                // 范围、长度、非空等提示带上"0不能大于-2"会很别扭。
                return when (rule.kind) {
                    DebugValidationKind.PATTERN, DebugValidationKind.EMAIL ->
                        valuePrefix(value.orEmpty()) + error
                    else -> error
                }
            }
        }
        return null
    }

    private fun sizeError(rule: DebugValidationRule, size: Int?): String? {
        if (size == null) {
            return null
        }
        val min = rule.longAttribute("min") ?: 0L
        val max = rule.longAttribute("max") ?: Int.MAX_VALUE.toLong()
        if (size < min || size > max) {
            val hasMin = rule.attributes["min"] != null
            val hasMax = rule.attributes["max"] != null
            return when {
                hasMin && hasMax -> "长度必须在 $min 到 $max 之间"
                hasMin -> "长度不能少于 $min"
                hasMax -> "长度不能超过 $max"
                else -> null
            }
        }
        return null
    }

    private fun boundsError(rule: DebugValidationRule, value: Int?, label: String): String? {
        if (value == null) {
            return null
        }
        val min = rule.longAttribute("min") ?: Long.MIN_VALUE
        val max = rule.longAttribute("max") ?: Long.MAX_VALUE
        if (value < min || value > max) {
            val hasMin = rule.attributes["min"] != null
            val hasMax = rule.attributes["max"] != null
            return when {
                hasMin && hasMax -> "$label 必须在 $min 到 $max 之间"
                hasMin -> "$label 不能小于 $min"
                hasMax -> "$label 不能大于 $max"
                else -> null
            }
        }
        return null
    }

    private fun decimalCompareError(
        rule: DebugValidationRule,
        value: String?,
        attribute: String,
        error: (Int) -> String?
    ): String? {
        val actual = decimalOrNull(value) ?: return null
        val bound = rule.decimalAttribute(attribute) ?: return null
        return error(actual.compareTo(bound))
    }

    private fun signumOrNull(value: String?): Int? = decimalOrNull(value)?.signum()

    /** `@Range(min, max)`：数值闭区间。 */
    private fun rangeError(rule: DebugValidationRule, value: String?): String? {
        val actual = decimalOrNull(value) ?: return null
        val min = rule.decimalAttribute("min")
        val max = rule.decimalAttribute("max")
        val below = min != null && actual < min
        val above = max != null && actual > max
        if (!below && !above) {
            return null
        }
        val minText = rule.attributes["min"]
        val maxText = rule.attributes["max"]
        return when {
            below && above -> "必须在 $minText 到 $maxText 之间"
            below -> "不能小于 $minText"
            else -> "不能大于 $maxText"
        }
    }

    private fun digitsError(rule: DebugValidationRule, value: String?): String? {
        val actual = decimalOrNull(value) ?: return null
        val integer = rule.longAttribute("integer") ?: 0L
        val fraction = rule.longAttribute("fraction") ?: 0L
        val normalized = actual.stripTrailingZeros()
        val scale = normalized.scale().coerceAtLeast(0)
        val integerDigits = (normalized.precision() - normalized.scale()).coerceAtLeast(0)
        return when {
            integerDigits > integer -> "整数部分不能超过 $integer 位"
            scale > fraction -> "小数部分不能超过 $fraction 位"
            else -> null
        }
    }

    private fun patternError(rule: DebugValidationRule, value: String?): String? {
        val regexp = rule.attributes["regexp"] ?: return null
        if (value == null) {
            return null
        }
        // 参数默认值/输入框留空按“未填写”处理：即使正则允许空串也提示，
        // 避免模板里的 "" 悄悄通过 @Pattern
        if (value.isEmpty()) {
            return "格式不匹配：$regexp"
        }
        val regex = runCatching { Regex(regexp) }.getOrNull() ?: return null
        return if (regex.matches(value)) null else "格式不匹配：$regexp"
    }

    private fun decimalOrNull(value: String?): BigDecimal? =
        value?.trim()?.let { runCatching { BigDecimal(it) }.getOrNull() }

    /**
     * 错误文案前缀：带上用户实际输入，例如 `sss不是合法整数`。
     *
     * 不加引号；多行/超长输入压成一行并截断，避免撑爆表单错误行或编辑器行尾。
     */
    private fun valuePrefix(value: String): String {
        val compact = value.replace(Regex("\\s+"), " ").trim()
        // 空值不重复回显：提示本身就是"不能为空/不能为空白"
        if (compact.isEmpty()) {
            return ""
        }
        return if (compact.length > MAX_VALUE_PREVIEW) {
            compact.take(MAX_VALUE_PREVIEW) + "…"
        } else {
            compact
        }
    }

    private fun parseOrNull(text: String): JsonElement? =
        runCatching { JsonParser.parseString(DebugArgumentCodec.stripComments(text)) }.getOrNull()

    /** 与 JSR-380 `@Email` 的默认实现接近的轻量校验：能挡住缺 `@`、缺域名等明显错误。 */
    private val EMAIL_REGEX =
        Regex("^[A-Za-z0-9_%+\\-]+(?:\\.[A-Za-z0-9_%+\\-]+)*@[A-Za-z0-9\\-]+(?:\\.[A-Za-z0-9\\-]+)+$")

    /** 错误文案里回显用户输入的最大长度。 */
    private const val MAX_VALUE_PREVIEW = 40
}
