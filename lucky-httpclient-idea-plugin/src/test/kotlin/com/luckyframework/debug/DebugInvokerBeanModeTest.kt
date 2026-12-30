package com.luckyframework.debug

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.springframework.beans.factory.config.BeanDefinitionCustomizer
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import java.lang.reflect.Proxy

/**
 * invoke 的 Spring Bean 模式（invokeMode=bean）单测。
 *
 * DebugContainer 的 context 由 start() 在容器启动后写入；测试直接把真实的
 * AnnotationConfigApplicationContext 塞进私有字段，绕开 Boot 启动流程，
 * 只验证 getBean 取单例、按实例实际类定位方法与错误码映射。
 */
class DebugInvokerBeanModeTest {

    class ProbeService {
        private var calls = 0

        fun echo(prefix: String): String {
            calls++
            return prefix + ":" + calls
        }
    }

    interface Speaker {
        fun speak(): String
    }

    class SpeakerImpl : Speaker {
        override fun speak(): String = "impl"

        fun internalOnly(): String = "internal"
    }

    private val context = AnnotationConfigApplicationContext()

    init {
        // 显式传空 customizer 数组：否则 Kotlin 在两个 varargs 重载之间歧义
        context.registerBean(
            "probeService", ProbeService::class.java,
            *emptyArray<BeanDefinitionCustomizer>()
        )
        context.refresh()
    }

    @After
    fun tearDown() {
        context.close()
    }

    private fun container(): DebugContainer {
        val container = DebugContainer()
        val field = DebugContainer::class.java.getDeclaredField("context")
        field.isAccessible = true
        field.set(container, context)
        return container
    }

    // DebugJson.object() 在 Kotlin 里要转义关键字，测试直接用 Jackson 构造
    private val mapper = ObjectMapper()

    private fun stringArg(value: String): ObjectNode = mapper.createObjectNode().apply {
        put("type", "string")
        put("value", value)
    }

    private fun request(
        className: String,
        methodName: String,
        beanName: String? = null,
        parameterTypes: List<String> = listOf("java.lang.String"),
        arguments: List<ObjectNode> = listOf(stringArg("hi"))
    ): ObjectNode {
        val node = mapper.createObjectNode()
        node.put("className", className)
        node.put("methodName", methodName)
        node.put("invokeMode", DebugProtocol.MODE_BEAN)
        if (beanName != null) {
            node.put("beanName", beanName)
        }
        val types = node.putArray("parameterTypes")
        parameterTypes.forEach { types.add(it) }
        // binder 要求 arguments 必须是数组：无参方法也要给空数组
        val args = node.putArray("arguments")
        arguments.forEach { args.add(it) }
        return node
    }

    @Test
    fun `bean mode invokes the container singleton by name`() {
        val invoker = DebugInvoker(container())

        val first = invoker.invoke(request(ProbeService::class.java.name, "echo", "probeService"))
            .encoded.payload
        val second = invoker.invoke(request(ProbeService::class.java.name, "echo", "probeService"))
            .encoded.payload

        // 状态在同一个单例上累加：证明取的是容器实例，而不是 createBean 的新对象
        assertEquals("scalar", first["resultKind"].asText())
        assertEquals("hi:1", first["result"].asText())
        assertEquals("hi:2", second["result"].asText())
    }

    @Test
    fun `bean mode falls back to type lookup without bean name`() {
        val invoker = DebugInvoker(container())

        val payload = invoker.invoke(request(ProbeService::class.java.name, "echo"))
            .encoded.payload

        assertEquals("hi:1", payload["result"].asText())
    }

    @Test
    fun `bean mode locates methods on the instance class of a jdk proxy`() {
        // JDK 接口代理不是实现类实例，但接口方法可调：方法集合以实例实际类为准
        val proxy = Proxy.newProxyInstance(
            Speaker::class.java.classLoader,
            arrayOf(Speaker::class.java)
        ) { proxyInstance, method, _ ->
            if (method.name == "speak") "proxy-speaker" else proxyInstance.toString()
        }
        context.beanFactory.registerSingleton("speakerProxy", proxy)
        val invoker = DebugInvoker(container())

        val speak = invoker.invoke(
            request(
                SpeakerImpl::class.java.name, "speak", "speakerProxy",
                parameterTypes = emptyList(), arguments = emptyList()
            )
        ).encoded.payload
        assertEquals("proxy-speaker", speak["result"].asText())

        // 实现类独有方法在代理上不可见：报 METHOD_NOT_FOUND 而不是反射层错误
        try {
            invoker.invoke(
                request(
                    SpeakerImpl::class.java.name, "internalOnly", "speakerProxy",
                    parameterTypes = emptyList(), arguments = emptyList()
                )
            )
            throw AssertionError("expected DebugException")
        } catch (expected: DebugException) {
            assertEquals(DebugProtocol.ERROR_METHOD_NOT_FOUND, expected.code)
        }
    }

    @Test
    fun `missing bean reports BEAN_MISSING`() {
        val invoker = DebugInvoker(container())
        try {
            invoker.invoke(request(ProbeService::class.java.name, "echo", "nope"))
            throw AssertionError("expected DebugException")
        } catch (expected: DebugException) {
            assertEquals(DebugProtocol.ERROR_BEAN_MISSING, expected.code)
            assertTrue(expected.message.orEmpty().contains("nope"))
        }
    }

    @Test
    fun `bean mode without started container reports CONTAINER_STARTING`() {
        val invoker = DebugInvoker(DebugContainer())
        try {
            invoker.invoke(request(ProbeService::class.java.name, "echo", "probeService"))
            throw AssertionError("expected DebugException")
        } catch (expected: DebugException) {
            assertEquals(DebugProtocol.ERROR_CONTAINER_STARTING, expected.code)
        }
    }
}
