package com.luckyframework.debug

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.springframework.beans.factory.config.BeanDefinitionCustomizer
import org.springframework.beans.factory.support.GenericBeanDefinition
import org.springframework.context.annotation.AnnotationConfigApplicationContext

/**
 * OP_BEANS 的 launcher 侧数据源：[DebugContainer.beanDefinitions] 只读
 * BeanDefinition 清单（名字 + 预期类型 + 别名），不强制实例化单例。
 *
 * 与 [DebugInvokerBeanModeTest] 相同的手法：把真实的
 * AnnotationConfigApplicationContext 反射塞进私有 context 字段，
 * 绕开 Boot 启动流程。
 */
class DebugContainerBeansTest {

    class ProbeService

    class LazyService

    class ReportService

    private val context = AnnotationConfigApplicationContext()

    init {
        context.registerBean(
            "probeService", ProbeService::class.java,
            *emptyArray<BeanDefinitionCustomizer>()
        )
        context.registerBean(
            "lazyService", LazyService::class.java,
            BeanDefinitionCustomizer { definition -> definition.isLazyInit = true }
        )
        // @Bean 方法解析后就是这条普通定义；测试沙箱的 Spring 版本混装
        // （spring-context 5.x + 平台无 NestedIOException），不能走
        // @Configuration 解析路径，这里直接注册等价 BeanDefinition
        val report = GenericBeanDefinition()
        report.beanClass = ReportService::class.java
        context.registerBeanDefinition("namedReport", report)
        context.refresh()
        context.beanFactory.registerAlias("probeService", "probeAlt")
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

    @Test
    fun `bean definitions carry name type and aliases`() {
        val beans = container().beanDefinitions()

        val probe = findNamed(beans, "probeService")
        assertEquals(ProbeService::class.java.name, probe.path("type").asText())
        assertEquals(listOf("probeAlt"), probe.path("aliases").map { it.asText() })

        // 显式命名的定义 Bean：类型取 beanClass 预期值，名字取注册名
        val report = findNamed(beans, "namedReport")
        assertEquals(ReportService::class.java.name, report.path("type").asText())
    }

    @Test
    fun `bean definitions do not force singleton creation`() {
        // lazy 声明在 refresh 后仍未实例化；清单读取只查 BeanDefinition，
        // 不得触发 getBean 副作用
        assertFalse(context.beanFactory.containsSingleton("lazyService"))

        val beans = container().beanDefinitions()

        assertTrue(beans.any { it.path("name").asText() == "lazyService" })
        assertFalse(context.beanFactory.containsSingleton("lazyService"))
    }

    @Test
    fun `bean definitions without started container report starting`() {
        try {
            DebugContainer().beanDefinitions()
            fail("expected DebugException")
        } catch (expected: DebugException) {
            assertEquals(DebugProtocol.ERROR_CONTAINER_STARTING, expected.code)
        }
    }

    private fun findNamed(beans: com.fasterxml.jackson.databind.node.ArrayNode, name: String): com.fasterxml.jackson.databind.JsonNode =
        beans.firstOrNull { it.path("name").asText() == name }
            ?: error("bean \"$name\" missing from ${beans.map { it.path("name").asText() }}")
}
