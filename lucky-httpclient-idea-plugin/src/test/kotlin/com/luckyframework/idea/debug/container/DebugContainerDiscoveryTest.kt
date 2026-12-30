package com.luckyframework.idea.debug.container

import com.luckyframework.idea.navigator.NavigatorFixtureTestCase

/**
 * 容器栏的探测口径（[DebugContainerDiscovery]）。
 *
 * 可调试内容与导航页模块节点同源：Lucky 组件（`@LuckyComponent` 系、
 * `@StdHttpClient`）之外，只有源码 Spring Bean 的模块同样能启动容器调试
 * （MyBatis Mapper、`@Service` 这类靠 `@MapperScan`/组件扫描注册的 Bean）。
 * 只认 Lucky 组件会让这类模块永远进不了容器栏，非得运行过一次方法、
 * 由已创建容器补齐条目才显示出来。
 */
class DebugContainerDiscoveryTest : NavigatorFixtureTestCase() {

    override fun setUp() {
        super.setUp()
        // @SpringBootApplication 与 @Bean 桩：探测按 FQCN 解析注解类后才检索主类
        myFixture.addFileToProject(
            "org/springframework/boot/autoconfigure/SpringBootApplication.java",
            """
package org.springframework.boot.autoconfigure;

public @interface SpringBootApplication {
    String[] scanBasePackages() default {};
}
"""
        )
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
    }

    /** 主类 + 只有 @Bean 源码 Bean 的模块：必须被探测为可运行容器。 */
    fun testSpringBeanOnlyModuleIsDiscovered() {
        addClass(
            "UserService",
            """
public class UserService {

    public String name() {
        return null;
    }
}
"""
        )
        addClass(
            "AppConfig",
            """
import org.springframework.context.annotation.Bean;

public class AppConfig {

    @Bean
    public UserService userService() {
        return new UserService();
    }
}
"""
        )
        addBootstrap()

        val containers = DebugContainerDiscovery.discover(project)

        assertEquals(listOf("demo.Bootstrap"), containers?.map { it.mainClass })
    }

    /** 含 Lucky 组件的模块仍按原口径探测，不因新增 Bean 来源而回退。 */
    fun testLuckyComponentModuleIsDiscovered() {
        addClass(
            "LegacyClient",
            """
import io.github.lucklike.httpclient.discovery.HttpClient;

@HttpClient(value = "http://legacy.example.com")
public interface LegacyClient {

    String legacy();
}
"""
        )
        addBootstrap()

        val containers = DebugContainerDiscovery.discover(project)

        assertEquals(listOf("demo.Bootstrap"), containers?.map { it.mainClass })
    }

    /** 没有 `@SpringBootApplication` 主类时，即使有源码 Bean 也不登记条目（无法启动）。 */
    fun testModuleWithoutMainClassIsSkipped() {
        addClass(
            "UserService",
            """
public class UserService {

    public String name() {
        return null;
    }
}
"""
        )
        addClass(
            "AppConfig",
            """
import org.springframework.context.annotation.Bean;

public class AppConfig {

    @Bean
    public UserService userService() {
        return new UserService();
    }
}
"""
        )

        val containers = DebugContainerDiscovery.discover(project)

        assertEquals(emptyList<String>(), containers?.map { it.mainClass })
    }

    /** 主类缺 public static main 时不登记条目，否则点进去无法启动。 */
    fun testMainClassWithoutMainMethodIsSkipped() {
        addClass(
            "AppConfig",
            """
import org.springframework.context.annotation.Bean;

public class AppConfig {

    @Bean
    public UserService userService() {
        return new UserService();
    }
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
            "NotABootEntry",
            """
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class NotABootEntry {
}
"""
        )

        val containers = DebugContainerDiscovery.discover(project)

        assertEquals(emptyList<String>(), containers?.map { it.mainClass })
    }

    private fun addBootstrap() {
        addClass(
            "Bootstrap",
            """
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class Bootstrap {

    public static void main(String[] args) {
    }
}
"""
        )
    }
}
