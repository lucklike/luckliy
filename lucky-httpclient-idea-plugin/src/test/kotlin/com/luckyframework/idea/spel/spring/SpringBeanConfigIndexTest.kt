package com.luckyframework.idea.spel.spring

import com.intellij.lang.annotation.HighlightSeverity
import com.luckyframework.idea.spel.LuckyFixtureTestCase
import com.luckyframework.idea.spel.inspection.UnresolvedSpelSymbolInspection

/**
 * `@Bean` 方法定义的 Bean 名解析。
 *
 * Spring 插件的官方模型在项目刚打开、模块尚未建模时可能暂时为空，
 * `@Bean` 方法名/自定义名又无法由类名反推；[SpringBeanConfigIndex]
 * 直接按 PSI 收集 `@Bean` 方法，保证 `@Bean("tdiTable")` 这类注入名
 * 不会因为模型时序问题被误报为「未解析的 Bean」。
 */
class SpringBeanConfigIndexTest : LuckyFixtureTestCase() {

    fun testBeanMethodNameIsResolved() {
        addSpringBeanAnnotation()
        addConfiguration(
            """
    @Bean
    public Object tdiTable() {
        return new Object();
    }
"""
        )
        configureBean("tdiTable")

        assertNoWarningContains("未解析的 Bean")
    }

    fun testBeanExplicitNameIsResolved() {
        addSpringBeanAnnotation()
        addConfiguration(
            """
    @Bean("tdiTable")
    public Object tableBean() {
        return new Object();
    }
"""
        )
        configureBean("tdiTable")

        assertNoWarningContains("未解析的 Bean")
    }

    fun testBeanExplicitNameAndAliasesAreResolved() {
        addSpringBeanAnnotation()
        addConfiguration(
            """
    @Bean(name = {"tdiTable", "reviewTable"})
    public Object tableBean() {
        return new Object();
    }
"""
        )
        configureBean("reviewTable")

        assertNoWarningContains("未解析的 Bean")
    }

    fun testMissingBeanIsStillWarned() {
        addSpringBeanAnnotation()
        addConfiguration(
            """
    @Bean
    public Object tdiTable() {
        return new Object();
    }
"""
        )
        configureBean("missingTable")

        assertWarningContains("未解析的 Bean")
    }

    private fun addSpringBeanAnnotation() {
        myFixture.addFileToProject(
            "org/springframework/context/annotation/Bean.java",
            """
package org.springframework.context.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Target({ElementType.METHOD, ElementType.ANNOTATION_TYPE})
@Retention(RetentionPolicy.RUNTIME)
public @interface Bean {
    String[] value() default {};
    String[] name() default {};
}
"""
        )
    }

    private fun addConfiguration(methods: String) {
        myFixture.addFileToProject(
            "org/example/config/TableConfiguration.java",
            """
package org.example.config;

import org.springframework.context.annotation.Bean;

public class TableConfiguration {
$methods
}
"""
        )
    }

    private fun configureBean(name: String) {
        myFixture.configureByText(
            "BeanInjectionDemo.java",
            """
class BeanInjectionDemo {
    static void call(@com.luckyframework.httpclient.proxy.spel.Bean("$name") Object bean) {
    }
}
"""
        )
        myFixture.enableInspections(UnresolvedSpelSymbolInspection())
    }

    private fun assertWarningContains(message: String) {
        val warnings = myFixture.doHighlighting().filter { it.severity == HighlightSeverity.WARNING }
        assertTrue(
            "未找到包含「$message」的警告: ${warnings.map { it.description }}",
            warnings.any { it.description?.contains(message) == true }
        )
    }

    private fun assertNoWarningContains(message: String) {
        val warnings = myFixture.doHighlighting().filter { it.severity == HighlightSeverity.WARNING }
        assertFalse(
            "不应出现包含「$message」的警告: ${warnings.map { it.description }}",
            warnings.any { it.description?.contains(message) == true }
        )
    }
}
