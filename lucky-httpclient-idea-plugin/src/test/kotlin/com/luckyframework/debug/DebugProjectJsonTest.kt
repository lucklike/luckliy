package com.luckyframework.debug

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.PropertyNamingStrategies
import com.google.gson.GsonBuilder
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.springframework.beans.factory.support.GenericBeanDefinition
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import java.lang.reflect.Method
import java.lang.reflect.Type
import java.text.SimpleDateFormat
import java.time.Instant
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * [DebugProjectJson] 的项目序列化器解析与接入：
 *
 * - 容器里有 ObjectMapper Bean 时结果与入参绑定都按项目配置走（命名策略、日期格式）；
 * - 多个 Bean 时 getBean 自动命中 @Primary，无 Primary 视为不可用；
 * - 没有 Jackson Bean 时依次回落 Gson Bean、fastjson 静态入口、内置兜底 mapper；
 * - 兜底 mapper 注册了 classpath 上的 jsr310 模块，Instant 按 ISO 输出不再降级 text。
 */
class DebugProjectJsonTest {

    /** 编码测试用的可变 POJO：Jackson/Gson 都能直接处理。 */
    class Ticket {
        var fileName: String? = null
        var chunkTotal: Int = 0
        var paidAt: Date? = null
        var createdAt: Instant? = null
    }

    private val encoder = DebugResultEncoder()
    private val contexts = ArrayList<AnnotationConfigApplicationContext>()

    @After
    fun tearDown() {
        contexts.forEach { it.close() }
        contexts.clear()
    }

    @Test
    fun `project object mapper bean is used for result json`() {
        // 项目 mapper 配了 snake_case：出现 file_name 即证明用的是项目实例而不是内置 mapper
        val context = context { factory ->
            factory.registerSingleton("mapper", ObjectMapper().setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE))
        }
        val encoded = encoder.encode(method("ticket"), ticket(), false, context)

        assertEquals("json", encoded.payload.get("resultKind").asText())
        assertTrue(encoded.payload.get("result").asText().contains("\"file_name\""))
        assertFalse(encoded.payload.get("result").asText().contains("\"fileName\""))
    }

    @Test
    fun `gson bean is used when project has no jackson bean`() {
        // serializeNulls 是 Gson 侧定制特征；内置 mapper 是 NON_NULL，null 字段不会出现
        val gson = GsonBuilder().serializeNulls().create()
        val context = context { factory -> factory.registerSingleton("gson", gson) }

        val encoded = encoder.encode(method("ticket"), ticket(), false, context)

        assertEquals("json", encoded.payload.get("resultKind").asText())
        assertTrue(encoded.payload.get("result").asText().contains("\"createdAt\":null"))
    }

    @Test
    fun `multiple mappers without primary fall back to default mapper`() {
        val context = context { factory ->
            factory.registerSingleton("mapperA", ObjectMapper().setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE))
            factory.registerSingleton("mapperB", ObjectMapper())
        }

        val encoded = encoder.encode(method("ticket"), ticket(), false, context)

        // NoUnique 视为不可用，继续 Gson/fastjson（测试 classpath 都没有）→ 内置 mapper 驼峰
        assertEquals("json", encoded.payload.get("resultKind").asText())
        assertTrue(encoded.payload.get("result").asText().contains("\"fileName\""))
        assertFalse(encoded.payload.get("result").asText().contains("\"file_name\""))
    }

    @Test
    fun `primary mapper wins among multiple beans`() {
        val context = context { factory ->
            val primary = GenericBeanDefinition().apply {
                beanClass = ObjectMapper::class.java
                setInstanceSupplier {
                    ObjectMapper().setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
                }
                isPrimary = true
            }
            val plain = GenericBeanDefinition().apply {
                beanClass = ObjectMapper::class.java
                setInstanceSupplier { ObjectMapper() }
            }
            factory.registerBeanDefinition("primaryMapper", primary)
            factory.registerBeanDefinition("plainMapper", plain)
        }

        val encoded = encoder.encode(method("ticket"), ticket(), false, context)

        assertTrue(encoded.payload.get("result").asText().contains("\"file_name\""))
    }

    @Test
    fun `instant encoded as iso by fallback mapper without project bean`() {
        // 容器没有任何 JSON Bean：兜底 mapper 已 findAndRegisterModules，Instant 不再触发 text 降级
        val context = context { }
        val value = ticket().apply { createdAt = Instant.parse("2026-12-29T08:00:00Z") }

        val encoded = encoder.encode(method("ticket"), value, false, context)

        assertEquals("json", encoded.payload.get("resultKind").asText())
        assertTrue(encoded.payload.get("result").asText().contains("2026-12-29T08:00:00Z"))
    }

    @Test
    fun `binder parses object argument with project date format`() {
        // 项目 mapper 定制了 dd.MM.yyyy：只有真正用它解析，"29.12.2026" 才能还原成 Date
        val context = context { factory ->
            factory.registerSingleton(
                "mapper",
                ObjectMapper().setDateFormat(SimpleDateFormat("dd.MM.yyyy", Locale.ROOT))
            )
        }
        val container = DebugContainer()
        val field = DebugContainer::class.java.getDeclaredField("context")
        field.isAccessible = true
        field.set(container, context)
        val binder = DebugArgumentBinder(container)

        val arguments = ObjectMapper().createArrayNode()
        arguments.addObject()
            .put("type", "object")
            .put("json", """{"paidAt":"29.12.2026"}""")

        val bound = binder.bind(arguments, arrayOf<Type>(Ticket::class.java)).single() as Ticket
        val calendar = Calendar.getInstance(Locale.ROOT)
        calendar.time = requireNotNull(bound.paidAt)
        assertEquals(2026, calendar.get(Calendar.YEAR))
        assertEquals(Calendar.DECEMBER, calendar.get(Calendar.MONTH))
        assertEquals(29, calendar.get(Calendar.DAY_OF_MONTH))
    }

    private fun context(block: (org.springframework.beans.factory.support.DefaultListableBeanFactory) -> Unit): AnnotationConfigApplicationContext {
        val context = AnnotationConfigApplicationContext()
        context.refresh()
        // registerBeanDefinition 在 BeanDefinitionRegistry 上，只有具体实现类才有
        block(context.beanFactory as org.springframework.beans.factory.support.DefaultListableBeanFactory)
        contexts.add(context)
        return context
    }

    private fun ticket(): Ticket = Ticket().apply {
        fileName = "a.bin"
        chunkTotal = 3
        paidAt = Date(1767000000000L)
    }

    private fun method(name: String): Method = Sample::class.java.getDeclaredMethod(name)

    @Suppress("unused")
    private class Sample {
        fun ticket(): Ticket = Ticket()
    }
}
