package com.luckyframework.idea.spel.evaluator

import junit.framework.TestCase

/**
 * 15.3/15.4：结果展示、模拟变量、失败提示与超时。
 */
class SpelEvaluatorTest : TestCase() {

    fun testArithmeticExpression() {
        val result = evaluator().evaluate("#{1 + 2}")

        assertEquals(EvaluatorResult.Success("3", "Integer"), result)
        assertEquals("结果：3（Integer）", SpelEvaluationFormatter.format(result))
    }

    fun testProvidedVariable() {
        val result = evaluator().evaluate("#{#name + '!'}", mapOf("name" to "abc"))

        assertEquals(EvaluatorResult.Success("\"abc!\"", "String"), result)
    }

    /** 结果表达式：`#root` 是当前 JSON，Map 字段按属性读取。 */
    fun testRootObjectFieldsAreReadable() {
        val root = mapOf(
            "records" to listOf(
                mapOf("id" to 5, "projectName" to "a"),
                mapOf("id" to 15, "projectName" to "b")
            )
        )

        val filtered = SpringTestSupport.engine()
            .evaluate("#root.records.?[#this.id > 10]", emptyMap(), root)
        val projected = SpringTestSupport.engine()
            .evaluate("#root.records.![{id: #this.id, name: #this.projectName}]", emptyMap(), root)

        assertEquals(listOf(mapOf("id" to 15, "projectName" to "b")), filtered)
        assertEquals(
            listOf(
                mapOf("id" to 5, "name" to "a"),
                mapOf("id" to 15, "name" to "b")
            ),
            projected
        )
    }

    fun testMissingVariableStopsEvaluation() {
        val result = evaluator().evaluate("#{#missing + 1}")

        assertEquals(EvaluatorResult.MissingVariable("#missing"), result)
        assertEquals("变量 #missing 未提供", SpelEvaluationFormatter.format(result))
    }

    fun testReferencedVariablesIgnoreReservedNames() {
        val names = SpelEvaluationInput.referencedVariables("#root.id + #name + #name")

        assertEquals(listOf("name"), names)
    }

    /**
     * Result 表达式里的集合/流聚合：`Stream` 本身没有 `sum()`，
     * 由引擎在 `#root` 求值场景补充；注解 SpEL 不启用。
     */
    fun testResultAggregatesOnCollectionsAndStreams() {
        val root = mapOf(
            "records" to listOf(
                mapOf("id" to 5),
                mapOf("id" to 15)
            )
        )
        val engine = SpringTestSupport.engine()

        assertEquals(20, engine.evaluate("records.![id].sum()", emptyMap(), root))
        assertEquals(20, engine.evaluate("records.![id].stream().sum()", emptyMap(), root))
        assertEquals(10.0, engine.evaluate("#root.records.![id].stream().average()", emptyMap(), root))
        assertEquals(15, engine.evaluate("records.![id].stream().max()", emptyMap(), root))
        assertEquals(5, engine.evaluate("records.![id].stream().min()", emptyMap(), root))
        assertEquals(2L, engine.evaluate("records.![id].stream().count()", emptyMap(), root))
    }

    /** Gson 把 JSON 数字解析为 Double，聚合结果仍需还原成整数。 */
    fun testResultAggregationOnGsonParsedNumbers() {
        val root = mapOf(
            "records" to listOf(
                mapOf("id" to 6.0),
                mapOf("id" to 6.0)
            )
        )

        assertEquals(
            12,
            SpringTestSupport.engine().evaluate("records.![id].stream().sum()", emptyMap(), root)
        )
    }

    /** Result 表达式开箱集合方法：计数、排序、去重。 */
    fun testResultBuiltinOrderingAndDistinct() {
        val root = mapOf(
            "records" to listOf(
                mapOf("id" to 5, "type" to "b"),
                mapOf("id" to 15, "type" to "a"),
                mapOf("id" to 5, "type" to "b")
            )
        )
        val engine = SpringTestSupport.engine()

        assertEquals(3, engine.evaluate("records.count()", emptyMap(), root))
        assertEquals(listOf(5, 5, 15), engine.evaluate("records.![id].order()", emptyMap(), root))
        assertEquals(listOf(15, 5, 5), engine.evaluate("records.![id].orderDesc()", emptyMap(), root))
        assertEquals(listOf(5, 15), engine.evaluate("records.![id].distinct()", emptyMap(), root))
    }

    /** 按字段分组：结果保持首次出现的键顺序。 */
    @Suppress("UNCHECKED_CAST")
    fun testResultBuiltinGroupBy() {
        val root = mapOf(
            "records" to listOf(
                mapOf("id" to 5, "type" to "b"),
                mapOf("id" to 15, "type" to "a"),
                mapOf("id" to 7, "type" to "b")
            )
        )

        val grouped = SpringTestSupport.engine()
            .evaluate("records.groupBy('type')", emptyMap(), root) as Map<String, List<*>>

        assertEquals(listOf("b", "a"), grouped.keys.toList())
        assertEquals(2, grouped["b"]?.size)
        assertEquals(1, grouped["a"]?.size)
    }

    /** 编解码与摘要：JSON、Base64、URL、MD5、SHA-256。 */
    fun testResultBuiltinCodecAndDigest() {
        val root = mapOf(
            "name" to "abc",
            "url" to "a b",
            "payload" to mapOf("id" to 1),
            "raw" to """{"id":1,"name":"a"}"""
        )
        val engine = SpringTestSupport.engine()

        assertEquals("\"abc\"", engine.evaluate("name.toJson()", emptyMap(), root))
        assertEquals("""{"id":1}""", engine.evaluate("payload.toJson()", emptyMap(), root))
        assertEquals(
            mapOf("id" to 1.0, "name" to "a"),
            engine.evaluate("raw.fromJson()", emptyMap(), root)
        )
        assertEquals("YWJj", engine.evaluate("name.base64()", emptyMap(), root))
        assertEquals("abc", engine.evaluate("name.base64().base64Decode()", emptyMap(), root))
        assertEquals("a+b", engine.evaluate("url.urlEncode()", emptyMap(), root))
        assertEquals("a b", engine.evaluate("url.urlEncode().urlDecode()", emptyMap(), root))
        assertEquals("900150983cd24fb0d6963f7d28e17f72", engine.evaluate("name.md5()", emptyMap(), root))
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            engine.evaluate("name.sha256()", emptyMap(), root)
        )
    }

    /** 开箱方法只属于 Result 表达式；注解 SpEL 保持真实 Spring 语义。 */
    fun testBuiltinMethodsAreResultOnly() {
        val result = evaluator().evaluate("#{'abc'.md5()}")

        assertTrue("注解 SpEL 不应启用 Result 专属方法: $result", result is EvaluatorResult.Failure)
        assertTrue((result as EvaluatorResult.Failure).message.contains("找不到方法"))
    }

    /** Result 表达式文本工具：截取、转换、格式化与签名。 */
    fun testResultBuiltinTextTools() {
        val root = mapOf(
            "name" to "  hello-world  ",
            "number" to "12.345",
            "flag" to "true"
        )
        val engine = SpringTestSupport.engine()

        assertEquals("hello", engine.evaluate("name.trim().take(5)", emptyMap(), root))
        assertEquals("world", engine.evaluate("name.trim().takeLast(5)", emptyMap(), root))
        assertEquals("world", engine.evaluate("name.trim().substringAfter('-')", emptyMap(), root))
        assertEquals("hello", engine.evaluate("name.trim().substringBefore('-')", emptyMap(), root))
        assertEquals(1, engine.evaluate("name.trim().count('-')", emptyMap(), root))
        assertEquals("Hello-world", engine.evaluate("name.trim().capitalize()", emptyMap(), root))
        assertEquals("dlrow-olleh", engine.evaluate("name.trim().reverse()", emptyMap(), root))
        assertEquals("**hello", engine.evaluate("name.trim().take(5).padStart(7, '*')", emptyMap(), root))
        assertEquals(12, engine.evaluate("number.substringBefore('.').toInt()", emptyMap(), root))
        assertEquals(12.345, engine.evaluate("number.toDouble()", emptyMap(), root))
        assertEquals(true, engine.evaluate("flag.toBoolean()", emptyMap(), root))
        assertEquals("12.35", engine.evaluate("number.formatNumber('#,##0.00')", emptyMap(), root))
        assertEquals("hel...", engine.evaluate("name.trim().truncate(3)", emptyMap(), root))
        assertEquals("616263", engine.evaluate("'abc'.hex()", emptyMap(), root))
        assertEquals(
            "a9993e364706816aba3e25717850c26c9cd0d89d",
            engine.evaluate("'abc'.sha1()", emptyMap(), root)
        )
    }

    /** Result 表达式数值工具：取整、小数位、百分比与格式化。 */
    fun testResultBuiltinNumberTools() {
        val root = mapOf(
            "price" to 12.345,
            "value" to 16
        )
        val engine = SpringTestSupport.engine()

        assertEquals(12, engine.evaluate("price.round()", emptyMap(), root))
        assertEquals(12.3, engine.evaluate("price.round(1)", emptyMap(), root))
        assertEquals(12, engine.evaluate("price.floor()", emptyMap(), root))
        assertEquals(13, engine.evaluate("price.ceil()", emptyMap(), root))
        assertEquals(12, engine.evaluate("price.truncate()", emptyMap(), root))
        assertEquals("12.35", engine.evaluate("price.toFixed(2)", emptyMap(), root))
        assertEquals("12.35", engine.evaluate("price.format('#,##0.00')", emptyMap(), root))
        assertEquals("1234.5%", engine.evaluate("price.percent()", emptyMap(), root))
        assertEquals("1234.5%", engine.evaluate("price.percent(1)", emptyMap(), root))
        assertEquals(4, engine.evaluate("value.sqrt()", emptyMap(), root))
        assertEquals(1, engine.evaluate("price.sign()", emptyMap(), root))
    }

    /** Result 表达式时间工具：字符串日期与数字时间戳都能格式化。 */
    fun testResultBuiltinTimeTools() {
        val timestamp = java.time.LocalDateTime.of(2026, 12, 3, 16, 45, 0)
            .atZone(java.time.ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()
        val root = mapOf(
            "date" to "2026-12-03 16:45:00",
            "timestamp" to timestamp
        )
        val engine = SpringTestSupport.engine()

        assertEquals("2026/12/03", engine.evaluate("date.formatTime('yyyy/MM/dd')", emptyMap(), root))
        assertEquals("16:45", engine.evaluate("date.formatTime('HH:mm')", emptyMap(), root))
        assertEquals(
            "20261203",
            engine.evaluate("date.formatTime('yyyyMMdd', 'yyyy-MM-dd HH:mm:ss')", emptyMap(), root)
        )
        assertEquals(
            "2026-12-03 16:45:00",
            engine.evaluate("timestamp.formatTime('yyyy-MM-dd HH:mm:ss')", emptyMap(), root)
        )
        assertTrue((engine.evaluate("date.toTimestamp()", emptyMap(), root) as Long) > 0)
    }

    /** Result 表达式集合工具：首尾、分页、拼接、按字段排序/去重与拍平。 */
    fun testResultBuiltinCollectionTools() {
        val root = mapOf(
            "records" to listOf(
                mapOf("id" to 15, "type" to "a"),
                mapOf("id" to 5, "type" to "b"),
                mapOf("id" to 7, "type" to "b")
            ),
            "matrix" to listOf(listOf(1, 2), listOf(3))
        )
        val engine = SpringTestSupport.engine()

        assertEquals(15, engine.evaluate("records.first().id", emptyMap(), root))
        assertEquals(7, engine.evaluate("records.last().id", emptyMap(), root))
        assertEquals(listOf(15, 5), engine.evaluate("records.limit(2).![id]", emptyMap(), root))
        assertEquals(listOf(5, 7), engine.evaluate("records.skip(1).![id]", emptyMap(), root))
        assertEquals("15,5,7", engine.evaluate("records.![id].join(',')", emptyMap(), root))
        assertEquals(listOf(7, 5, 15), engine.evaluate("records.![id].reverse()", emptyMap(), root))
        assertEquals(listOf(5, 7, 15), engine.evaluate("records.orderBy('id').![id]", emptyMap(), root))
        assertEquals(listOf(15, 7, 5), engine.evaluate("records.orderByDesc('id').![id]", emptyMap(), root))
        assertEquals(listOf(15, 5), engine.evaluate("records.distinctBy('type').![id]", emptyMap(), root))
        assertEquals(listOf(1, 2, 3), engine.evaluate("matrix.flatten()", emptyMap(), root))
        assertEquals("fallback", engine.evaluate("getOrDefault('missing', 'fallback')", emptyMap(), root))
    }

    /** Result 表达式补充文本工具：命名转换、正则、校验与 JSON 路径。 */
    fun testResultBuiltinTextExtensions() {
        val root = mapOf(
            "text" to "  user_name-Test  ",
            "spaced" to "  a   b \n c ",
            "digits" to "\\d+",
            "idPattern" to "id=(\\d+)",
            "json" to """{"data":{"items":[{"id":7},{"id":9}]}}""",
            "email" to "dev@example.com",
            "site" to "https://example.com/api?a=1",
            "nested" to mapOf("data" to mapOf("ids" to listOf(1, 2, 3)))
        )
        val engine = SpringTestSupport.engine()

        assertEquals("userNameTest", engine.evaluate("text.trim().toCamel()", emptyMap(), root))
        assertEquals("user_name_test", engine.evaluate("'userNameTest'.toSnake()", emptyMap(), root))
        assertEquals("user-name-test", engine.evaluate("'userNameTest'.toKebab()", emptyMap(), root))
        assertEquals("_name-Test", engine.evaluate("text.trim().drop(4)", emptyMap(), root))
        assertEquals("user_name", engine.evaluate("text.trim().dropLast(5)", emptyMap(), root))
        assertEquals("a b c", engine.evaluate("spaced.normalizeSpace()", emptyMap(), root))
        assertEquals("123", engine.evaluate("'abc123def'.find(digits)", emptyMap(), root))
        assertEquals(
            listOf("1", "22", "333"),
            engine.evaluate("'a1b22c333'.findAll(digits)", emptyMap(), root)
        )
        assertEquals("42", engine.evaluate("'id=42'.extract(idPattern)", emptyMap(), root))
        assertEquals(true, engine.evaluate("'Hello'.startsWithIgnoreCase('he')", emptyMap(), root))
        assertEquals(true, engine.evaluate("'Hello'.containsIgnoreCase('ELL')", emptyMap(), root))
        assertEquals(true, engine.evaluate("email.isEmail()", emptyMap(), root))
        assertEquals(true, engine.evaluate("site.isUrl()", emptyMap(), root))
        assertEquals(9.0, engine.evaluate("json.jsonPath('$.data.items[1].id')", emptyMap(), root))
        assertEquals(3.0, engine.evaluate("nested.jsonPath('data.ids[2]')", emptyMap(), root))
        assertTrue((engine.evaluate("nested.toJsonPretty()", emptyMap(), root) as String).contains("\n"))
        assertTrue((engine.evaluate("json.prettyJson()", emptyMap(), root) as String).contains("\n"))
        assertEquals(
            "2026-12-03",
            engine.evaluate("'2026-12-03 16:45:00'.toDateString()", emptyMap(), root)
        )
        assertEquals(
            "2026-12-03 16:45:00",
            engine.evaluate("'2026-12-03 16:45:00'.toDateTimeString()", emptyMap(), root)
        )
        assertEquals(
            "16:45:00",
            engine.evaluate("'2026-12-03 16:45:00'.toTimeString()", emptyMap(), root)
        )
    }

    /** Result 表达式补充数值工具：绝对值、取整方向、区间、千分位与时间快捷方式。 */
    fun testResultBuiltinNumberExtensions() {
        val timestamp = java.time.LocalDateTime.of(2026, 12, 3, 16, 45, 0)
            .atZone(java.time.ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()
        val root = mapOf(
            "negative" to -12.345,
            "price" to 1234.5,
            "whole" to 16,
            "big" to 1.0E7,
            "timestamp" to timestamp
        )
        val engine = SpringTestSupport.engine()

        assertEquals(12.345, engine.evaluate("negative.abs()", emptyMap(), root))
        assertEquals(12.345, engine.evaluate("negative.negate()", emptyMap(), root))
        assertEquals(12.3, engine.evaluate("negative.abs().clamp(0, 12.3)", emptyMap(), root))
        assertEquals(true, engine.evaluate("whole.between(10, 20)", emptyMap(), root))
        assertEquals(false, engine.evaluate("price.between(0, 1000)", emptyMap(), root))
        assertEquals(true, engine.evaluate("whole.isInteger()", emptyMap(), root))
        assertEquals("10000000", engine.evaluate("big.toPlainString()", emptyMap(), root))
        assertEquals("1,234.5", engine.evaluate("price.thousands()", emptyMap(), root))
        assertEquals(12.35, engine.evaluate("negative.abs().roundUp(2)", emptyMap(), root))
        assertEquals(12.34, engine.evaluate("negative.abs().roundDown(2)", emptyMap(), root))
        assertEquals("2026-12-03", engine.evaluate("timestamp.toDateString()", emptyMap(), root))
    }

    /** Result 表达式补充集合工具：按字段聚合、分块、元素定位与集合运算。 */
    fun testResultBuiltinCollectionExtensions() {
        val root = mapOf(
            "records" to listOf(
                mapOf("id" to 15, "type" to "a"),
                mapOf("id" to 5, "type" to "b"),
                mapOf("id" to 7, "type" to "b")
            )
        )
        val engine = SpringTestSupport.engine()

        assertEquals(27, engine.evaluate("records.sumBy('id')", emptyMap(), root))
        assertEquals(9.0, engine.evaluate("records.averageBy('id')", emptyMap(), root))
        assertEquals(15, engine.evaluate("records.maxBy('id').id", emptyMap(), root))
        assertEquals(5, engine.evaluate("records.minBy('id').id", emptyMap(), root))
        assertEquals(
            mapOf("a" to 1, "b" to 2),
            engine.evaluate("records.countBy('type')", emptyMap(), root)
        )
        assertEquals(listOf(5, 7), engine.evaluate("records.takeLast(2).![id]", emptyMap(), root))
        assertEquals(listOf(15), engine.evaluate("records.dropLast(2).![id]", emptyMap(), root))
        assertEquals(5, engine.evaluate("records.elementAt(1).id", emptyMap(), root))
        assertEquals(2, engine.evaluate("records.chunk(2).size()", emptyMap(), root))
        assertEquals(
            listOf(15, 5),
            engine.evaluate("records.chunk(2)[0].![id]", emptyMap(), root)
        )
        assertEquals(
            listOf("a", "b", "c"),
            engine.evaluate("records.![type].union({'c'})", emptyMap(), root)
        )
        assertEquals(
            listOf("b"),
            engine.evaluate("records.![type].intersect({'b', 'c'})", emptyMap(), root)
        )
        assertEquals(
            listOf("a"),
            engine.evaluate("records.![type].difference({'b'})", emptyMap(), root)
        )
    }

    /** 多字段排序、去重与分组：字段顺序即优先级，分组逐层嵌套。 */
    fun testResultBuiltinMultiFieldTools() {
        val root = mapOf(
            "records" to listOf(
                mapOf("g" to "a", "id" to 5, "type" to "x"),
                mapOf("g" to "a", "id" to 5, "type" to "y"),
                mapOf("g" to "a", "id" to 7, "type" to "z"),
                mapOf("g" to "b", "id" to 6, "type" to "x"),
                mapOf("g" to "b", "id" to 5, "type" to "w")
            )
        )
        val engine = SpringTestSupport.engine()

        assertEquals(
            listOf(5, 5, 7, 5, 6),
            engine.evaluate("records.order('g', 'id').![id]", emptyMap(), root)
        )
        assertEquals(
            listOf(6, 5, 7, 5, 5),
            engine.evaluate("records.orderDesc('g', 'id').![id]", emptyMap(), root)
        )
        assertEquals(
            listOf(5, 7, 6),
            engine.evaluate("records.distinct('id').![id]", emptyMap(), root)
        )
        assertEquals(
            listOf(5, 7, 6, 5),
            engine.evaluate("records.distinct('g', 'id').![id]", emptyMap(), root)
        )

        @Suppress("UNCHECKED_CAST")
        val grouped = engine.evaluate("records.groupBy('g', 'id')", emptyMap(), root)
            as Map<String, Map<String, List<*>>>
        assertEquals(listOf("a", "b"), grouped.keys.toList())
        assertEquals(2, grouped["a"]?.get("5")?.size)
        assertEquals(1, grouped["a"]?.get("7")?.size)
        assertEquals(1, grouped["b"]?.get("6")?.size)
        assertEquals(1, grouped["b"]?.get("5")?.size)
    }

    /** `java.time` 对象也可直接格式化，便于在表达式里构造时间。 */
    fun testResultBuiltinTimeObjectTools() {
        val engine = SpringTestSupport.engine()

        assertEquals(
            "2026/12/03",
            engine.evaluate(
                "T(LocalDate).of(2026, 12, 3).formatTime('yyyy/MM/dd')",
                emptyMap(),
                emptyMap<String, Any?>()
            )
        )
        assertEquals(
            "2026-12-03 00:00:00",
            engine.evaluate(
                "T(LocalDate).of(2026, 12, 3).toDateTimeString()",
                emptyMap(),
                emptyMap<String, Any?>()
            )
        )
        assertTrue(
            (engine.evaluate(
                "T(LocalDate).of(2026, 12, 3).toTimestamp()",
                emptyMap(),
                emptyMap<String, Any?>()
            ) as Long) > 0
        )
    }

    fun testValueParsing() {
        val values = SpelEvaluationInput.parseValues(
            """
            #name = "abc"
            count=42
            ratio=1.5
            enabled=true
            nothing=null
            """.trimIndent()
        )

        assertEquals("abc", values["name"])
        assertEquals(42L, values["count"])
        assertEquals(1.5, values["ratio"])
        assertEquals(true, values["enabled"])
        assertTrue(values.containsKey("nothing"))
        assertNull(values["nothing"])
    }

    fun testSyntaxErrorReportsFailure() {
        val result = evaluator().evaluate("#{#fn(1,}")

        assertTrue("应求值失败: $result", result is EvaluatorResult.Failure)
        val message = (result as EvaluatorResult.Failure).message
        assertTrue("应指出括号不配平: $message", message.contains("不配平"))
    }

    fun testStringLiteralIsScanned() {
        val result = evaluator().evaluate("\"v=#{1 + 2}\"")

        assertEquals(EvaluatorResult.Success("3", "Integer"), result)
    }

    fun testTimeoutStopsLongEvaluation() {
        val engine = EvaluatorEngine { _, _ ->
            Thread.sleep(10_000)
            null
        }
        val started = System.currentTimeMillis()
        val result = SpelEvaluator(engine, timeoutMillis = 200).evaluate("#{1 + 1}")
        val elapsed = System.currentTimeMillis() - started

        assertTrue("应超时: $result", result is EvaluatorResult.Timeout)
        assertEquals("求值超时（1 秒）", SpelEvaluationFormatter.format(result))
        assertTrue("应在超时后立即返回: ${elapsed}ms", elapsed < 5_000)
    }

    fun testUnavailableMessage() {
        val result = SpelEvaluationFormatter.format(EvaluatorResult.Unavailable("缺少 spring-expression"))

        assertEquals("无法求值：缺少 spring-expression", result)
    }

    private fun evaluator(): SpelEvaluator = SpelEvaluator(SpringTestSupport.engine())
}
