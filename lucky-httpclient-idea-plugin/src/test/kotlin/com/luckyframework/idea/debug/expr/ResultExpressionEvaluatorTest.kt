package com.luckyframework.idea.debug.expr

import com.google.gson.Gson
import junit.framework.TestCase

/**
 * 结果序列化：Gson 无法处理时退化为 `toString()` 文本。
 */
class ResultExpressionEvaluatorTest : TestCase() {

    /** `Class` 值无法被 Gson 序列化，应退回对象自身的 toString()。 */
    fun testUnserializableValueFallsBackToToString() {
        val value = linkedMapOf<String, Any?>("type" to String::class.java, "id" to 1)

        val outcome = SpringResultExpressionEvaluator().outcomeOf(value)

        assertTrue("序列化失败也应给出结果: $outcome", outcome.isSuccess)
        assertEquals(value.toString(), Gson().fromJson(outcome.json, String::class.java))
    }

    /** toString() 也失败时给出错误提示，异常不能漏到执行器线程。 */
    fun testToStringFailureReportsSerializationError() {
        val outcome = SpringResultExpressionEvaluator().outcomeOf(BrokenToString())

        assertFalse("toString 失败应报错: $outcome", outcome.isSuccess)
        assertTrue(
            "提示应说明无法序列化: ${outcome.error}",
            outcome.error.orEmpty().contains("结果无法序列化为 JSON")
        )
    }

    /** 可序列化的值保持原有 JSON 结构，不触发退化。 */
    fun testSerializableValueStaysJson() {
        val outcome = SpringResultExpressionEvaluator().outcomeOf(mapOf("id" to 1))

        assertTrue("应序列化成功: $outcome", outcome.isSuccess)
        assertEquals("{\"id\":1}", outcome.json)
    }

    /** Gson 序列化时会在类字段上抛错，toString() 也会失败。 */
    private class BrokenToString {

        @Suppress("unused")
        val type: Class<*> = String::class.java

        override fun toString(): String = throw IllegalStateException("toString 失败")
    }
}
