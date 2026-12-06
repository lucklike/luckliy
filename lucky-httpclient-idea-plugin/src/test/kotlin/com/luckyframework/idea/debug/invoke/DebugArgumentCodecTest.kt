package com.luckyframework.idea.debug.invoke

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DebugArgumentCodecTest {

    @Test
    fun `form encodes primitive literals`() {
        val parameters = listOf(
            parameter("name", "java.lang.String", DebugParameterKind.STRING),
            parameter("enabled", "boolean", DebugParameterKind.BOOLEAN),
            parameter("count", "int", DebugParameterKind.INT),
            parameter("total", "long", DebugParameterKind.LONG),
            parameter("ratio", "double", DebugParameterKind.DOUBLE),
            parameter("initial", "char", DebugParameterKind.CHAR),
            parameter("amount", "java.math.BigDecimal", DebugParameterKind.DECIMAL),
            parameter("huge", "java.math.BigInteger", DebugParameterKind.BIGINT)
        )

        val encoded = DebugArgumentCodec.encodeForm(
            mapOf(
                "name" to "lucky",
                "enabled" to "true",
                "count" to "42",
                "total" to "9007199254740993",
                "ratio" to "1.5",
                "initial" to "L",
                "amount" to "12.345",
                "huge" to "12345678901234567890"
            ),
            parameters
        )

        assertEquals("string", encoded[0].asJsonObject["type"].asString)
        assertEquals("lucky", encoded[0].asJsonObject["value"].asString)
        assertEquals("boolean", encoded[1].asJsonObject["type"].asString)
        assertTrue(encoded[1].asJsonObject["value"].asBoolean)
        assertEquals("int", encoded[2].asJsonObject["type"].asString)
        assertEquals(42L, encoded[2].asJsonObject["value"].asLong)
        assertEquals("long", encoded[3].asJsonObject["type"].asString)
        // long 以字符串传输，避免 JSON 数字精度丢失
        assertEquals("9007199254740993", encoded[3].asJsonObject["value"].asString)
        assertEquals("double", encoded[4].asJsonObject["type"].asString)
        assertEquals("char", encoded[5].asJsonObject["type"].asString)
        assertEquals("decimal", encoded[6].asJsonObject["type"].asString)
        assertEquals("bigint", encoded[7].asJsonObject["type"].asString)
    }

    @Test
    fun `form keeps empty string for string parameter`() {
        val encoded = DebugArgumentCodec.encodeForm(
            mapOf("name" to ""),
            listOf(parameter("name", "java.lang.String", DebugParameterKind.STRING))
        )
        assertEquals("string", encoded[0].asJsonObject["type"].asString)
        assertEquals("", encoded[0].asJsonObject["value"].asString)
    }

    @Test(expected = DebugArgumentCodec.CodecException::class)
    fun `form rejects empty required primitive`() {
        DebugArgumentCodec.encodeForm(
            mapOf("count" to ""),
            listOf(parameter("count", "int", DebugParameterKind.INT))
        )
    }

    @Test(expected = DebugArgumentCodec.CodecException::class)
    fun `form rejects invalid boolean`() {
        DebugArgumentCodec.encodeForm(
            mapOf("enabled" to "yes"),
            listOf(parameter("enabled", "boolean", DebugParameterKind.BOOLEAN))
        )
    }

    @Test(expected = DebugArgumentCodec.CodecException::class)
    fun `form rejects invalid base64`() {
        DebugArgumentCodec.encodeForm(
            mapOf("body" to "###"),
            listOf(parameter("body", "byte[]", DebugParameterKind.BYTES))
        )
    }

    @Test(expected = DebugArgumentCodec.CodecException::class)
    fun `form rejects unknown enum constant`() {
        DebugArgumentCodec.encodeForm(
            mapOf("status" to "CLOSED"),
            listOf(
                parameter(
                    "status",
                    "com.example.Status",
                    DebugParameterKind.ENUM,
                    enumConstants = listOf("OPEN", "CLOSED_BY_USER")
                )
            )
        )
    }

    @Test
    fun `form encodes list and object as raw json`() {
        val encoded = DebugArgumentCodec.encodeForm(
            mapOf(
                "ids" to "[1,2,3]",
                "query" to """{"page":1}"""
            ),
            listOf(
                parameter("ids", "java.util.List", DebugParameterKind.LIST),
                parameter("query", "com.example.Query", DebugParameterKind.OBJECT)
            )
        )
        assertEquals("list", encoded[0].asJsonObject["type"].asString)
        assertEquals(3, encoded[0].asJsonObject["value"].asJsonArray.size())
        assertEquals("object", encoded[1].asJsonObject["type"].asString)
        assertEquals("""{"page":1}""", encoded[1].asJsonObject["json"].asString)
    }

    @Test
    fun `json object encodes by parameter name`() {
        val encoded = DebugArgumentCodec.encodeJson(
            """{"name":"lucky","count":3}""",
            listOf(
                parameter("name", "java.lang.String", DebugParameterKind.STRING),
                parameter("count", "int", DebugParameterKind.INT)
            )
        )
        assertEquals("string", encoded[0].asJsonObject["type"].asString)
        assertEquals("lucky", encoded[0].asJsonObject["value"].asString)
        assertEquals("int", encoded[1].asJsonObject["type"].asString)
        assertEquals(3L, encoded[1].asJsonObject["value"].asLong)
    }

    @Test
    fun `json array encodes by position`() {
        val encoded = DebugArgumentCodec.encodeJson(
            """["lucky",7]""",
            listOf(
                parameter("name", "java.lang.String", DebugParameterKind.STRING),
                parameter("count", "int", DebugParameterKind.INT)
            )
        )
        assertEquals("lucky", encoded[0].asJsonObject["value"].asString)
        assertEquals(7L, encoded[1].asJsonObject["value"].asLong)
    }

    @Test(expected = DebugArgumentCodec.CodecException::class)
    fun `json array rejects size mismatch`() {
        DebugArgumentCodec.encodeJson(
            """["lucky"]""",
            listOf(
                parameter("name", "java.lang.String", DebugParameterKind.STRING),
                parameter("count", "int", DebugParameterKind.INT)
            )
        )
    }

    @Test(expected = DebugArgumentCodec.CodecException::class)
    fun `json object rejects missing required primitive`() {
        DebugArgumentCodec.encodeJson(
            """{"name":"lucky"}""",
            listOf(
                parameter("name", "java.lang.String", DebugParameterKind.STRING),
                parameter("count", "int", DebugParameterKind.INT)
            )
        )
    }

    @Test(expected = DebugArgumentCodec.CodecException::class)
    fun `unsupported parameter is rejected`() {
        DebugArgumentCodec.encodeForm(
            mapOf("stream" to "x"),
            listOf(
                parameter(
                    "stream",
                    "java.io.InputStream",
                    DebugParameterKind.UNSUPPORTED,
                    unsupportedReason = "P1 不支持流类型参数"
                )
            )
        )
    }

    @Test
    fun `form encodes java code parameter`() {
        val source = """
            import com.example.EventListener;

            public class LuckyDebugArg1 {
                public static EventListener create() throws Throwable {
                    return event -> System.out.println(event);
                }
            }
        """.trimIndent()

        val encoded = DebugArgumentCodec.encodeForm(
            mapOf("listener" to source),
            listOf(parameter("listener", "com.example.EventListener", DebugParameterKind.CODE))
        )

        val node = encoded[0].asJsonObject
        assertEquals("java", node["type"].asString)
        // className 供 launcher 错误提示与缓存；解析自源码里的 public class
        assertEquals("LuckyDebugArg1", node["className"].asString)
        assertEquals(source, node["source"].asString)
    }

    @Test(expected = DebugArgumentCodec.CodecException::class)
    fun `form rejects blank java code parameter`() {
        DebugArgumentCodec.encodeForm(
            mapOf("listener" to "  "),
            listOf(parameter("listener", "com.example.EventListener", DebugParameterKind.CODE))
        )
    }

    @Test(expected = DebugArgumentCodec.CodecException::class)
    fun `json mode rejects java code parameter`() {
        DebugArgumentCodec.encodeJson(
            """{"listener":{}}""",
            listOf(parameter("listener", "com.example.EventListener", DebugParameterKind.CODE))
        )
    }

    @Test
    fun `json mode rejects parameter without jackson creator`() {
        val page = parameter(
            "page",
            "com.example.Page",
            DebugParameterKind.OBJECT,
            jsonCreatable = false
        )

        val failure = try {
            DebugArgumentCodec.encodeJson("""{"page":{"pageNum":0}}""", listOf(page))
            null
        } catch (e: DebugArgumentCodec.CodecException) {
            e
        }

        // 自动模式选择之外的手动 Json/Form 切换也不能落到运行期反序列化异常
        assertNotNull(failure)
        assertTrue(failure!!.message.orEmpty().contains("无法由 JSON 构造"))
    }

    @Test
    fun `label java mode encodes parameter without jackson creator`() {
        val page = parameter(
            "page",
            "com.example.Page",
            DebugParameterKind.OBJECT,
            jsonCreatable = false
        )
        val source = "public class LuckyDebugArg0 {" +
            " public static com.example.Page create() { return null; } }"

        val encoded = DebugArgumentCodec.encodeLabel(
            listOf(DebugLabelInput(0, DebugLabelMode.JAVA, source)),
            listOf(page)
        )

        // 默认 Java 模式仍可正常提交，由 launcher 编译 create()
        assertEquals("java", encoded[0].asJsonObject["type"].asString)
        assertEquals(source, encoded[0].asJsonObject["source"].asString)
    }

    @Test
    fun `label text round trips java code as is`() {
        val listener = parameter("listener", "com.example.EventListener", DebugParameterKind.CODE)
        val source = "public class L {\n    public static X create() { return null; }\n}"

        // Java 代码不是 JSON，缩进与换行必须原样保留
        assertEquals(source, DebugArgumentCodec.formValueOfLabelText(listener, source))
        // JSON 模板里没有代码参数，Label 页始终使用骨架
        assertNull(DebugArgumentCodec.labelTextOfJsonValue(listener, """{"listener":{}}"""))
    }

    @Test
    fun `json form values skip java code parameters`() {
        val parameters = listOf(
            parameter("token", "java.lang.String", DebugParameterKind.STRING),
            parameter("listener", "com.example.EventListener", DebugParameterKind.CODE)
        )

        val values = DebugArgumentCodec.formValuesOfJsonText(
            parameters,
            """{"token":"a","listener":{"x":1}}"""
        )
        assertEquals(setOf("token"), values.keys)

        // 模式切换不能把 Java 代码写进整段 JSON
        val merged = DebugArgumentCodec.jsonTextWithFormValues(
            parameters,
            mapOf("token" to "b", "listener" to "class L {}"),
            """{"token":"a"}"""
        )
        assertFalse(merged.contains("listener"))
        assertTrue(merged.contains("\"token\": \"b\""))
    }

    @Test
    fun `example hint follows parameter kind`() {
        assertEquals(
            "text",
            DebugArgumentCodec.exampleOf(parameter("name", "java.lang.String", DebugParameterKind.STRING))
        )
        assertEquals(
            "true / false",
            DebugArgumentCodec.exampleOf(parameter("enabled", "boolean", DebugParameterKind.BOOLEAN))
        )
        assertEquals(
            "OPEN",
            DebugArgumentCodec.exampleOf(
                parameter(
                    "status",
                    "com.example.Status",
                    DebugParameterKind.ENUM,
                    enumConstants = listOf("OPEN", "CLOSED")
                )
            )
        )
        assertEquals(
            "{\"key\": \"value\"}",
            DebugArgumentCodec.exampleOf(parameter("query", "java.util.Map", DebugParameterKind.MAP))
        )
        assertEquals(
            "P1 不支持流类型参数",
            DebugArgumentCodec.exampleOf(
                parameter(
                    "stream",
                    "java.io.InputStream",
                    DebugParameterKind.UNSUPPORTED,
                    unsupportedReason = "P1 不支持流类型参数"
                )
            )
        )
    }

    @Test
    fun `sample json mirrors parameter names`() {
        val text = DebugArgumentCodec.sampleJson(
            listOf(
                parameter("name", "java.lang.String", DebugParameterKind.STRING),
                parameter("ids", "java.util.List", DebugParameterKind.LIST),
                parameter("query", "com.example.Query", DebugParameterKind.OBJECT),
                parameter(
                    "status",
                    "com.example.Status",
                    DebugParameterKind.ENUM,
                    enumConstants = listOf("OPEN", "CLOSED")
                )
            )
        )

        val root = JsonParser.parseString(DebugArgumentCodec.stripComments(text)).asJsonObject
        assertEquals(setOf("name", "ids", "query", "status"), root.keySet())
        assertTrue(root["ids"].isJsonArray)
        assertTrue(root["query"].isJsonObject)
        assertEquals("OPEN", root["status"].asString)
    }

    @Test
    fun `sample json expands nested fields`() {
        val text = DebugArgumentCodec.sampleJson(
            listOf(
                parameter(
                    "request",
                    "com.example.WeatherRequest",
                    DebugParameterKind.OBJECT,
                    description = "天气查询请求",
                    fields = listOf(
                        parameter("city", "java.lang.String", DebugParameterKind.STRING, description = "城市名"),
                        parameter(
                            "location",
                            "com.example.Location",
                            DebugParameterKind.OBJECT,
                            fields = listOf(parameter("lat", "double", DebugParameterKind.DOUBLE))
                        ),
                        parameter(
                            "days",
                            "java.util.List",
                            DebugParameterKind.LIST,
                            element = parameter(
                                "element",
                                "com.example.Day",
                                DebugParameterKind.OBJECT,
                                fields = listOf(
                                    parameter("date", "java.lang.String", DebugParameterKind.STRING)
                                )
                            )
                        )
                    )
                )
            )
        )

        // 模板保持纯 JSON：字段类型与说明由悬停文档提供，不再写入注释
        assertFalse(text.contains("//"))
        assertTrue(text.contains("\"city\": \"\""))

        // 骨架本身就是可执行 JSON
        val request = JsonParser.parseString(text)
            .asJsonObject["request"].asJsonObject
        assertEquals("", request["city"].asString)
        assertEquals(0.0, request["location"].asJsonObject["lat"].asDouble, 0.0)
        assertEquals(1, request["days"].asJsonArray.size())
        assertEquals("", request["days"].asJsonArray[0].asJsonObject["date"].asString)
    }

    @Test
    fun `json mode accepts the commented template`() {
        val parameters = listOf(
            parameter("name", "java.lang.String", DebugParameterKind.STRING),
            parameter("count", "int", DebugParameterKind.INT)
        )

        val encoded = DebugArgumentCodec.encodeJson(DebugArgumentCodec.sampleJson(parameters), parameters)

        assertEquals("", encoded[0].asJsonObject["value"].asString)
        assertEquals(0L, encoded[1].asJsonObject["value"].asLong)
    }

    @Test
    fun `strip comments keeps slashes inside strings`() {
        val text = """
            {
              // 行注释
              "url": "http://example.com/a",
              "path": "c:/temp/*keep*/" /* 块注释 */
            }
        """.trimIndent()

        val stripped = DebugArgumentCodec.stripComments(text)
        assertFalse(stripped.contains("行注释"))
        assertFalse(stripped.contains("块注释"))

        val root = JsonParser.parseString(stripped).asJsonObject
        assertEquals("http://example.com/a", root["url"].asString)
        assertEquals("c:/temp/*keep*/", root["path"].asString)
    }

    @Test
    fun `form template fills object list skeleton`() {
        val days = parameter(
            "days",
            "java.util.List",
            DebugParameterKind.LIST,
            element = parameter(
                "element",
                "com.example.Day",
                DebugParameterKind.OBJECT,
                fields = listOf(
                    parameter("date", "java.lang.String", DebugParameterKind.STRING, description = "日期"),
                    parameter("count", "int", DebugParameterKind.INT)
                )
            )
        )

        val text = DebugArgumentCodec.formTemplateOf(days)
        assertTrue(text.contains("// String · 日期"))

        val array = JsonParser.parseString(DebugArgumentCodec.stripComments(text)).asJsonArray
        assertEquals(1, array.size())
        assertEquals("", array[0].asJsonObject["date"].asString)
        assertEquals(0, array[0].asJsonObject["count"].asInt)
    }

    @Test
    fun `form template keeps containers empty without element structure`() {
        assertEquals(
            "[]",
            DebugArgumentCodec.formTemplateOf(parameter("ids", "java.util.List", DebugParameterKind.LIST))
        )
        assertEquals(
            "{}",
            DebugArgumentCodec.formTemplateOf(parameter("query", "com.example.Query", DebugParameterKind.OBJECT))
        )
    }

    @Test
    fun `field element converts form text for object assembly`() {
        assertEquals(
            "Shanghai",
            DebugArgumentCodec.fieldElement(
                parameter("city", "java.lang.String", DebugParameterKind.STRING),
                "Shanghai"
            ).asString
        )
        assertEquals(
            42,
            DebugArgumentCodec.fieldElement(parameter("count", "int", DebugParameterKind.INT), "42").asInt
        )
        assertEquals(
            31.2,
            DebugArgumentCodec.fieldElement(parameter("lat", "double", DebugParameterKind.DOUBLE), "31.2").asDouble,
            0.0
        )
        assertTrue(
            DebugArgumentCodec.fieldElement(
                parameter("enabled", "boolean", DebugParameterKind.BOOLEAN),
                "true"
            ).asBoolean
        )
        // long 在协议里是字符串，组装 JSON 时必须还原成数字
        val total = DebugArgumentCodec.fieldElement(
            parameter("total", "long", DebugParameterKind.LONG),
            "9007199254740993"
        )
        assertTrue(total.asJsonPrimitive.isNumber)
        assertEquals(9007199254740993L, total.asLong)
        assertEquals(
            2,
            DebugArgumentCodec.fieldElement(
                parameter("ids", "java.util.List", DebugParameterKind.LIST),
                "[1,2]"
            ).asJsonArray.size()
        )
    }

    @Test
    fun `label template renders a single parameter value`() {
        val request = parameter(
            "request",
            "com.example.Query",
            DebugParameterKind.OBJECT,
            fields = listOf(
                parameter("city", "java.lang.String", DebugParameterKind.STRING),
                parameter("count", "int", DebugParameterKind.INT)
            )
        )
        val objectText = DebugArgumentCodec.labelTemplateOf(request)
        val root = JsonParser.parseString(objectText).asJsonObject
        assertEquals("", root["city"].asString)
        assertEquals(0, root["count"].asInt)

        // 标量参数给空字面量，编辑器内容始终是合法 JSON
        assertEquals(
            "\"\"",
            DebugArgumentCodec.labelTemplateOf(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        )
        assertEquals(
            "[]",
            DebugArgumentCodec.labelTemplateOf(parameter("ids", "java.util.List", DebugParameterKind.LIST))
        )
    }

    @Test
    fun `label text round trips form values including chinese`() {
        val name = parameter("name", "java.lang.String", DebugParameterKind.STRING)
        // 表单值补引号后才能被 JSON 编辑器解析，回读时去引号恢复原值
        assertEquals("\"中文名称\"", DebugArgumentCodec.labelTextOfFormValue(name, "中文名称"))
        assertEquals("中文名称", DebugArgumentCodec.formValueOfLabelText(name, "\"中文名称\""))

        val count = parameter("count", "int", DebugParameterKind.INT)
        assertEquals("42", DebugArgumentCodec.formValueOfLabelText(count, "42"))

        val query = parameter("query", "com.example.Query", DebugParameterKind.OBJECT)
        assertEquals(
            "{\"city\":\"Shanghai\"}",
            DebugArgumentCodec.formValueOfLabelText(query, "{ \"city\": \"Shanghai\" }")
        )
    }

    @Test(expected = DebugArgumentCodec.CodecException::class)
    fun `label text rejects invalid json`() {
        DebugArgumentCodec.formValueOfLabelText(
            parameter("count", "int", DebugParameterKind.INT),
            "{not json}"
        )
    }

    @Test
    fun `label text picks the parameter value from the json template`() {
        val parameters = listOf(
            parameter("token", "java.lang.String", DebugParameterKind.STRING),
            parameter(
                "request",
                "com.example.Query",
                DebugParameterKind.OBJECT,
                fields = listOf(parameter("city", "java.lang.String", DebugParameterKind.STRING))
            )
        )
        val json = DebugArgumentCodec.sampleJson(parameters)
        val request = DebugArgumentCodec.labelTextOfJsonValue(parameters[1], json)
        assertNotNull(request)
        assertTrue(request!!.contains("\"city\""))
        assertEquals("\"\"", DebugArgumentCodec.labelTextOfJsonValue(parameters[0], json))
        // 缺失的参数与非对象文本都回退到模板
        assertEquals(null, DebugArgumentCodec.labelTextOfJsonValue(parameters[0].copy(name = "missing"), json))
        assertEquals(null, DebugArgumentCodec.labelTextOfJsonValue(parameters[0], "[1,2]"))
    }

    @Test
    fun `json text yields form values including containers`() {
        val parameters = listOf(
            parameter("token", "java.lang.String", DebugParameterKind.STRING),
            parameter("count", "int", DebugParameterKind.INT),
            parameter(
                "request",
                "com.example.Query",
                DebugParameterKind.OBJECT,
                fields = listOf(parameter("city", "java.lang.String", DebugParameterKind.STRING))
            )
        )
        val values = DebugArgumentCodec.formValuesOfJsonText(
            parameters,
            """{"token":"中文","count":42,"request":{"city":"Shanghai"}}"""
        )
        assertEquals("中文", values["token"])
        assertEquals("42", values["count"])
        assertEquals("""{"city":"Shanghai"}""", values["request"])
        // 缺失的参数不进入结果，切换时不覆盖目标模式的已有内容
        assertFalse(values.containsKey("missing"))
        // 数组按位置读取
        val positional = DebugArgumentCodec.formValuesOfJsonText(parameters.take(2), """["a",7]""")
        assertEquals("a", positional["token"])
        assertEquals("7", positional["count"])
        assertTrue(DebugArgumentCodec.formValuesOfJsonText(parameters, "{not json}").isEmpty())
    }

    @Test
    fun `form values merge into json text and keep untouched keys`() {
        val parameters = listOf(
            parameter("token", "java.lang.String", DebugParameterKind.STRING),
            parameter("count", "int", DebugParameterKind.INT),
            parameter("request", "com.example.Query", DebugParameterKind.OBJECT)
        )
        val base = """
            {
              // 手写注释
              "count": 1,
              "request": {"city": "Shanghai"}
            }
        """.trimIndent()
        val merged = DebugArgumentCodec.jsonTextWithFormValues(
            parameters,
            mapOf("token" to "中文", "count" to "2", "request" to """{"city":"Beijing"}"""),
            base
        )
        val root = JsonParser.parseString(merged).asJsonObject
        assertEquals("中文", root["token"].asString)
        assertEquals(2, root["count"].asInt)
        assertEquals("Beijing", root.getAsJsonObject("request")["city"].asString)

        // 值未变时原样返回，手写注释与格式都保留
        assertEquals(
            base,
            DebugArgumentCodec.jsonTextWithFormValues(
                parameters,
                mapOf("count" to "1", "request" to """{"city": "Shanghai"}"""),
                base
            )
        )
    }

    @Test
    fun `empty form values clear existing json keys`() {
        val parameters = listOf(
            parameter("token", "java.lang.String", DebugParameterKind.STRING),
            parameter("count", "int", DebugParameterKind.INT)
        )
        val merged = DebugArgumentCodec.jsonTextWithFormValues(
            parameters,
            mapOf("token" to "", "count" to ""),
            """{"token":"x","count":3}"""
        )
        val root = JsonParser.parseString(merged).asJsonObject
        // 字符串保留空串键，数字清掉旧值，launcher 按缺省处理
        assertEquals("", root["token"].asString)
        assertFalse(root.has("count"))
    }

    @Test
    fun `label json text fills empty fields from template`() {
        val request = parameter(
            "request",
            "demo.ChatRequest",
            DebugParameterKind.OBJECT,
            fields = listOf(
                parameter("model", "java.lang.String", DebugParameterKind.STRING),
                parameter(
                    "messages",
                    "java.util.List<demo.Message>",
                    DebugParameterKind.LIST,
                    element = parameter(
                        "element",
                        "demo.Message",
                        DebugParameterKind.OBJECT,
                        fields = listOf(
                            parameter("role", "java.lang.String", DebugParameterKind.STRING),
                            parameter("content", "java.lang.String", DebugParameterKind.STRING)
                        )
                    )
                ),
                parameter("stream", "java.lang.Boolean", DebugParameterKind.BOOLEAN),
                parameter(
                    "thinking",
                    "demo.Thinking",
                    DebugParameterKind.OBJECT,
                    fields = listOf(parameter("type", "java.lang.String", DebugParameterKind.STRING))
                ),
                parameter("reasoning_effort", "java.lang.String", DebugParameterKind.STRING),
                parameter("max_tokens", "java.lang.Integer", DebugParameterKind.INT)
            )
        )
        // 表单会跳过留空字段，只给出 messages；模板要补齐其余字段并保留表单值
        val text = DebugArgumentCodec.labelJsonTextOfFormValue(
            request,
            """{"messages":[{"role":"user","content":"hi"}]}"""
        )
        val json = JsonParser.parseString(text).asJsonObject
        assertEquals(
            setOf("model", "messages", "stream", "thinking", "reasoning_effort", "max_tokens"),
            json.keySet()
        )
        assertEquals("", json["model"].asString)
        assertFalse(json["stream"].asBoolean)
        assertEquals("", json["thinking"].asJsonObject["type"].asString)
        assertEquals(0, json["max_tokens"].asInt)
        val message = json["messages"].asJsonArray[0].asJsonObject
        assertEquals("user", message["role"].asString)
        assertEquals("hi", message["content"].asString)
    }

    private fun parameter(
        name: String,
        typeName: String,
        kind: DebugParameterKind,
        enumConstants: List<String> = emptyList(),
        unsupportedReason: String? = null,
        description: String? = null,
        fields: List<DebugParameter> = emptyList(),
        element: DebugParameter? = null,
        jsonCreatable: Boolean = true
    ) = DebugParameter(
        index = 0,
        name = name,
        typeName = typeName,
        kind = kind,
        enumConstants = enumConstants,
        unsupportedReason = unsupportedReason,
        description = description,
        fields = fields,
        element = element,
        jsonCreatable = jsonCreatable
    )
}
