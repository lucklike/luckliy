package com.luckyframework.idea.spel.spring

import com.intellij.openapi.module.ModuleManager
import com.luckyframework.idea.debug.container.RuntimeBeanDef
import com.luckyframework.idea.debug.container.RuntimeBeansService
import com.luckyframework.idea.navigator.NavigatorFixtureTestCase

/**
 * P3 运行期校正：[SpringBeanModelBridge.beansOfModule] 用 OP_BEANS 快照
 * 覆盖静态 PSI 扫描结果。
 *
 * light fixture 没有真实容器，直接往 [RuntimeBeansService] 注入运行期
 * 清单快照，验证三条规则：静态 Bean 名字命中才保留、容器独有的按类型
 * FQCN 反查 PSI 补充、容器里没有的静态 Bean 剔除。
 */
class SpringBeanRuntimeCorrectionTest : NavigatorFixtureTestCase() {

    private val testModule by lazy { ModuleManager.getInstance(project).modules.first() }

    override fun setUp() {
        super.setUp()
        // light 工程在同个测试类的用例间复用：先清掉上一个用例注入的运行期快照
        RuntimeBeansService.getInstance(project).invalidate(testModule.name)
        myFixture.addFileToProject(
            "org/springframework/context/annotation/Bean.java",
            """
package org.springframework.context.annotation;

public @interface Bean {
    String[] value() default {};
    String[] name() default {};
}
"""
        )
        addClass(
            "UserService",
            """
public class UserService {
}
"""
        )
        addClass(
            "AppConfig",
            """
import org.springframework.context.annotation.Bean;

public class AppConfig {

    @Bean("namedBean")
    public UserService userService() {
        return new UserService();
    }
}
"""
        )
    }

    /** 无运行期数据（容器未启动）：保持 P2 的纯静态行为。 */
    fun testWithoutRuntimeSnapshotKeepsStaticResult() {
        val beans = SpringBeanModelBridge.beansOfModule(testModule) ?: error("static beans expected")

        assertTrue(beans.any { it.name == "namedBean" })
    }

    /** 运行期数据覆盖：命中的静态 Bean 保留，容器独有的按类型补充。 */
    fun testRuntimeSnapshotAddsBeansMissingFromStaticScan() {
        // QueueHandler 没有任何静态可见的 Bean 声明（模拟 starter 自动配置）
        addClass("QueueHandler", """
public class QueueHandler {
}
""")
        injectRuntime(
            RuntimeBeanDef("namedBean", "demo.UserService", emptyList()),
            RuntimeBeanDef("queueHandler", "demo.QueueHandler", listOf("queue"))
        )

        val beans = SpringBeanModelBridge.beansOfModule(testModule) ?: error("merged beans expected")

        assertEquals(setOf("namedBean", "queueHandler"), beans.map { it.name }.toSet())
        val queue = beans.first { it.name == "queueHandler" }
        assertEquals("demo.QueueHandler", queue.beanClass?.qualifiedName)
        assertEquals(listOf("queue"), queue.aliases)
    }

    /** 容器里没有的静态 Bean 被剔除；全部剔除后按约定返回 null。 */
    fun testStaticBeanAbsentFromContainerIsDropped() {
        injectRuntime(RuntimeBeanDef("otherThing", "demo.UserService", emptyList()))

        val beans = SpringBeanModelBridge.beansOfModule(testModule)

        // namedBean 不在容器清单里被剔除；otherThing 的类能解析但名字不同，
        // 作为运行期独有 Bean 补充
        val names = beans?.map { it.name }
        assertTrue(names?.contains("namedBean") != true)
        assertEquals(listOf("otherThing"), names)
    }

    /** 别名命中同样视为存在：运行期注册名与静态主名不同不影响保留。 */
    fun testStaticBeanMatchedByRuntimeAliasIsKept() {
        injectRuntime(RuntimeBeanDef("realUserService", "demo.UserService", listOf("namedBean")))

        val beans = SpringBeanModelBridge.beansOfModule(testModule) ?: error("merged beans expected")

        assertTrue(beans.any { it.name == "namedBean" })
    }

    /** 类型解析不到的运行期条目跳过，不会产生空类节点。 */
    fun testRuntimeBeanWithUnresolvableTypeIsSkipped() {
        injectRuntime(RuntimeBeanDef("ghost", "com.acme.absent.Ghost", emptyList()))

        assertNull(SpringBeanModelBridge.beansOfModule(testModule))
    }

    /** 容器就绪但清单为空：静态结果整体失效。 */
    fun testEmptyRuntimeSnapshotClearsStaticBeans() {
        injectRuntime()

        assertNull(SpringBeanModelBridge.beansOfModule(testModule))
    }

    private fun injectRuntime(vararg beans: RuntimeBeanDef) {
        RuntimeBeansService.getInstance(project).update(testModule.name, beans.toList())
    }
}
