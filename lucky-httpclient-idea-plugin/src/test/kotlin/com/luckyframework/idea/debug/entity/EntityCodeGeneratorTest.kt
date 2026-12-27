package com.luckyframework.idea.debug.entity

import com.google.gson.JsonElement
import com.google.gson.JsonPrimitive
import com.luckyframework.idea.debug.ui.DebugDataFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [EntityCodeGenerator] 与 [EntityJavaNames] 的规则：
 *
 * - 命名清洗、默认包名/类名、关键字与保留类型名；
 * - 单文件静态内部类、独立文件与泛型包装类（BaseResult<T>）三种多级结构输出；
 * - 属性相同或存在包含关系的类会自动合并并共享同一个类型；
 * - 类型推断（整数/长整数/大数/小数、数组并集、全 null/空集合/混合类型的 TODO 回退）；
 * - Lombok 注解覆盖关系与手动 getter/setter/toString 补齐；
 * - 各序列化框架注解保留原始 key，Fastjson 与 Fastjson2 同时选中不产生 import 冲突。
 */
class EntityCodeGeneratorTest {

    @Test
    fun `java names validate identifiers packages and reserved types`() {
        assertTrue(EntityJavaNames.isKeyword("class"))
        assertTrue(EntityJavaNames.isKeyword("true"))
        assertFalse(EntityJavaNames.isKeyword("value"))

        assertTrue(EntityJavaNames.isValidIdentifier("userName"))
        assertFalse(EntityJavaNames.isValidIdentifier("1abc"))
        assertFalse(EntityJavaNames.isValidIdentifier("class"))
        assertFalse(EntityJavaNames.isValidIdentifier(""))
        assertFalse(EntityJavaNames.isValidIdentifier("a-b"))

        assertTrue(EntityJavaNames.isValidPackageName("com.example.response"))
        assertFalse(EntityJavaNames.isValidPackageName("com..example"))
        assertFalse(EntityJavaNames.isValidPackageName("com.1example"))
        assertFalse(EntityJavaNames.isValidPackageName("com.class"))
        assertFalse(EntityJavaNames.isValidPackageName("  "))

        assertTrue(EntityJavaNames.isValidClassName("OrderResponse"))
        assertFalse(EntityJavaNames.isValidClassName("String"))
        assertFalse(EntityJavaNames.isValidClassName("Data"))
        assertFalse(EntityJavaNames.isValidClassName("JsonProperty"))

        assertEquals("com.example.api.response", EntityJavaNames.defaultPackageName("com.example.api"))
        assertEquals("response", EntityJavaNames.defaultPackageName(""))
        assertEquals("response", EntityJavaNames.defaultPackageName(null))
        assertEquals("com.a.response", EntityJavaNames.defaultPackageName("  com.a  "))

        assertEquals("GetUserInfoResponse", EntityJavaNames.defaultClassName("getUserInfo"))
        assertEquals("UserUrlResponse", EntityJavaNames.defaultClassName("user_url"))
        assertEquals("GetURLResponse", EntityJavaNames.defaultClassName("getURL"))
        assertEquals("UrlResponse", EntityJavaNames.defaultClassName("url"))
        assertEquals("Response", EntityJavaNames.defaultClassName(""))

        assertEquals("Url", EntityJavaNames.toUpperCamelCase("URL"))
        assertEquals("UserName", EntityJavaNames.toUpperCamelCase("user_name"))
        assertEquals("Id", EntityJavaNames.toUpperCamelCase("@id"))
        assertEquals("Item123", EntityJavaNames.toUpperCamelCase("123"))
        assertEquals("", EntityJavaNames.toUpperCamelCase("---"))

        assertEquals("userName", EntityJavaNames.sanitizeFieldName("userName"))
        assertEquals("userName", EntityJavaNames.sanitizeFieldName("user_name"))
        assertEquals("firstName", EntityJavaNames.sanitizeFieldName("first name"))
        assertEquals("url", EntityJavaNames.sanitizeFieldName("URL"))
        assertEquals("id", EntityJavaNames.sanitizeFieldName("@id"))
        assertEquals("classValue", EntityJavaNames.sanitizeFieldName("class"))
        assertEquals("field123", EntityJavaNames.sanitizeFieldName("123"))
        assertEquals("field", EntityJavaNames.sanitizeFieldName("---"))
        assertEquals("field", EntityJavaNames.sanitizeFieldName(""))

        assertEquals("user_name", EntityJavaNames.fieldName("user_name", FieldNamingStrategy.SAME_AS_DATA))
        assertEquals("userName", EntityJavaNames.fieldName("userName", FieldNamingStrategy.SAME_AS_DATA))
        assertEquals("classValue", EntityJavaNames.fieldName("class", FieldNamingStrategy.SAME_AS_DATA))
        assertEquals("id", EntityJavaNames.fieldName("@id", FieldNamingStrategy.SAME_AS_DATA))
        assertEquals("userName", EntityJavaNames.fieldName("user_name", FieldNamingStrategy.CAMEL_CASE))
        assertEquals("user_name", EntityJavaNames.fieldName("userName", FieldNamingStrategy.SNAKE_CASE))
        assertEquals("user_name", EntityJavaNames.fieldName("user_name", FieldNamingStrategy.SNAKE_CASE))
        assertEquals("http_response", EntityJavaNames.fieldName("HTTPResponse", FieldNamingStrategy.SNAKE_CASE))
        assertEquals("user_id", EntityJavaNames.fieldName("userID", FieldNamingStrategy.SNAKE_CASE))
        assertEquals("class_value", EntityJavaNames.fieldName("class", FieldNamingStrategy.SNAKE_CASE))
        assertEquals("field_123", EntityJavaNames.fieldName("123", FieldNamingStrategy.SNAKE_CASE))
        assertEquals("field", EntityJavaNames.fieldName("---", FieldNamingStrategy.SNAKE_CASE))
    }

    @Test
    fun `generates single file with static inner classes and lombok data`() {
        val outcome = EntityCodeGenerator.generate(
            json(
                """
                {
                  "id": 1,
                  "userName": "alice",
                  "price": 12.5,
                  "tags": ["a", "b"],
                  "address": {"city": "Shanghai", "zip": 200000},
                  "items": [{"sku": "x", "quantity": 2}]
                }
                """.trimIndent()
            ),
            config(
                className = "UserResponse",
                sourceDescription = "DemoApi#getUser (JSON)"
            )
        )
        assertFalse(outcome.rootIsArray)
        assertEquals("UserResponse", outcome.rootClassName)
        assertEquals(1, outcome.files.size)
        val file = outcome.files.first()
        assertEquals("UserResponse.java", file.fileName)
        assertEquals("com/example/response/UserResponse.java", file.relativePath)
        val content = file.content
        assertTrue(content.startsWith("package com.example.response;\n\n"))
        assertTrue(content.contains("import java.math.BigDecimal;"))
        assertTrue(content.contains("import java.util.List;"))
        assertTrue(content.contains("import lombok.Data;"))
        assertTrue(content.contains("/**\n * 由调试结果自动生成的实体类。\n * <p>来源：DemoApi#getUser (JSON)\n */"))
        assertTrue(content.contains("@Data\npublic class UserResponse {"))
        assertTrue(content.contains("private Integer id;"))
        assertTrue(content.contains("private String userName;"))
        assertTrue(content.contains("private BigDecimal price;"))
        assertTrue(content.contains("private List<String> tags;"))
        assertTrue(content.contains("private AddressInfo address;"))
        assertTrue(content.contains("private List<Item> items;"))
        assertTrue(content.contains("示例值：\"alice\""))
        assertTrue(content.contains("public static class AddressInfo {"))
        assertTrue(content.contains("public static class Item {"))
        assertTrue(content.contains("private String city;"))
        assertTrue(content.contains("private Integer zip;"))
        assertTrue(content.contains("private String sku;"))
        assertTrue(content.contains("private Integer quantity;"))
        assertFalse(content.contains("public String getUserName()"))
        assertFalse(content.contains("toString()"))
        assertFalse(content.contains("// TODO:"))
    }

    @Test
    fun `generates separate files with imports and package per class`() {
        val outcome = EntityCodeGenerator.generate(
            json(
                """
                {
                  "id": 1,
                  "userName": "alice",
                  "price": 12.5,
                  "tags": ["a", "b"],
                  "address": {"city": "Shanghai", "zip": 200000},
                  "items": [{"sku": "x", "quantity": 2}]
                }
                """.trimIndent()
            ),
            config(className = "UserResponse", nestedMode = NestedClassMode.SEPARATE_CLASS)
        )
        assertEquals(
            listOf("UserResponse.java", "AddressInfo.java", "Item.java"),
            outcome.files.map { it.fileName }
        )
        outcome.files.forEach { file ->
            assertEquals("com.example.response", file.packageName)
            assertTrue(file.content.startsWith("package com.example.response;\n\n"))
            assertTrue(file.content.contains("public class ${file.className} {"))
            assertFalse(file.content.contains("public static class"))
            assertTrue(file.content.endsWith("\n"))
        }
        val root = outcome.files.first().content
        assertTrue(root.contains("import java.math.BigDecimal;"))
        assertTrue(root.contains("import java.util.List;"))
        assertTrue(root.contains("private AddressInfo address;"))
        assertTrue(root.contains("private List<Item> items;"))
        val address = outcome.files[1].content
        assertTrue(address.contains("private String city;"))
        assertTrue(address.contains("private Integer zip;"))
        assertFalse(address.contains("package com.example.response;\n\n\n"))
        val item = outcome.files[2].content
        assertTrue(item.contains("private String sku;"))
        assertTrue(item.contains("private Integer quantity;"))
    }

    @Test
    fun `root array generates list entity and merges element fields`() {
        val outcome = EntityCodeGenerator.generate(
            json(
                """
                [
                  {"id": 1, "name": "a", "extra": true},
                  {"id": 2, "score": 1.5, "extra": null}
                ]
                """.trimIndent()
            ),
            config(className = "ListItemResponse")
        )
        assertTrue(outcome.rootIsArray)
        assertEquals("ListItemResponse", outcome.rootClassName)
        val content = outcome.files.single().content
        val idIndex = content.indexOf("private Integer id;")
        val nameIndex = content.indexOf("private String name;")
        val extraIndex = content.indexOf("private Boolean extra;")
        val scoreIndex = content.indexOf("private BigDecimal score;")
        assertTrue(idIndex >= 0 && nameIndex > idIndex && extraIndex > nameIndex && scoreIndex > extraIndex)
    }

    @Test
    fun `null empty arrays objects and mixed types fall back with todo notes`() {
        val outcome = EntityCodeGenerator.generate(
            json(
                """
                [
                  {
                    "allNull": null,
                    "emptyArray": [],
                    "emptyObject": {},
                    "mixedScalar": 1,
                    "inconsistent": [{"a": 1}, [1]],
                    "arrayOfNulls": [null, null],
                    "emptyArrayObject": [{}]
                  },
                  {
                    "mixedScalar": "two"
                  }
                ]
                """.trimIndent()
            ),
            config(className = "EdgeResponse", useLombok = false, lombok = emptySet())
        )
        val content = outcome.files.single().content
        assertTrue(content.contains("private Object allNull; // TODO: 缺少可用样例值（全为 null），类型无法推断"))
        assertTrue(content.contains("private List<Object> emptyArray; // TODO: 数组没有样本元素，元素类型无法推断"))
        assertTrue(content.contains("private Object emptyObject; // TODO: 对象没有字段，无法推断结构"))
        assertTrue(content.contains("private Object mixedScalar; // TODO: 样例值存在多种类型，已回退为 Object"))
        assertTrue(
            content.contains(
                "private List<Object> inconsistent; // TODO: 数组元素类型无法推断，已回退为 List<Object>"
            )
        )
        assertTrue(
            content.contains(
                "private List<Object> arrayOfNulls; // TODO: 数组元素类型无法推断，已回退为 List<Object>"
            )
        )
        assertTrue(
            content.contains(
                "private List<Object> emptyArrayObject; // TODO: 数组元素类型无法推断，已回退为 List<Object>"
            )
        )
        assertTrue(content.contains("import java.util.List;"))
    }

    @Test
    fun `numeric types promote to widest integer and decimal`() {
        val outcome = EntityCodeGenerator.generate(
            json(
                """
                {
                  "intVal": 1,
                  "longVal": 3000000000,
                  "bigIntVal": 123456789012345678901234567890,
                  "decimalVal": 1.5,
                  "expVal": 1e3,
                  "intLongMix": [1, 3000000000],
                  "negative": -42
                }
                """.trimIndent()
            ),
            config(className = "NumberResponse")
        )
        val content = outcome.files.single().content
        assertTrue(content.contains("private Integer intVal;"))
        assertTrue(content.contains("private Long longVal;"))
        assertTrue(content.contains("private BigInteger bigIntVal;"))
        assertTrue(content.contains("private BigDecimal decimalVal;"))
        assertTrue(content.contains("private BigDecimal expVal;"))
        assertTrue(content.contains("private List<Long> intLongMix;"))
        assertTrue(content.contains("private Integer negative;"))
        assertTrue(content.contains("import java.math.BigInteger;"))
        assertTrue(content.contains("import java.math.BigDecimal;"))
    }

    @Test
    fun `default naming keeps data keys and annotates mismatched fields`() {
        val outcome = EntityCodeGenerator.generate(
            json(
                """
                {
                  "user_name": "a",
                  "userName": "b",
                  "class": 1,
                  "@id": 2,
                  "123": 3,
                  "@class": 4
                }
                """.trimIndent()
            ),
            config(
                className = "FieldResponse",
                serialization = setOf(SerializationFramework.JACKSON)
            )
        )
        val content = outcome.files.single().content
        assertTrue(content.contains("private String user_name;"))
        assertTrue(content.contains("private String userName;"))
        assertTrue(content.contains("private Integer classValue;"))
        assertTrue(content.contains("private Integer classValue2;"))
        assertTrue(content.contains("private Integer id;"))
        assertTrue(content.contains("private Integer field123;"))
        // 显式选择框架后所有字段都标注原始 key（包括与字段名一致的 key）
        assertTrue(content.contains("@JsonProperty(\"user_name\")"))
        assertTrue(content.contains("@JsonProperty(\"userName\")"))
        // key 与字段名不一致时同样保留原始 key
        assertTrue(content.contains("@JsonProperty(\"class\")"))
        assertTrue(content.contains("@JsonProperty(\"@id\")"))
        assertTrue(content.contains("@JsonProperty(\"123\")"))
        assertTrue(content.contains("@JsonProperty(\"@class\")"))
        assertTrue(content.contains("import com.fasterxml.jackson.annotation.JsonProperty;"))
        assertTrue(content.contains("原始字段：<code>class</code>"))
        assertTrue(content.contains("原始字段：<code>@id</code>"))
        assertTrue(content.contains("原始字段：<code>@class</code>"))
        assertTrue(content.contains("原始字段：<code>123</code>"))
        assertFalse(content.contains("原始字段：<code>user_name</code>"))
    }

    @Test
    fun `mismatched field names require selecting a serialization framework`() {
        val data = json("""{"@id": 1, "user_name": "a", "child": {"zip_code": "1"}}""")
        assertTrue(EntityCodeGenerator.hasFieldNameMismatch(data, FieldNamingStrategy.SAME_AS_DATA))
        assertTrue(EntityCodeGenerator.hasFieldNameMismatch(data, FieldNamingStrategy.CAMEL_CASE))
        assertTrue(EntityCodeGenerator.hasFieldNameMismatch(data, FieldNamingStrategy.SNAKE_CASE))
        assertFalse(
            EntityCodeGenerator.hasFieldNameMismatch(
                json("""{"userId": 1, "child": {"name": "a"}}"""),
                FieldNamingStrategy.SAME_AS_DATA
            )
        )

        // key 与字段名不一致且未选择框架时拒绝生成
        assertThrows(EntityGenerationException::class.java) {
            EntityCodeGenerator.generate(data, config(className = "NoFrameworkResponse"))
        }
        assertThrows(EntityGenerationException::class.java) {
            EntityCodeGenerator.generate(
                json("""{"user_name": "a"}"""),
                config(
                    className = "CamelNoFrameworkResponse",
                    fieldNamingStrategy = FieldNamingStrategy.CAMEL_CASE
                )
            )
        }

        // key 与字段名全部一致时无需选择框架，也不生成序列化注解
        val plain = EntityCodeGenerator.generate(
            json("""{"userId": 1, "child": {"name": "a"}}"""),
            config(className = "PlainResponse")
        ).files.single().content
        assertFalse(plain.contains("@JsonProperty"))

        // 选择框架后按所选框架标注原始 key
        val annotated = EntityCodeGenerator.generate(
            data,
            config(
                className = "FrameworkResponse",
                serialization = setOf(SerializationFramework.GSON)
            )
        ).files.single().content
        assertTrue(annotated.contains("@SerializedName(\"@id\")"))
        assertTrue(annotated.contains("@SerializedName(\"user_name\")"))
        assertTrue(annotated.contains("@SerializedName(\"zip_code\")"))
        assertFalse(annotated.contains("@JsonProperty"))
    }

    @Test
    fun `camel case naming converts keys and annotates mismatches`() {
        val outcome = EntityCodeGenerator.generate(
            json("""{"user_name": "a", "userName": "b", "@id": 2, "first name": 3}"""),
            config(
                className = "CamelResponse",
                fieldNamingStrategy = FieldNamingStrategy.CAMEL_CASE,
                serialization = setOf(SerializationFramework.JACKSON)
            )
        )
        val content = outcome.files.single().content
        assertTrue(content.contains("private String userName;"))
        assertTrue(content.contains("private String userName2;"))
        assertTrue(content.contains("private Integer id;"))
        assertTrue(content.contains("private Integer firstName;"))
        assertTrue(content.contains("@JsonProperty(\"user_name\")"))
        assertTrue(content.contains("@JsonProperty(\"userName\")"))
        assertTrue(content.contains("@JsonProperty(\"@id\")"))
        assertTrue(content.contains("@JsonProperty(\"first name\")"))
        assertTrue(content.contains("import com.fasterxml.jackson.annotation.JsonProperty;"))
    }

    @Test
    fun `snake case naming converts keys and annotates mismatches`() {
        val outcome = EntityCodeGenerator.generate(
            json(
                """{"userName": "a", "user_name": "b", "@id": 2, "HTTPResponse": 3, "class": 4, "123": 5}"""
            ),
            config(
                className = "SnakeResponse",
                fieldNamingStrategy = FieldNamingStrategy.SNAKE_CASE,
                serialization = setOf(SerializationFramework.JACKSON)
            )
        )
        val content = outcome.files.single().content
        assertTrue(content.contains("private String user_name;"))
        assertTrue(content.contains("private String user_name2;"))
        assertTrue(content.contains("private Integer id;"))
        assertTrue(content.contains("private Integer http_response;"))
        assertTrue(content.contains("private Integer class_value;"))
        assertTrue(content.contains("private Integer field_123;"))
        assertTrue(content.contains("@JsonProperty(\"userName\")"))
        assertTrue(content.contains("@JsonProperty(\"user_name\")"))
        assertTrue(content.contains("@JsonProperty(\"@id\")"))
        assertTrue(content.contains("@JsonProperty(\"HTTPResponse\")"))
        assertTrue(content.contains("@JsonProperty(\"class\")"))
        assertTrue(content.contains("@JsonProperty(\"123\")"))
        assertTrue(content.contains("import com.fasterxml.jackson.annotation.JsonProperty;"))
    }

    @Test
    fun `explicit non jackson framework is used for mismatched keys`() {
        val content = EntityCodeGenerator.generate(
            json("""{"user_name": "a", "@id": 2}"""),
            config(
                className = "GsonResponse",
                serialization = setOf(SerializationFramework.GSON),
                fieldNamingStrategy = FieldNamingStrategy.CAMEL_CASE
            )
        ).files.single().content
        assertTrue(content.contains("@SerializedName(\"user_name\")"))
        assertTrue(content.contains("@SerializedName(\"@id\")"))
        assertFalse(content.contains("@JsonProperty"))
        assertFalse(content.contains("import com.fasterxml.jackson.annotation.JsonProperty;"))
    }

    @Test
    fun `lombok disabled generates getters setters and tostring`() {
        val outcome = EntityCodeGenerator.generate(
            json("""{"id": 1, "name": "a"}"""),
            config(className = "OrderResponse", useLombok = false, lombok = emptySet())
        )
        val content = outcome.files.single().content
        assertFalse(content.contains("import lombok."))
        assertFalse(content.contains("@Data"))
        assertTrue(content.contains("public Integer getId() {\n        return id;\n    }"))
        assertTrue(content.contains("public void setId(Integer id) {\n        this.id = id;\n    }"))
        assertTrue(content.contains("public String getName() {\n        return name;\n    }"))
        assertTrue(content.contains("@Override\n    public String toString() {"))
        assertTrue(content.contains("return \"OrderResponse{\" +"))
        assertTrue(content.contains("\"id=\" + id +"))
        assertTrue(content.contains("\", name=\" + name +"))
    }

    @Test
    fun `partial lombok annotations only fill missing methods`() {
        val getterOnly = EntityCodeGenerator.generate(
            json("""{"id": 1}"""),
            config(
                className = "GetterResponse",
                lombok = setOf(LombokAnnotation.GETTER)
            )
        ).files.single().content
        assertTrue(getterOnly.contains("import lombok.Getter;"))
        assertTrue(getterOnly.contains("@Getter\npublic class GetterResponse {"))
        assertFalse(getterOnly.contains("public Integer getId()"))
        assertTrue(getterOnly.contains("public void setId(Integer id)"))
        assertTrue(getterOnly.contains("public String toString()"))

        val setterAndToString = EntityCodeGenerator.generate(
            json("""{"id": 1}"""),
            config(
                className = "SetterResponse",
                lombok = setOf(LombokAnnotation.SETTER, LombokAnnotation.TO_STRING)
            )
        ).files.single().content
        assertTrue(setterAndToString.contains("@Setter"))
        assertTrue(setterAndToString.contains("@ToString"))
        assertFalse(setterAndToString.contains("@Getter"))
        assertTrue(setterAndToString.contains("public Integer getId()"))
        assertFalse(setterAndToString.contains("public void setId(Integer id)"))
        assertFalse(setterAndToString.contains("public String toString()"))
    }

    @Test
    fun `serialization annotations preserve raw keys for each framework`() {
        val outcome = EntityCodeGenerator.generate(
            json("""{"@id": 1, "user_name": "a"}"""),
            config(
                className = "UserResponse",
                useLombok = false,
                lombok = emptySet(),
                serialization = SerializationFramework.values().toSet()
            )
        )
        val content = outcome.files.single().content
        assertTrue(content.contains("@JsonProperty(\"@id\")"))
        assertTrue(content.contains("@JsonProperty(\"user_name\")"))
        assertTrue(content.contains("@SerializedName(\"@id\")"))
        assertTrue(content.contains("@SerializedName(\"user_name\")"))
        assertTrue(content.contains("@com.alibaba.fastjson.annotation.JSONField(name = \"@id\")"))
        assertTrue(content.contains("@com.alibaba.fastjson2.annotation.JSONField(name = \"@id\")"))
        assertFalse(content.contains("import com.alibaba.fastjson.annotation.JSONField;"))
        assertFalse(content.contains("import com.alibaba.fastjson2.annotation.JSONField;"))
        assertTrue(content.contains("@JacksonXmlProperty(localName = \"id\", isAttribute = true)"))
        assertTrue(content.contains("@JacksonXmlProperty(localName = \"user_name\")"))
        assertTrue(content.contains("@XStreamAsAttribute\n    @XStreamAlias(\"id\")"))
        assertTrue(content.contains("@XStreamAlias(\"user_name\")"))
        assertTrue(content.contains("@XmlAttribute(name = \"id\")"))
        assertTrue(content.contains("@XmlElement(name = \"user_name\")"))
        assertTrue(content.contains("@JacksonXmlRootElement(localName = \"userResponse\")"))
        assertTrue(content.contains("@XStreamAlias(\"userResponse\")"))
        assertTrue(content.contains("@XmlRootElement(name = \"userResponse\")"))
        assertTrue(content.contains("@XmlAccessorType(XmlAccessType.FIELD)"))
        assertTrue(content.contains("import com.fasterxml.jackson.annotation.JsonProperty;"))
        assertTrue(content.contains("import com.google.gson.annotations.SerializedName;"))
        assertTrue(content.contains("import com.fasterxml.jackson.dataformat.xml.annotation.JacksonXmlProperty;"))
        assertTrue(content.contains("import com.fasterxml.jackson.dataformat.xml.annotation.JacksonXmlRootElement;"))
        assertTrue(content.contains("import com.thoughtworks.xstream.annotations.XStreamAsAttribute;"))
        assertTrue(content.contains("import com.thoughtworks.xstream.annotations.XStreamAlias;"))
        assertTrue(content.contains("import javax.xml.bind.annotation.XmlAttribute;"))
        assertTrue(content.contains("import javax.xml.bind.annotation.XmlElement;"))
        assertTrue(content.contains("import javax.xml.bind.annotation.XmlAccessType;"))
        assertTrue(content.contains("import javax.xml.bind.annotation.XmlAccessorType;"))
        assertTrue(content.contains("import javax.xml.bind.annotation.XmlRootElement;"))
    }

    @Test
    fun `xml text and attribute keys map to xml annotations`() {
        val outcome = EntityCodeGenerator.generate(
            json("""{"@id": 1, "#text": "hello"}"""),
            config(
                className = "XmlResponse",
                useLombok = false,
                lombok = emptySet(),
                serialization = setOf(
                    SerializationFramework.JACKSON_XML,
                    SerializationFramework.JAXB
                )
            )
        )
        val content = outcome.files.single().content
        assertTrue(content.contains("@JacksonXmlText\n    @XmlValue\n    private String text;"))
        assertTrue(content.contains("@JacksonXmlProperty(localName = \"id\", isAttribute = true)"))
        assertTrue(content.contains("@XmlAttribute(name = \"id\")"))
        assertTrue(content.contains("import com.fasterxml.jackson.dataformat.xml.annotation.JacksonXmlText;"))
        assertTrue(content.contains("import javax.xml.bind.annotation.XmlValue;"))
    }

    @Test
    fun `single fastjson framework uses simple annotation name`() {
        val fastjson = EntityCodeGenerator.generate(
            json("""{"user_id": 1}"""),
            config(
                className = "SingleResponse",
                useLombok = false,
                lombok = emptySet(),
                serialization = setOf(SerializationFramework.FASTJSON)
            )
        ).files.single().content
        assertTrue(fastjson.contains("@JSONField(name = \"user_id\")"))
        assertTrue(fastjson.contains("import com.alibaba.fastjson.annotation.JSONField;"))
        assertFalse(fastjson.contains("@com.alibaba.fastjson.annotation.JSONField"))

        val fastjson2 = EntityCodeGenerator.generate(
            json("""{"user_id": 1}"""),
            config(
                className = "SingleResponse",
                useLombok = false,
                lombok = emptySet(),
                serialization = setOf(SerializationFramework.FASTJSON2)
            )
        ).files.single().content
        assertTrue(fastjson2.contains("@JSONField(name = \"user_id\")"))
        assertTrue(fastjson2.contains("import com.alibaba.fastjson2.annotation.JSONField;"))
        assertFalse(fastjson2.contains("@com.alibaba.fastjson2.annotation.JSONField"))
    }

    @Test
    fun `root class extends superclass and implements interfaces with imports`() {
        val outcome = EntityCodeGenerator.generate(
            json("""{"id": 1, "child": {"name": "a"}}"""),
            config(
                className = "InheritedResponse",
                superClassName = "com.example.BaseEntity",
                interfaceNames = listOf(
                    "java.io.Serializable",
                    "java.lang.Cloneable",
                    "com.example.response.Marker"
                )
            )
        )
        val content = outcome.files.single().content
        assertTrue(
            content.contains(
                "public class InheritedResponse extends BaseEntity implements Serializable, Cloneable, Marker {"
            )
        )
        assertTrue(content.contains("import com.example.BaseEntity;"))
        assertTrue(content.contains("import java.io.Serializable;"))
        // 同包与 java.lang 类型不生成多余 import
        assertFalse(content.contains("import com.example.response.Marker;"))
        assertFalse(content.contains("import java.lang.Cloneable;"))
        // 嵌套类不继承根类的父类与接口
        assertTrue(content.contains("public static class ChildInfo {"))
        assertFalse(content.contains("public static class ChildInfo extends"))
        assertFalse(content.contains("public static class ChildInfo implements"))
    }

    @Test
    fun `separate files only put inheritance on root class`() {
        val outcome = EntityCodeGenerator.generate(
            json("""{"id": 1, "child": {"name": "a"}}"""),
            config(
                className = "InheritedResponse",
                nestedMode = NestedClassMode.SEPARATE_CLASS,
                superClassName = "com.example.BaseEntity",
                interfaceNames = listOf("java.io.Serializable")
            )
        )
        val root = outcome.files.first { it.className == "InheritedResponse" }.content
        assertTrue(
            root.contains(
                "public class InheritedResponse extends BaseEntity implements Serializable {"
            )
        )
        assertTrue(root.contains("import com.example.BaseEntity;"))
        assertTrue(root.contains("import java.io.Serializable;"))
        val child = outcome.files.first { it.className != "InheritedResponse" }.content
        assertFalse(child.contains("extends BaseEntity"))
        assertFalse(child.contains("implements Serializable"))
        assertFalse(child.contains("import com.example.BaseEntity;"))
    }

    @Test
    fun `non root classes extend and implement types in both nested modes`() {
        val data = json("""{"id": 1, "child": {"name": "a"}}""")
        val childOverride = EntityClassOverride(
            className = "ChildInfo",
            superClassName = "com.example.ChildBase",
            interfaceNames = listOf("com.example.response.ChildMarker", "java.lang.Cloneable")
        )
        val nested = EntityCodeGenerator.generate(
            data,
            config(
                className = "InheritedResponse",
                superClassName = "com.example.BaseEntity",
                interfaceNames = listOf("java.io.Serializable"),
                classOverrides = mapOf(1 to childOverride)
            )
        )
        val nestedContent = nested.files.single().content
        assertTrue(
            nestedContent.contains(
                "public class InheritedResponse extends BaseEntity implements Serializable {"
            )
        )
        assertTrue(
            nestedContent.contains(
                "public static class ChildInfo extends ChildBase implements ChildMarker, Cloneable {"
            )
        )
        assertTrue(nestedContent.contains("import com.example.ChildBase;"))
        assertTrue(nestedContent.contains("import com.example.BaseEntity;"))
        // 同包与 java.lang 类型不生成多余 import
        assertFalse(nestedContent.contains("import com.example.response.ChildMarker;"))
        assertFalse(nestedContent.contains("import java.lang.Cloneable;"))

        val separate = EntityCodeGenerator.generate(
            data,
            config(
                className = "InheritedResponse",
                nestedMode = NestedClassMode.SEPARATE_CLASS,
                superClassName = "com.example.BaseEntity",
                interfaceNames = listOf("java.io.Serializable"),
                classOverrides = mapOf(1 to childOverride)
            )
        )
        val root = separate.files.first { it.className == "InheritedResponse" }.content
        assertTrue(
            root.contains(
                "public class InheritedResponse extends BaseEntity implements Serializable {"
            )
        )
        assertTrue(root.contains("import com.example.BaseEntity;"))
        assertFalse(root.contains("import com.example.ChildBase;"))
        val child = separate.files.first { it.className == "ChildInfo" }.content
        assertTrue(
            child.contains(
                "public class ChildInfo extends ChildBase implements ChildMarker, Cloneable {"
            )
        )
        assertTrue(child.contains("import com.example.ChildBase;"))
        assertFalse(child.contains("import com.example.BaseEntity;"))
        assertFalse(child.contains("import java.io.Serializable;"))
        assertFalse(child.contains("import com.example.response.ChildMarker;"))
        assertFalse(child.contains("import java.lang.Cloneable;"))
    }

    @Test
    fun `nested class name conflicts are renamed and identical structures reuse`() {
        val renamed = EntityCodeGenerator.generate(
            json("""{"user": {"name": "a"}, "order": {"user": {"id": 1}}}"""),
            config(className = "ResultResponse")
        ).files.single().content
        assertTrue(renamed.contains("public static class UserInfo {"))
        assertTrue(renamed.contains("public static class OrderInfo {"))
        assertTrue(renamed.contains("public static class OrderInfoUserInfo {"))
        assertTrue(renamed.contains("private OrderInfoUserInfo user;"))

        val reused = EntityCodeGenerator.generate(
            json("""{"user": {"name": "a"}, "order": {"user": {"name": "b"}}}"""),
            config(className = "ResultResponse")
        ).files.single().content
        assertEquals(1, Regex("public static class UserInfo").findAll(reused).count())
        assertEquals(2, Regex("private UserInfo user;").findAll(reused).count())
        assertTrue(reused.contains("public static class OrderInfo {"))
    }

    @Test
    fun `classes with identical properties merge and share one type`() {
        val data = json(
            """
            {
              "dict": {"url": "yddict://m.youdao.com/dict?le=eng&q=good"},
              "webdict": {"url": "http://m.youdao.com/dict?le=eng&q=good"}
            }
            """.trimIndent()
        )
        val outcome = EntityCodeGenerator.generate(data, config(className = "TransResponse"))
        assertEquals(listOf("TransResponse", "DictInfo"), outcome.classes.map { it.name })
        val content = outcome.files.single().content
        assertTrue(content.contains("private DictInfo dict;"))
        assertTrue(content.contains("private DictInfo webdict;"))
        assertEquals(1, Regex("class DictInfo").findAll(content).count())
        assertFalse(content.contains("WebdictInfo"))
        assertEquals(1, Regex("private String url;").findAll(content).count())

        val separate = EntityCodeGenerator.generate(
            data,
            config(className = "TransResponse", nestedMode = NestedClassMode.SEPARATE_CLASS)
        )
        assertEquals(
            listOf("TransResponse.java", "DictInfo.java"),
            separate.files.map { it.fileName }
        )
        val root = separate.files.first { it.className == "TransResponse" }.content
        assertTrue(root.contains("private DictInfo dict;"))
        assertTrue(root.contains("private DictInfo webdict;"))
        val dict = separate.files.first { it.className == "DictInfo" }.content
        assertTrue(dict.contains("private String url;"))
    }

    @Test
    fun `classes with contained properties merge into the superset class`() {
        val data = json(
            """{"summary":{"url":"a"},"dict":{"url":"b","title":"t"}}"""
        )
        val subsetFirst = EntityCodeGenerator.generate(data, config(className = "MergeResponse"))
        assertEquals(listOf("MergeResponse", "DictInfo"), subsetFirst.classes.map { it.name })
        val subsetFirstCode = subsetFirst.files.single().content
        assertTrue(subsetFirstCode.contains("private DictInfo summary;"))
        assertTrue(subsetFirstCode.contains("private DictInfo dict;"))
        assertFalse(subsetFirstCode.contains("SummaryInfo"))
        assertTrue(subsetFirstCode.contains("public static class DictInfo {"))
        assertTrue(subsetFirstCode.contains("private String url;"))
        assertTrue(subsetFirstCode.contains("private String title;"))

        val supersetFirst = EntityCodeGenerator.generate(
            json("""{"dict":{"url":"b","title":"t"},"summary":{"url":"a"}}"""),
            config(className = "MergeResponse")
        )
        assertEquals(listOf("MergeResponse", "DictInfo"), supersetFirst.classes.map { it.name })
        val supersetFirstCode = supersetFirst.files.single().content
        assertTrue(supersetFirstCode.contains("private DictInfo dict;"))
        assertTrue(supersetFirstCode.contains("private DictInfo summary;"))
        assertFalse(supersetFirstCode.contains("SummaryInfo"))
    }

    @Test
    fun `nested containment and array elements merge recursively`() {
        val outcome = EntityCodeGenerator.generate(
            json(
                """
                {
                  "brief": {"meta": {"id": 1}, "items": [{"code": "A"}]},
                  "detail": {"meta": {"id": 2, "name": "n"}, "items": [{"code": "B", "count": 3}]}
                }
                """.trimIndent()
            ),
            config(className = "NestedMergeResponse")
        )
        val names = outcome.classes.map { it.name }
        assertEquals(listOf("NestedMergeResponse", "DetailInfo"), names.take(2))
        assertFalse("BriefInfo" in names)
        assertFalse(names.any { it.contains("Brief") })
        val content = outcome.files.single().content
        assertTrue(content.contains("private DetailInfo brief;"))
        assertTrue(content.contains("private DetailInfo detail;"))
        assertTrue(content.contains("private DetailInfoMetaInfo meta;"))
        assertTrue(content.contains("private List<DetailInfoItem> items;"))
        assertTrue(content.contains("private String name;"))
        assertTrue(content.contains("private Integer count;"))
        assertFalse(content.contains("BriefInfo"))
        assertFalse(content.contains("class MetaInfo"))
        assertFalse(content.contains("class Item"))
    }

    @Test
    fun `equal classes ignore field order while overlapping and root classes stay separate`() {
        val reordered = EntityCodeGenerator.generate(
            json("""{"first":{"x":1,"y":"a"},"second":{"y":"b","x":2}}"""),
            config(className = "OrderResponse")
        )
        assertEquals(listOf("OrderResponse", "FirstInfo"), reordered.classes.map { it.name })
        val code = reordered.files.single().content
        assertTrue(code.contains("private FirstInfo first;"))
        assertTrue(code.contains("private FirstInfo second;"))
        assertFalse(code.contains("SecondInfo"))

        // 仅部分属性重叠，不构成包含关系时不合并
        val partial = EntityCodeGenerator.generate(
            json("""{"left":{"id":1,"name":"a"},"right":{"id":2,"enabled":true}}"""),
            config(className = "PartialResponse")
        )
        assertEquals(
            listOf("PartialResponse", "LeftInfo", "RightInfo"),
            partial.classes.map { it.name }
        )

        // 主类不参与合并，避免重复结构与接口返回类型混用
        val root = EntityCodeGenerator.generate(
            json("""{"url":"root","dict":{"url":"child"}}"""),
            config(className = "RootResponse")
        )
        assertEquals(listOf("RootResponse", "DictInfo"), root.classes.map { it.name })
    }

    @Test
    fun `separate class overrides rename package module and update references`() {
        val outcome = EntityCodeGenerator.generate(
            json("""{"id": 1, "child": {"name": "a"}}"""),
            config(
                className = "OverrideResponse",
                nestedMode = NestedClassMode.SEPARATE_CLASS,
                moduleName = "main-module",
                classOverrides = mapOf(
                    1 to EntityClassOverride(
                        className = "ChildDetail",
                        packageName = "com.example.model",
                        moduleName = "model-module"
                    )
                )
            )
        )
        assertEquals(listOf(0, 1), outcome.classes.map { it.id })
        val childDescriptor = outcome.classes[1]
        assertEquals("ChildDetail", childDescriptor.name)
        assertEquals("com.example.model", childDescriptor.packageName)
        assertEquals("model-module", childDescriptor.moduleName)
        assertFalse(childDescriptor.isRoot)

        val root = outcome.files.first { it.className == "OverrideResponse" }
        assertEquals("main-module", root.moduleName)
        assertEquals(listOf(0), root.classIds)
        assertTrue(root.content.contains("import com.example.model.ChildDetail;"))
        assertTrue(root.content.contains("private ChildDetail child;"))
        assertFalse(root.content.contains("ChildInfo"))

        val child = outcome.files.first { it.className == "ChildDetail" }
        assertEquals("com.example.model", child.packageName)
        assertEquals("model-module", child.moduleName)
        assertEquals(listOf(1), child.classIds)
        assertTrue(child.content.startsWith("package com.example.model;"))
        assertTrue(child.content.contains("public class ChildDetail {"))
        assertEquals("com/example/model/ChildDetail.java", child.relativePath)
    }

    @Test
    fun `inner class overrides rename references and ignore child package and module`() {
        val outcome = EntityCodeGenerator.generate(
            json("""{"id": 1, "child": {"name": "a"}}"""),
            config(
                className = "InnerResponse",
                moduleName = "main-module",
                classOverrides = mapOf(
                    1 to EntityClassOverride(
                        className = "ChildDetail",
                        packageName = "com.other.pkg",
                        moduleName = "other-module"
                    )
                )
            )
        )
        val file = outcome.files.single()
        assertEquals("InnerResponse.java", file.fileName)
        assertEquals("com.example.response", file.packageName)
        assertEquals("main-module", file.moduleName)
        assertEquals(listOf(0, 1), file.classIds)
        assertTrue(file.content.contains("public static class ChildDetail {"))
        assertTrue(file.content.contains("private ChildDetail child;"))
        assertFalse(file.content.contains("import com.other.pkg.ChildDetail;"))
        assertFalse(file.content.contains("class ChildInfo"))
        val child = outcome.classes[1]
        assertEquals("ChildDetail", child.name)
        assertEquals("com.example.response", child.packageName)
        assertEquals("main-module", child.moduleName)
    }

    @Test
    fun `supports root and rejects unsupported data shapes`() {
        assertTrue(EntityCodeGenerator.supportsRoot(json("""{"a": 1}""")))
        assertTrue(EntityCodeGenerator.supportsRoot(json("""[{"a": 1}]""")))
        assertTrue(EntityCodeGenerator.supportsRoot(json("""[{"a": 1}, null]""")))
        assertFalse(EntityCodeGenerator.supportsRoot(json("[]")))
        assertFalse(EntityCodeGenerator.supportsRoot(json("[1, 2]")))
        assertFalse(EntityCodeGenerator.supportsRoot(json("""[{"a": 1}, 2]""")))
        assertFalse(EntityCodeGenerator.supportsRoot(JsonPrimitive("text")))

        assertThrows(EntityGenerationException::class.java) {
            EntityCodeGenerator.generate(JsonPrimitive("text"), config())
        }
        assertThrows(EntityGenerationException::class.java) {
            EntityCodeGenerator.generate(json("[]"), config())
        }
        assertThrows(EntityGenerationException::class.java) {
            EntityCodeGenerator.generate(json("[1, 2]"), config())
        }
        assertThrows(EntityGenerationException::class.java) {
            EntityCodeGenerator.generate(json("""[{"a": 1}, 2]"""), config())
        }
    }

    @Test
    fun `generic wrapper mode splits envelope into BaseResult and payload classes`() {
        val outcome = EntityCodeGenerator.generate(
            json(
                """
                {
                  "code": 0,
                  "message": "ok",
                  "data": {
                    "category": "Video",
                    "windowStart": "2026-11-13",
                    "dataSource": {"topApps": "MYSQL", "mode": "DUCKDB"}
                  }
                }
                """.trimIndent()
            ),
            config(
                className = "GenericsResponse",
                nestedMode = NestedClassMode.GENERIC_WRAPPER,
                sourceDescription = "DemoApi#query (JSON)"
            )
        )
        assertFalse(outcome.rootIsArray)
        assertEquals(
            listOf("GenericsResponse.java", "BaseResult.java", "DataSourceInfo.java"),
            outcome.files.map { it.fileName }
        )

        // 信封结构单独成类：data 换成类型形参 T，来源注释写在对外类型上
        val wrapper = outcome.files[1].content
        assertTrue(wrapper.contains("public class BaseResult<T> {"))
        assertTrue(wrapper.contains("private Integer code;"))
        assertTrue(wrapper.contains("private String message;"))
        assertTrue(wrapper.contains("private T data;"))
        assertTrue(wrapper.contains("<p>来源：DemoApi#query (JSON)"))
        assertFalse(wrapper.contains("GenericsResponse"))
        assertFalse(wrapper.contains("import com.example.response.DataSourceInfo;"))

        // 数据体占用主类槽位，仍按普通类渲染
        val payload = outcome.files.first().content
        assertTrue(payload.contains("public class GenericsResponse {"))
        assertTrue(payload.contains("private String category;"))
        assertTrue(payload.contains("private DataSourceInfo dataSource;"))
        assertFalse(payload.contains("<p>来源"))

        assertEquals(listOf(false, true, false), outcome.classes.map { it.isWrapper })
        assertTrue(outcome.classes.first().isRoot)

        val generic = requireNotNull(outcome.genericReturnType)
        assertEquals("BaseResult<GenericsResponse>", generic.displayText)
        assertEquals("com.example.response.BaseResult", generic.wrapperQualifiedName)
        assertEquals("com.example.response.GenericsResponse", generic.argumentText)
        assertEquals("data", generic.argumentSourceField)
        assertEquals("BaseResult<GenericsResponse>", outcome.returnTypeDisplay())
    }

    @Test
    fun `generic wrapper mode renders object array payload as list type argument`() {
        val outcome = EntityCodeGenerator.generate(
            json("""{"code": 0, "data": [{"sku": "x", "quantity": 2}]}"""),
            config(className = "ProductResponse", nestedMode = NestedClassMode.GENERIC_WRAPPER)
        )
        val wrapper = outcome.files.first { it.className == "BaseResult" }.content
        assertTrue(wrapper.contains("private List<T> data;"))
        assertTrue(wrapper.contains("import java.util.List;"))
        val generic = requireNotNull(outcome.genericReturnType)
        assertEquals("BaseResult<List<ProductResponse>>", generic.displayText)
        assertEquals("java.util.List<com.example.response.ProductResponse>", generic.argumentText)
        assertEquals("BaseResult<List<ProductResponse>>", outcome.returnTypeDisplay())
    }

    @Test
    fun `generic wrapper mode wraps array root result in list`() {
        val outcome = EntityCodeGenerator.generate(
            json("""[{"code": 0, "data": {"id": 1}}]"""),
            config(className = "RowResponse", nestedMode = NestedClassMode.GENERIC_WRAPPER)
        )
        assertTrue(outcome.rootIsArray)
        assertEquals("BaseResult<RowResponse>", outcome.genericReturnType!!.displayText)
        assertEquals("List<BaseResult<RowResponse>>", outcome.returnTypeDisplay())
    }

    @Test
    fun `generic wrapper mode keeps wrapper and payload out of merging`() {
        val outcome = EntityCodeGenerator.generate(
            json("""{"code": 0, "data": {"id": 1, "name": "a"}, "extra": {"id": 2, "name": "b"}}"""),
            config(className = "PayloadResponse", nestedMode = NestedClassMode.GENERIC_WRAPPER)
        )
        assertEquals(
            listOf("PayloadResponse.java", "BaseResult.java", "ExtraInfo.java"),
            outcome.files.map { it.fileName }
        )
        assertTrue(outcome.files[1].content.contains("private ExtraInfo extra;"))
        assertTrue(outcome.files[2].content.contains("public class ExtraInfo {"))
        assertEquals("BaseResult<PayloadResponse>", outcome.genericReturnType!!.displayText)
    }

    @Test
    fun `generic wrapper mode honors wrapper name config and per class override`() {
        val renamedPackage = EntityCodeGenerator.generate(
            json("""{"code": 0, "data": {"id": 1, "name": "a"}}"""),
            config(
                className = "UserInfoResponse",
                nestedMode = NestedClassMode.GENERIC_WRAPPER,
                classOverrides = mapOf(
                    1 to EntityClassOverride(
                        className = "ApiResponse",
                        packageName = "com.example.common"
                    )
                )
            )
        )
        val wrapper = renamedPackage.files.first { it.className == "ApiResponse" }
        assertEquals("com.example.common", wrapper.packageName)
        assertTrue(wrapper.content.startsWith("package com.example.common;"))
        assertTrue(wrapper.content.contains("public class ApiResponse<T> {"))
        assertEquals("ApiResponse<UserInfoResponse>", renamedPackage.genericReturnType!!.displayText)
        assertEquals("com.example.common.ApiResponse", renamedPackage.genericReturnType!!.wrapperQualifiedName)
        assertEquals("com.example.response.UserInfoResponse", renamedPackage.genericReturnType!!.argumentText)

        val customName = EntityCodeGenerator.generate(
            json("""{"code": 0, "result": {"id": 1}}"""),
            config(
                className = "DetailResponse",
                nestedMode = NestedClassMode.GENERIC_WRAPPER,
                wrapperClassName = "Result"
            )
        )
        assertEquals(listOf("DetailResponse.java", "Result.java"), customName.files.map { it.fileName })
        assertEquals("Result<DetailResponse>", customName.genericReturnType!!.displayText)
    }

    @Test
    fun `generic wrapper mode without lombok renders generic accessors`() {
        val outcome = EntityCodeGenerator.generate(
            json("""{"code": 0, "data": {"id": 1}}"""),
            config(
                className = "DetailResponse",
                nestedMode = NestedClassMode.GENERIC_WRAPPER,
                useLombok = false
            )
        )
        val wrapper = outcome.files.first { it.className == "BaseResult" }.content
        assertTrue(wrapper.contains("public T getData() {"))
        assertTrue(wrapper.contains("public void setData(T data) {"))
        assertFalse(wrapper.contains("import lombok.Data;"))
    }

    @Test
    fun `uppercase-starting fields require selecting a serialization framework`() {
        // 首字母大写的 key 无法通过 getter/setter 命名让 Jackson 映射，未选框架时必须拦截并提醒选择框架
        assertThrows(EntityGenerationException::class.java) {
            EntityCodeGenerator.generate(
                json("""{"Label": "1"}"""),
                config(className = "UpperResponse")
            )
        }
        assertThrows(EntityGenerationException::class.java) {
            EntityCodeGenerator.generate(
                json("""{"aigc": {"ID": 1}}"""),
                config(className = "UpperNestedResponse")
            )
        }
        assertTrue(EntityCodeGenerator.hasUppercaseFieldNames(json("""{"Label": "1"}"""), FieldNamingStrategy.SAME_AS_DATA))
        assertFalse(EntityCodeGenerator.hasUppercaseFieldNames(json("""{"name": "1"}"""), FieldNamingStrategy.SAME_AS_DATA))
    }

    @Test
    fun `selecting jackson annotates uppercase fields with JsonProperty`() {
        val content = EntityCodeGenerator.generate(
            json("""{"Label": "1", "AIGC": "x", "isWord": true, "tSpeakUrl": "y"}"""),
            config(
                className = "UpperResponse",
                serialization = setOf(SerializationFramework.JACKSON)
            )
        ).files.single().content
        // 选择框架后由框架机制统一标注原始 key（不再硬编码）
        assertTrue(content.contains("@JsonProperty(\"Label\")"))
        assertTrue(content.contains("@JsonProperty(\"AIGC\")"))
        assertTrue(content.contains("import com.fasterxml.jackson.annotation.JsonProperty;"))
    }

    @Test
    fun `framework selected skips redundant explicit naming-fix accessors`() {
        // 选了 Jackson 后字段均带 @JsonProperty，无需再为 tSpeakUrl / isWord 补显式 getter/setter
        val content = EntityCodeGenerator.generate(
            json("""{"isWord": true, "tSpeakUrl": "y"}"""),
            config(
                className = "TransResponse",
                serialization = setOf(SerializationFramework.JACKSON)
            )
        ).files.single().content
        assertTrue(content.contains("@JsonProperty(\"tSpeakUrl\")"))
        assertTrue(content.contains("@JsonProperty(\"isWord\")"))
        assertFalse(content.contains("public String gettSpeakUrl()"))
        assertFalse(content.contains("public Boolean getIsWord()"))
        assertFalse(content.contains("public void setIsWord("))
    }

    @Test
    fun `boolean-isXxx and second-upper fields map via explicit getters without framework`() {
        val content = EntityCodeGenerator.generate(
            json("""{"isWord": true, "tSpeakUrl": "y", "iPhone": "x", "issue": "keep", "name": "lower"}"""),
            config(className = "LowerResponse")
        ).files.single().content
        // Boolean 的 isXxx：显式 getIsWord()/setIsWord() 才能让 Jackson 得到属性 isWord
        assertTrue(content.contains("public Boolean getIsWord() {"))
        assertTrue(content.contains("public void setIsWord(Boolean isWord) {"))
        // 首字母小写+次字母大写：显式 getter 不提升首字母，符合 JavaBean（getiPhone 而非 getIPhone）
        assertTrue(content.contains("public String getiPhone() {"))
        assertTrue(content.contains("public String gettSpeakUrl() {"))
        // issue（is+小写 s）不触发 isXxx；普通驼峰 name 不生成显式方法
        assertFalse(content.contains("public String getIssue()"))
        assertFalse(content.contains("public String getName()"))
        // 全部小写开头，无需选择框架也不生成序列化注解
        assertFalse(content.contains("@JsonProperty"))
    }

    @Test
    fun `generic wrapper mode requires an object field to generalize`() {
        val error = assertThrows(EntityGenerationException::class.java) {
            EntityCodeGenerator.generate(
                json("""{"code": 0, "message": "ok"}"""),
                config(nestedMode = NestedClassMode.GENERIC_WRAPPER)
            )
        }
        assertEquals(EntityCodeGenerator.GENERIC_WRAPPER_FIELD_REQUIRED, error.message)
    }

    @Test
    fun `analyze mapping flags uppercase fields under jackson when no framework selected`() {
        val report = EntityCodeGenerator.analyzeMapping(
            json(
                """
                {
                  "Label": "1",
                  "name": "n",
                  "tSpeakUrl": "u",
                  "isWord": true,
                  "AIGC": {"ID": 1}
                }
                """.trimIndent()
            ),
            config(className = "TransResponse")
        )
        assertEquals(SerializationFramework.JACKSON, report.framework)
        assertTrue(report.usedRuntimeDefault)
        assertFalse(report.ok)
        // Label, name, tSpeakUrl, isWord, AIGC, AIGC.ID
        assertEquals(6, report.totalFields)
        val byPath = report.issues.associate { it.path to it.effectiveName }
        assertEquals(
            mapOf("Label" to "label", "AIGC" to "aigc", "AIGC.ID" to "id"),
            byPath
        )
    }

    @Test
    fun `analyze mapping passes for all fields once jackson is selected`() {
        val report = EntityCodeGenerator.analyzeMapping(
            json(
                """
                {
                  "Label": "1",
                  "name": "n",
                  "tSpeakUrl": "u",
                  "isWord": true,
                  "AIGC": {"ID": 1}
                }
                """.trimIndent()
            ),
            config(
                className = "TransResponse",
                serialization = setOf(SerializationFramework.JACKSON)
            )
        )
        assertEquals(SerializationFramework.JACKSON, report.framework)
        assertFalse(report.usedRuntimeDefault)
        assertTrue(report.issues.isEmpty())
        assertTrue(report.ok)
        assertEquals(6, report.totalFields)
    }

    @Test
    fun `analyze mapping flags renamed fields under camel case strategy`() {
        val report = EntityCodeGenerator.analyzeMapping(
            json("""{"user_name": "a"}"""),
            config(
                className = "UserResponse",
                fieldNamingStrategy = FieldNamingStrategy.CAMEL_CASE
            )
        )
        assertFalse(report.ok)
        assertEquals(1, report.issues.size)
        val issue = report.issues.first()
        assertEquals("user_name", issue.rawKey)
        assertEquals("userName", issue.fieldName)
        assertEquals("userName", issue.effectiveName)
    }

    @Test
    fun `analyze mapping counts nested array element fields`() {
        val report = EntityCodeGenerator.analyzeMapping(
            json("""{"items": [{"skuId": "x", "PubSD": "y"}]}"""),
            config(className = "OrderResponse")
        )
        // items, items.skuId, items.PubSD
        assertEquals(3, report.totalFields)
        // skuId maps cleanly; PubSD (uppercase) is mangled to pubSD by Jackson getter rules.
        assertEquals(listOf("items.PubSD"), report.issues.map { it.path })
        assertEquals("pubSD", report.issues.first().effectiveName)
    }

    private fun json(text: String): JsonElement =
        EntityDataParser.parse(text, DebugDataFormat.JSON)!!

    private fun config(
        className: String = "OrderResponse",
        packageName: String = "com.example.response",
        nestedMode: NestedClassMode = NestedClassMode.INNER_CLASS,
        useLombok: Boolean = true,
        lombok: Set<LombokAnnotation> = setOf(LombokAnnotation.DATA),
        serialization: Set<SerializationFramework> = emptySet(),
        fieldNamingStrategy: FieldNamingStrategy = FieldNamingStrategy.SAME_AS_DATA,
        sourceDescription: String = "",
        superClassName: String? = null,
        interfaceNames: List<String> = emptyList(),
        moduleName: String = "",
        classOverrides: Map<Int, EntityClassOverride> = emptyMap(),
        wrapperClassName: String = "BaseResult"
    ): EntityGenerationConfig = EntityGenerationConfig(
        packageName = packageName,
        className = className,
        nestedMode = nestedMode,
        useLombok = useLombok,
        lombokAnnotations = lombok,
        serializationFrameworks = serialization,
        fieldNamingStrategy = fieldNamingStrategy,
        sourceDescription = sourceDescription,
        superClassName = superClassName,
        interfaceNames = interfaceNames,
        moduleName = moduleName,
        classOverrides = classOverrides,
        wrapperClassName = wrapperClassName
    )
}
