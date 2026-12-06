package com.luckyframework.idea.debug.invoke

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 参数校验器：类型转换、JSR-380 约束与 JSON 路径定位。
 *
 * 这些规则是三种参数模式共用的，单独做纯 JVM 测试，不依赖 IDE fixture。
 */
class DebugParameterValidatorTest {

    @Test
    fun `integer rejects non numeric text`() {
        val parameter = DebugParameter(
            0, "page", "java.lang.Integer", DebugParameterKind.INT
        )
        assertNotNull(DebugParameterValidator.validateText("asc", parameter))
        assertNull(DebugParameterValidator.validateText("42", parameter))
    }

    @Test
    fun `integer type checks declared width`() {
        val byteParameter = DebugParameter(
            0, "value", "byte", DebugParameterKind.INT
        )
        assertNotNull("byte 超范围应报错", DebugParameterValidator.validateText("200", byteParameter))
        assertNull(DebugParameterValidator.validateText("100", byteParameter))
    }

    @Test
    fun `constraints validate blank size pattern and email`() {
        val blank = stringParameter(
            rules = listOf(DebugValidationRule(DebugValidationKind.NOT_BLANK))
        )
        assertNotNull(DebugParameterValidator.validateText("   ", blank))

        val sized = stringParameter(
            rules = listOf(
                DebugValidationRule(
                    DebugValidationKind.SIZE,
                    mapOf("min" to "2", "max" to "4")
                )
            )
        )
        assertNotNull(DebugParameterValidator.validateText("a", sized))
        assertNull(DebugParameterValidator.validateText("abc", sized))

        val email = stringParameter(
            rules = listOf(DebugValidationRule(DebugValidationKind.EMAIL))
        )
        assertNotNull(DebugParameterValidator.validateText("not-an-email", email))
        assertNotNull("空邮箱也应提示", DebugParameterValidator.validateText("", email))
        assertNull(DebugParameterValidator.validateText("a@b.com", email))

        val pattern = stringParameter(
            rules = listOf(
                DebugValidationRule(
                    DebugValidationKind.PATTERN,
                    mapOf("regexp" to "\\d{3}")
                )
            )
        )
        assertNotNull(DebugParameterValidator.validateText("12", pattern))
        assertNotNull("空串也应提示格式不匹配", DebugParameterValidator.validateText("", pattern))
        assertNull(DebugParameterValidator.validateText("123", pattern))
    }

    @Test
    fun `numeric constraints compare values`() {
        val parameter = DebugParameter(
            0, "age", "java.lang.Integer", DebugParameterKind.INT,
            validationRules = listOf(
                DebugValidationRule(DebugValidationKind.MIN, mapOf("value" to "1")),
                DebugValidationRule(DebugValidationKind.MAX, mapOf("value" to "10"))
            )
        )
        assertNotNull(DebugParameterValidator.validateText("0", parameter))
        assertNotNull(DebugParameterValidator.validateText("11", parameter))
        assertNull(DebugParameterValidator.validateText("5", parameter))
    }

    @Test
    fun `json validation reports nested field paths`() {
        val user = objectParameter(
            name = "user",
            fields = listOf(
                DebugParameter(
                    0, "age", "java.lang.Integer", DebugParameterKind.INT,
                    validationRules = listOf(
                        DebugValidationRule(DebugValidationKind.MIN, mapOf("value" to "1"))
                    )
                ),
                DebugParameter(
                    1, "name", "java.lang.String", DebugParameterKind.STRING
                )
            )
        )
        val issues = DebugParameterValidator.validateJson(
            """{"user":{"age":"abc","name":"Tom"}}""",
            listOf(user)
        )
        assertEquals(1, issues.size)
        assertEquals(listOf("user", "age"), issues.single().jsonPath)
        assertEquals("abc不是合法整数", issues.single().message)
    }

    @Test
    fun `json validation reports missing required and not null fields`() {
        val name = DebugParameter(
            0, "name", "java.lang.String", DebugParameterKind.STRING,
            validationRules = listOf(DebugValidationRule(DebugValidationKind.NOT_BLANK))
        )
        val issues = DebugParameterValidator.validateJson("""{"name":"  "}""", listOf(name))
        assertEquals("不能为空白", issues.single().message)

        val user = objectParameter(
            name = "user",
            fields = listOf(
                DebugParameter(
                    0, "id", "java.lang.Integer", DebugParameterKind.INT,
                    validationRules = listOf(DebugValidationRule(DebugValidationKind.NOT_NULL))
                )
            )
        )
        val missing = DebugParameterValidator.validateJson("""{"user":{}}""", listOf(user))
        assertEquals(listOf("user", "id"), missing.single().jsonPath)
        assertEquals("不能为空", missing.single().message)
    }

    @Test
    fun `range violations do not repeat the invalid value`() {
        val parameter = DebugParameter(
            0, "id", "java.lang.Integer", DebugParameterKind.INT,
            validationRules = listOf(
                DebugValidationRule(DebugValidationKind.MAX, mapOf("value" to "-2"))
            )
        )
        assertEquals("不能大于 -2", DebugParameterValidator.validateText("0", parameter))
    }

    @Test
    fun `json validation flags empty pattern and email defaults`() {
        val entity = DebugParameter(
            0, "entity", "demo.Entity", DebugParameterKind.OBJECT,
            fields = listOf(
                DebugParameter(
                    0, "id", "java.lang.Integer", DebugParameterKind.INT,
                    validationRules = listOf(
                        DebugValidationRule(DebugValidationKind.MAX, mapOf("value" to "23"))
                    )
                ),
                DebugParameter(
                    1, "type", "java.lang.String", DebugParameterKind.STRING,
                    validationRules = listOf(
                        DebugValidationRule(
                            DebugValidationKind.PATTERN,
                            mapOf("regexp" to "^(A|B|C)?$")
                        )
                    )
                ),
                DebugParameter(
                    2, "name", "java.lang.String", DebugParameterKind.STRING,
                    validationRules = listOf(DebugValidationRule(DebugValidationKind.NOT_BLANK))
                ),
                DebugParameter(
                    3, "email", "java.lang.String", DebugParameterKind.STRING,
                    validationRules = listOf(DebugValidationRule(DebugValidationKind.EMAIL))
                )
            )
        )
        val issues = DebugParameterValidator.validateJson(
            """{"entity":{"id":5,"type":"","name":"","email":""}}""",
            listOf(entity)
        )
        assertEquals(3, issues.size)
        assertEquals(listOf("entity", "type"), issues[0].jsonPath)
        assertEquals("格式不匹配：^(A|B|C)?$", issues[0].message)
        assertEquals("不能为空白", issues[1].message)
        assertEquals("不是合法的邮箱地址", issues[2].message)
    }

    @Test
    fun `json validation checks list size and element types`() {
        val element = DebugParameter(
            -1, "element", "java.lang.Integer", DebugParameterKind.INT
        )
        val list = DebugParameter(
            0, "ids", "java.util.List", DebugParameterKind.LIST,
            validationRules = listOf(
                DebugValidationRule(
                    DebugValidationKind.SIZE,
                    mapOf("min" to "2")
                )
            ),
            element = element
        )
        val tooShort = DebugParameterValidator.validateJson("""{"ids":[1]}""", listOf(list))
        assertEquals("长度不能少于 2", tooShort.single().message)

        val wrongType = DebugParameterValidator.validateJson("""{"ids":[1,"x"]}""", listOf(list))
        assertEquals(listOf("ids", "1"), wrongType.single().jsonPath)
        assertEquals("x不是合法整数", wrongType.single().message)
    }

    private fun stringParameter(
        name: String = "text",
        rules: List<DebugValidationRule>
    ) = DebugParameter(
        0, name, "java.lang.String", DebugParameterKind.STRING,
        validationRules = rules
    )

    private fun objectParameter(
        name: String,
        fields: List<DebugParameter>
    ) = DebugParameter(
        0, name, "demo.$name", DebugParameterKind.OBJECT,
        fields = fields
    )
}
