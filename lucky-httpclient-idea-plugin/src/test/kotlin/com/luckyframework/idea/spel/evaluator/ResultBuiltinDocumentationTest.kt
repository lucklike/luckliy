package com.luckyframework.idea.spel.evaluator

import junit.framework.TestCase
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date

/**
 * 逐条校验 `docs/spel-result-builtin-methods.md` 中的示例。
 *
 * 文档新增、删除或修改示例时，应同步维护本测试；每个断言对应文档中的一行示例。
 */
class ResultBuiltinDocumentationTest : TestCase() {

    private val zone: ZoneId = ZoneId.systemDefault()
    private val timestamp: Long = LocalDateTime.of(2026, 12, 3, 16, 45, 0)
        .atZone(zone)
        .toInstant()
        .toEpochMilli()
    private val tenDigitTimestamp = 1_700_000_000L
    private val date: Date = Date.from(Instant.ofEpochMilli(timestamp))
    private val engine: SpringEvaluatorEngine = SpringTestSupport.engine()

    private val data: Map<String, Any?> = mapOf(
        "records" to listOf(
            mapOf("id" to 15, "type" to "a", "name" to "Alpha"),
            mapOf("id" to 5, "type" to "b", "name" to "Beta"),
            mapOf("id" to 7, "type" to "b", "name" to "Gamma")
        ),
        "matrix" to listOf(listOf(1, 2), listOf(3)),
        "price" to 12.345,
        "value" to 16,
        "negative" to -12.345,
        "big" to 1.0E7,
        "amount" to 1234.5,
        "timestamp" to timestamp,
        "tenDigit" to tenDigitTimestamp,
        "date" to date,
        "empty" to emptyList<Any?>(),
        "sparse" to listOf(
            mapOf("id" to 1, "type" to "b"),
            mapOf("id" to 2),
            mapOf("id" to 3, "type" to "a")
        ),
        "mapList" to listOf(
            linkedMapOf("a" to 1, "b" to 2),
            linkedMapOf("b" to 2, "a" to 1)
        )
    )

    private fun eval(expression: String): Any? = engine.evaluate(expression, emptyMap(), data)

    private fun dateTimeText(millis: Long): String =
        Instant.ofEpochMilli(millis)
            .atZone(zone)
            .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))

    private fun dateText(millis: Long): String =
        Instant.ofEpochMilli(millis)
            .atZone(zone)
            .format(DateTimeFormatter.ofPattern("yyyy-MM-dd"))

    private fun timeText(millis: Long): String =
        Instant.ofEpochMilli(millis)
            .atZone(zone)
            .format(DateTimeFormatter.ofPattern("HH:mm:ss"))

    fun testDocumentCollectionAggregationExamples() {
        assertEquals(3, eval("records.count()"))
        assertEquals(27, eval("records.![id].sum()"))
        assertEquals(9.0, eval("records.![id].average()"))
        assertEquals(9.0, eval("records.![id].avg()"))
        assertEquals(15, eval("records.![id].max()"))
        assertEquals(5, eval("records.![id].min()"))
    }

    @Suppress("UNCHECKED_CAST")
    fun testDocumentCollectionOrderingExamples() {
        assertEquals(listOf(5, 7, 15), eval("records.![id].order()"))
        assertEquals(listOf(15, 5, 7), eval("records.order('type', 'id').![id]"))
        assertEquals(listOf(15, 7, 5), eval("records.![id].orderDesc()"))
        assertEquals(listOf(7, 5, 15), eval("records.orderDesc('type', 'id').![id]"))
        assertEquals(listOf(5, 7, 15), eval("records.![id].sort()"))
        assertEquals(listOf(15, 7, 5), eval("records.![id].sortDesc()"))
        assertEquals(listOf(15, 5, 7), eval("records.![id].distinct()"))
        assertEquals(listOf(15, 5), eval("records.distinct('type').![id]"))
        assertEquals(listOf("a", "b"), eval("records.![type].unique()"))
        assertEquals(listOf(5, 7, 15), eval("records.orderBy('id').![id]"))
        assertEquals(listOf(15, 7, 5), eval("records.orderByDesc('id').![id]"))
        assertEquals(listOf(15, 5, 7), eval("records.orderBy('type', 'id').![id]"))
        assertEquals(listOf(15, 5), eval("records.distinctBy('type').![id]"))

        val grouped = eval("records.groupBy('type')") as Map<String, List<*>>
        assertEquals(listOf("a", "b"), grouped.keys.toList())
        assertEquals(1, grouped["a"]?.size)
        assertEquals(2, grouped["b"]?.size)

        val nested = eval("records.groupBy('type', 'id')") as Map<String, Map<String, List<*>>>
        assertEquals(listOf("a", "b"), nested.keys.toList())
        assertEquals(listOf("15"), nested["a"]?.keys?.toList())
        assertEquals(listOf("5", "7"), nested["b"]?.keys?.toList())
    }

    fun testDocumentCollectionSlicingExamples() {
        assertEquals("Alpha", eval("records.first().name"))
        assertEquals("Gamma", eval("records.last().name"))
        assertEquals(listOf(7, 5, 15), eval("records.reverse().![id]"))
        assertEquals(listOf(15, 5), eval("records.limit(2).![id]"))
        assertEquals(listOf(5, 7), eval("records.skip(1).![id]"))
        assertEquals(listOf(5, 7), eval("records.takeLast(2).![id]"))
        assertEquals(listOf(15, 5), eval("records.dropLast(1).![id]"))
        assertEquals("Beta", eval("records.elementAt(1).name"))
        assertNull(eval("records.elementAt(99)"))
        assertEquals(2, eval("records.chunk(2).size()"))
        assertEquals(3, eval("records.chunk(0).size()"))
        assertEquals(listOf(15, 5), eval("records.chunk(2)[0].![id]"))
        assertEquals("Alpha,Beta,Gamma", eval("records.![name].join(',')"))
        assertEquals("Alpha,Beta,Gamma", eval("records.![name].join()"))
        assertEquals(listOf(1, 2, 3), eval("matrix.flatten()"))
    }

    fun testDocumentCollectionSetAndFieldExamples() {
        assertEquals(listOf("a", "b", "c"), eval("records.![type].union({'c'})"))
        assertEquals(listOf("b"), eval("records.![type].intersect({'b', 'c'})"))
        assertEquals(listOf("a"), eval("records.![type].difference({'b'})"))
        assertEquals(27, eval("records.sumBy('id')"))
        assertEquals(9.0, eval("records.averageBy('id')"))
        assertEquals("Alpha", eval("records.maxBy('id').name"))
        assertEquals("Beta", eval("records.minBy('id').name"))
        assertEquals(mapOf("a" to 1, "b" to 2), eval("records.countBy('type')"))
    }

    fun testDocumentEmptyCollectionBehavior() {
        assertEquals(0, eval("empty.count()"))
        assertEquals(0, eval("empty.sum()"))
        assertNull(eval("empty.average()"))
        assertNull(eval("empty.avg()"))
        assertNull(eval("empty.max()"))
        assertNull(eval("empty.min()"))
        assertEquals(0, eval("empty.sumBy('id')"))
        assertNull(eval("empty.averageBy('id')"))
        assertNull(eval("empty.maxBy('id')"))
        assertNull(eval("empty.minBy('id')"))
        assertNull(eval("empty.first()"))
        assertNull(eval("empty.last()"))
        assertNull(eval("empty.elementAt(0)"))
        assertEquals(emptyMap<String, Int>(), eval("empty.countBy('type')"))
        assertEquals("", eval("empty.join(',')"))
        assertEquals(emptyMap<String, Any>(), eval("empty.groupBy('type')"))
        assertEquals(emptyList<Any?>(), eval("empty.chunk(2)"))
    }

    @Suppress("UNCHECKED_CAST")
    fun testDocumentMissingFieldAndStructuralEqualityBehavior() {
        assertEquals(listOf(3, 1, 2), eval("sparse.order('type').![id]"))
        assertEquals(listOf(2, 1, 3), eval("sparse.orderDesc('type').![id]"))

        val grouped = eval("sparse.groupBy('type')") as Map<String, List<*>>
        assertEquals(listOf("b", "null", "a"), grouped.keys.toList())
        assertEquals(1, grouped["null"]?.size)

        val counts = eval("sparse.countBy('type')") as Map<String, Int>
        assertEquals(listOf("b", "null", "a"), counts.keys.toList())
        assertEquals(1, counts["null"])

        // 对象字段顺序不同，distinct 仍按 JSON 结构视为同一个值。
        assertEquals(1, eval("mapList.distinct().size()"))
    }

    fun testDocumentStringSlicingExamples() {
        assertEquals("abc", eval("'abcdef'.take(3)"))
        assertEquals("ef", eval("'abcdef'.takeLast(2)"))
        assertEquals("cdef", eval("'abcdef'.drop(2)"))
        assertEquals("abcd", eval("'abcdef'.dropLast(2)"))
        assertEquals("**abc", eval("'abc'.padStart(5, '*')"))
        assertEquals("  abc", eval("'abc'.padStart(5)"))
        assertEquals("abc--", eval("'abc'.padEnd(5, '-')"))
        assertEquals("abc  ", eval("'abc'.padEnd(5)"))
        assertEquals("body", eval("'prefix-body'.removePrefix('prefix-')"))
        assertEquals("body", eval("'body.txt'.removeSuffix('.txt')"))
        assertEquals("Hello", eval("'hello'.capitalize()"))
        assertEquals("hello", eval("'Hello'.uncapitalize()"))
        assertEquals("cba", eval("'abc'.reverse()"))
        assertEquals("a b c", eval("'  a   b   c  '.normalizeSpace()"))
        assertEquals("userNameTest", eval("'user_name-Test'.toCamel()"))
        assertEquals("user_name_test", eval("'userNameTest'.toSnake()"))
        assertEquals("user-name-test", eval("'userNameTest'.toKebab()"))
    }

    fun testDocumentStringSearchExamples() {
        assertEquals(true, eval("'Hello'.containsIgnoreCase('ELL')"))
        assertEquals(true, eval("'Hello'.startsWithIgnoreCase('he')"))
        assertEquals(true, eval("'Hello'.endsWithIgnoreCase('LO')"))
        assertEquals("123", eval("'abc123def'.find('\\d+')"))
        assertNull(eval("'abc'.find('\\d+')"))
        assertEquals(listOf("1", "22", "333"), eval("'a1b22c333'.findAll('\\d+')"))
        assertEquals("42", eval("'id=42'.extract('id=(\\d+)')"))
        assertEquals("id=42", eval("'id=42'.extract('id=(\\d+)', 0)"))
        assertEquals("id=42", eval("'id=42'.extract('id=\\d+')"))
        assertNull(eval("'id=42'.extract('name=(\\d+)')"))
        assertEquals(true, eval("'dev@example.com'.isEmail()"))
        assertEquals(true, eval("'https://example.com'.isUrl()"))
        assertEquals("a", eval("'a-b-c'.substringBefore('-')"))
        assertEquals("b-c", eval("'a-b-c'.substringAfter('-')"))
        assertEquals("a-b", eval("'a-b-c'.substringBeforeLast('-')"))
        assertEquals("c", eval("'a-b-c'.substringAfterLast('-')"))
        assertEquals(2, eval("'banana'.count('an')"))
        assertEquals(0, eval("'banana'.count('')"))
        assertEquals("abc...", eval("'abcdef'.truncate(3)"))
        assertEquals("abcdef", eval("'abcdef'.truncate(10)"))
    }

    fun testDocumentStringConversionExamples() {
        assertEquals(12, eval("'12'.toInt()"))
        assertEquals(12L, eval("'12'.toLong()"))
        assertEquals(12.5, eval("'12.5'.toDouble()"))
        assertEquals(BigDecimal("12.50"), eval("'12.50'.toDecimal()"))
        assertEquals(true, eval("'true'.toBoolean()"))
        assertEquals(true, eval("'12.5'.isNumber()"))
        assertEquals("12.35", eval("'12.345'.formatNumber('#,##0.00')"))
    }

    fun testDocumentStringTimeExamples() {
        val text = "2026-12-03 16:45:00"
        assertEquals("2026/12/03", eval("'$text'.formatTime('yyyy/MM/dd')"))
        assertEquals(
            "20261203",
            eval("'$text'.formatTime('yyyyMMdd', 'yyyy-MM-dd HH:mm:ss')")
        )
        assertEquals(timestamp, eval("'$text'.toTimestamp()"))
        assertEquals(timestamp, eval("'$text'.toTimestamp('yyyy-MM-dd HH:mm:ss')"))
        assertEquals("2026-12-03", eval("'$text'.toDateString()"))
        assertEquals("2026-12-03 16:45:00", eval("'$text'.toDateTimeString()"))
        assertEquals("16:45:00", eval("'$text'.toTimeString()"))

        // 纯数字字符串：10 位按秒、13 位按毫秒。
        assertEquals(1_700_000_000_000L, eval("'1700000000'.toTimestamp()"))
        assertEquals(1_700_000_000_000L, eval("'1700000000000'.toTimestamp()"))
        assertEquals(
            dateTimeText(tenDigitTimestamp * 1000),
            eval("'1700000000'.formatTime('yyyy-MM-dd HH:mm:ss')")
        )
    }

    fun testDocumentNumberRoundingExamples() {
        assertEquals(12.345, eval("negative.abs()"))
        assertEquals(12.345, eval("negative.negate()"))
        assertEquals(12, eval("price.round()"))
        assertEquals(12.3, eval("price.round(1)"))
        assertEquals(12, eval("price.floor()"))
        assertEquals(13, eval("price.ceil()"))
        assertEquals(12, eval("price.truncate()"))
        assertEquals(12.35, eval("price.roundUp(2)"))
        assertEquals(12.34, eval("price.roundDown(2)"))
        assertEquals(12.3, eval("negative.abs().clamp(0, 12.3)"))
        assertEquals(true, eval("value.between(10, 20)"))
        assertEquals(true, eval("value.isInteger()"))
        assertEquals(false, eval("price.isInteger()"))
        assertEquals(256, eval("value.pow(2)"))
        assertEquals(4, eval("value.sqrt()"))
        assertEquals(1, eval("price.sign()"))
    }

    fun testDocumentNumberFormattingExamples() {
        assertEquals("12.35", eval("price.toFixed(2)"))
        assertEquals("12.35", eval("price.toFixed()"))
        assertEquals("10000000", eval("big.toPlainString()"))
        assertEquals("1,234.5", eval("amount.thousands()"))
        assertEquals("1,234.50", eval("amount.format('#,##0.00')"))
        assertEquals("1,234.5", eval("amount.format()"))
        assertEquals("1234.5%", eval("price.percent()"))
    }

    fun testDocumentNumberTimeExamples() {
        assertEquals(
            dateTimeText(timestamp),
            eval("timestamp.formatTime('yyyy-MM-dd HH:mm:ss')")
        )
        assertEquals(timestamp, eval("timestamp.toTimestamp()"))
        assertEquals("2026-12-03", eval("timestamp.toDateString()"))
        assertEquals("2026-12-03 16:45:00", eval("timestamp.toDateTimeString()"))
        assertEquals("16:45:00", eval("timestamp.toTimeString()"))

        assertEquals(
            dateTimeText(tenDigitTimestamp * 1000),
            eval("tenDigit.formatTime('yyyy-MM-dd HH:mm:ss')")
        )
        assertEquals(tenDigitTimestamp, eval("tenDigit.toTimestamp()"))
        assertEquals(dateText(tenDigitTimestamp * 1000), eval("tenDigit.toDateString()"))
        assertEquals(timeText(tenDigitTimestamp * 1000), eval("tenDigit.toTimeString()"))
    }

    fun testDocumentTimeObjectExamples() {
        val localDateMillis = LocalDate.of(2026, 12, 3)
            .atStartOfDay(zone)
            .toInstant()
            .toEpochMilli()

        assertEquals(
            "2026/12/03",
            eval("T(LocalDate).of(2026, 12, 3).formatTime('yyyy/MM/dd')")
        )
        assertEquals(localDateMillis, eval("T(LocalDate).of(2026, 12, 3).toTimestamp()"))
        assertEquals("2026-12-03", eval("T(LocalDate).of(2026, 12, 3).toDateString()"))
        assertEquals(
            "2026-12-03 00:00:00",
            eval("T(LocalDate).of(2026, 12, 3).toDateTimeString()")
        )
        assertEquals(
            "16:45:00",
            eval("T(LocalDateTime).of(2026, 12, 3, 16, 45).toTimeString()")
        )

        // java.util.Date 走同一组时间方法。
        assertEquals("2026-12-03", eval("date.formatTime('yyyy-MM-dd')"))
        assertEquals(timestamp, eval("date.toTimestamp()"))
        assertEquals("2026-12-03", eval("date.toDateString()"))
        assertEquals("2026-12-03 16:45:00", eval("date.toDateTimeString()"))
        assertEquals("16:45:00", eval("date.toTimeString()"))
    }

    fun testDocumentGenericJsonExamples() {
        val json = eval("records.toJson()") as String
        assertTrue("应输出 JSON 数组: $json", json.startsWith("["))
        assertTrue("应包含 records 元素: $json", json.contains("\"id\":15"))

        assertEquals(mapOf("id" to 1.0), eval("'{\"id\":1}'.fromJson()"))
        assertTrue((eval("records.prettyJson()") as String).contains("\n"))
        assertTrue((eval("records.toJsonPretty()") as String).contains("\n"))
        assertEquals("Alpha", eval("records[0].jsonPath('$.name')"))
        assertNull(eval("records[0].jsonPath('$.missing')"))
        assertEquals(
            3.0,
            eval("'{\"data\":{\"ids\":[1,2,3]}}'.jsonPath('data.ids[2]')")
        )
    }

    fun testDocumentGenericCodecAndDigestExamples() {
        assertEquals("900150983cd24fb0d6963f7d28e17f72", eval("'abc'.md5()"))
        assertEquals(
            "a9993e364706816aba3e25717850c26c9cd0d89d",
            eval("'abc'.sha1()")
        )
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            eval("'abc'.sha256()")
        )
        assertEquals("YWJj", eval("'abc'.base64()"))
        assertEquals("abc", eval("'YWJj'.base64Decode()"))
        assertEquals("a+b", eval("'a b'.urlEncode()"))
        assertEquals("a b", eval("'a+b'.urlDecode()"))
        assertEquals("616263", eval("'abc'.hex()"))
    }

    fun testDocumentAliasesAndJdkPrecedence() {
        assertEquals(9.0, eval("records.![id].avg()"))
        assertEquals(listOf(5, 7, 15), eval("records.![id].sort()"))
        assertEquals(listOf(15, 7, 5), eval("records.![id].sortDesc()"))
        assertEquals(listOf("a", "b"), eval("records.![type].unique()"))

        // 同名 JDK 方法优先：List.size/Map.size 仍走真实方法。
        assertEquals(3, eval("records.size()"))
        assertEquals(3, eval("records[0].size()"))
    }
}
