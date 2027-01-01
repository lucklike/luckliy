package com.luckyframework.idea.navigator

import com.luckyframework.idea.debug.container.RuntimeBeanDef
import com.luckyframework.idea.debug.container.RuntimeBeansService

/**
 * 导航树 Spring Beans 分组（P2）：
 *
 * - 候选来源为 PSI 静态扫描：`@Bean` 方法（SpringBeanConfigIndex）与
 *   Lucky 组件接口（LuckyBeanIndex）在 light 测试里充当兜底索引；
 * - Spring Beans 容器嵌套在所属项目的顶层模块节点下，模块子节点内业务 Bean 归 `spring` 组；
 * - Bean 组件与其中的方法条目都携带 beanName，调试按 getBean 单例执行；
 * - 类在依赖 jar 里的框架 Bean 按 jar 归入 External Libraries，不进项目容器；
 * - Lucky 组件已在 std/httpclient 等分组展示，不再重复进 spring 容器；
 * - 搜索按 Bean 名可命中组件行（副标题含 Bean 名）。
 */
class LuckyNavigatorSpringBeansTest : NavigatorFixtureTestCase() {

    /** Spring Beans 容器节点：已嵌套进所属项目模块，不再出现在顶层。 */
    private fun LuckyNavigatorModel.springBeansRoot(): LuckyProjectNode {
        fun visit(node: LuckyProjectNode): LuckyProjectNode? {
            if (node.kind == LuckyProjectKind.SPRING_BEANS) {
                return node
            }
            return node.children.firstNotNullOfOrNull { visit(it) }
        }
        return projects.firstNotNullOfOrNull { visit(it) }
            ?: kotlin.error("Spring Beans container node not found")
    }

    override fun setUp() {
        super.setUp()
        // @Bean 桩注解：SpringBeanConfigIndex 按 FQCN 解析注解类后才扫描方法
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
        // Spring MVC 注解桩：LuckySpringEndpoints 按包名+短名识别映射声明
        myFixture.addFileToProject(
            "org/springframework/web/bind/annotation/RequestMapping.java",
            """
package org.springframework.web.bind.annotation;

public @interface RequestMapping {
    String[] value() default {};
    String[] path() default {};
    RequestMethod[] method() default {};
}
"""
        )
        myFixture.addFileToProject(
            "org/springframework/web/bind/annotation/PostMapping.java",
            """
package org.springframework.web.bind.annotation;

public @interface PostMapping {
    String[] value() default {};
    String[] path() default {};
}
"""
        )
        myFixture.addFileToProject(
            "org/springframework/web/bind/annotation/RequestMethod.java",
            """
package org.springframework.web.bind.annotation;

public enum RequestMethod {
    GET, POST, PUT, DELETE, PATCH
}
"""
        )
    }

    fun testBeanMethodsAppearUnderSpringGroup() {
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
            "AccountService",
            """
public class AccountService {

    public String balance() {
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

    @Bean("namedBean")
    public UserService userService() {
        return new UserService();
    }

    @Bean
    public AccountService accountService() {
        return new AccountService();
    }
}
"""
        )
        val model = LuckyNavigatorModelBuilder().build(project)

        // 容器不再是顶层节点，而是嵌在顶层模块节点之下
        assertTrue(model.projects.none { it.kind == LuckyProjectKind.SPRING_BEANS })
        val springRoot = model.springBeansRoot()
        assertEquals(LuckyNavigatorModelBuilder.SPRING_BEANS, springRoot.name)
        val moduleRoot = model.projects.single { it.kind == LuckyProjectKind.MODULE }
        assertTrue(springRoot in moduleRoot.children)
        // 容器内部不再有启动模块文件夹，业务 Bean 直接按包归入 spring 组
        assertTrue(springRoot.children.isEmpty())
        val group = springRoot.groups.single { it.kind == LuckyGroupKind.SPRING_BEAN }
        assertEquals(LuckyNavigatorModelBuilder.SPRING_GROUP, group.title)

        val components = group.components
        val userService = components.single { it.title == "UserService" }
        assertEquals("namedBean", userService.beanName)
        // Bean 组件的灰字是 Bean 名与包名，不再解析 HTTP baseUrl
        assertEquals("namedBean \u00b7 demo", userService.subtitle)
        assertNull(userService.baseUrl)
        val api = userService.items.filterIsInstance<LuckyItemNode.Api>().single { it.name == "name" }
        assertEquals("namedBean", api.beanName)

        // 未显式命名的 @Bean 方法按运行期规则取方法名
        val account = components.single { it.title == "AccountService" }
        assertEquals("accountService", account.beanName)
        // 配置类自身不是 Bean，不进入分组
        assertTrue(components.none { it.title == "AppConfig" })
    }

    /** Lucky 组件只在组件分组按 proxy 语义展示，不再重复进 spring 容器。 */
    fun testLuckyComponentExcludedFromSpringContainer() {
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
        addClass(
            "AccountService",
            """
public class AccountService {

    public String balance() {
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
    public AccountService accountService() {
        return new AccountService();
    }
}
"""
        )
        val model = LuckyNavigatorModelBuilder().build(project)

        // Lucky 组件树保持 proxy 语义：beanName 为空、副标题是类级 baseUrl
        val moduleRoot = model.projects.single { it.kind == LuckyProjectKind.MODULE }
        val proxyComponent = moduleRoot.groups
            .flatMap { it.components }.single { it.title == "LegacyClient" }
        assertNull(proxyComponent.beanName)
        assertEquals("http://legacy.example.com", proxyComponent.baseUrl?.text)

        // spring 容器只留普通 @Bean，Lucky 组件被排除
        val springRoot = model.springBeansRoot()
        val components = springRoot.groups.flatMap { it.components }
        assertTrue(components.none { it.title == "LegacyClient" })
        val account = components.single { it.title == "AccountService" }
        assertEquals("accountService", account.beanName)
    }

    /** 按 Bean 名搜索命中组件行；不匹配的 Bean 被剪掉。 */
    fun testFilterByBeanNameKeepsMatchingBeanOnly() {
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
            "AccountService",
            """
public class AccountService {

    public String balance() {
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

    @Bean("namedBean")
    public UserService userService() {
        return new UserService();
    }

    @Bean
    public AccountService accountService() {
        return new AccountService();
    }
}
"""
        )
        val model = LuckyNavigatorModelBuilder().build(project)

        val filtered = LuckyNavigatorFilter.filter(model, "namedBean")

        val springRoot = filtered.springBeansRoot()
        val component = springRoot.groups
            .flatMap { it.components }
            .single()
        assertEquals("UserService", component.title)
        assertEquals("namedBean", component.beanName)
    }

    /** 增量构建复用未脏顶层节点（已携带旧容器）时，Spring Beans 不重复追加。 */
    fun testIncrementalRebuildKeepsSingleSpringContainer() {
        addClass(
            "AccountService",
            """
public class AccountService {

    public String balance() {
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
    public AccountService accountService() {
        return new AccountService();
    }
}
"""
        )
        val builder = LuckyNavigatorModelBuilder()
        val first = builder.build(project)
        // 顶层模块名：增量构建时该模块未脏，旧顶层节点（含容器）直接复用
        val moduleName = first.projects.single { it.kind == LuckyProjectKind.MODULE }.name
        val second = builder.build(project, previous = first, dirtyModules = setOf("other-" + moduleName))

        val containers = ArrayList<LuckyProjectNode>()
        fun visit(node: LuckyProjectNode) {
            if (node.kind == LuckyProjectKind.SPRING_BEANS) {
                containers += node
            }
            node.children.forEach(::visit)
        }
        second.projects.forEach(::visit)
        assertEquals(1, containers.size)
        // 复用的容器仍然完整，Bean 语义不变
        val beanComponent = containers[0].groups
            .flatMap { it.components }
            .single { it.title == "AccountService" }
        assertEquals("accountService", beanComponent.beanName)
    }

    /** 普通 Spring Bean 方法能被 gutter 解析出主 Bean 名（按单例 Run With）；非 Bean 类返回 null。 */
    fun testSpringBeanDebugNameResolvesBeanName() {
        val userService = addClass(
            "UserService",
            """
public class UserService {

    public String name() {
        return null;
    }
}
"""
        )
        val plainHelper = addClass(
            "PlainHelper",
            """
public class PlainHelper {

    public String help() {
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

    @Bean("namedBean")
    public UserService userService() {
        return new UserService();
    }
}
"""
        )
        // 触发一次模型构建，让兜底 Bean 索引与 gutter 使用同一份清单
        LuckyNavigatorModelBuilder().build(project)

        val nameMethod = userService.findMethodsByName("name", false).single()
        assertEquals("namedBean", LuckyComponentKinds.springBeanDebugName(nameMethod))

        // 未注册为 Bean 的普通类方法不参与，gutter 不应出现小飞机
        val helpMethod = plainHelper.findMethodsByName("help", false).single()
        assertNull(LuckyComponentKinds.springBeanDebugName(helpMethod))
    }

    /**
     * 只在运行期容器清单里出现的 Bean（静态模型与兜底索引都看不到），
     * gutter 也必须解析出 Bean 名并补小飞机——与导航树 beansOfModule 同源。
     * 这是「树里有 Bean、编辑器没图标」的根因回归。
     */
    fun testGutterResolvesRuntimeOnlySpringBean() {
        val service = addClass(
            "RuntimeOnlyService",
            """
public class RuntimeOnlyService {

    public String run() {
        return null;
    }
}
"""
        )
        // 未声明 @Bean，静态扫描与兜底索引都拿不到；只有运行期清单暴露它
        val moduleName = myFixture.module.name
        val runtime = RuntimeBeansService.getInstance(project)
        runtime.update(
            moduleName,
            listOf(RuntimeBeanDef("runtimeOnlyService", "demo.RuntimeOnlyService", emptyList()))
        )
        try {
            val runMethod = service.findMethodsByName("run", false).single()
            assertEquals("runtimeOnlyService", LuckyComponentKinds.springBeanDebugName(runMethod))
        } finally {
            runtime.invalidate(moduleName)
        }
    }

    /** 框架 Bean（类在 jar 里）按 jar 名挂进 External Libraries，不进项目容器；jar 内容懒加载。 */
    fun testLibraryBeanSourcesMergeIntoJarNodes() {
        val psiClass = addClass(
            "CacheAutoConfiguration",
            """
public class CacheAutoConfiguration {

    public void configure() {
    }
}
"""
        )
        val beanSource = LuckyNavigatorModelBuilder.LuckySource(
            psiClass = psiClass,
            kind = LuckyGroupKind.SPRING_BEAN,
            type = "BEAN",
            group = LuckyNavigatorModelBuilder.SPRING_FRAMEWORK_GROUP,
            priority = 7.5,
            beanName = "cacheAutoConfiguration",
            shallowBeanItems = true
        )
        val builder = LuckyNavigatorModelBuilder()

        val node = builder.externalLibrariesNode(
            project,
            emptyList(),
            listOf("Maven: org.springframework.boot:spring-boot-autoconfigure:3.3.5" to listOf(beanSource))
        )

        assertEquals(LuckyProjectKind.LIBRARY, node.kind)
        val jar = node.children.single()
        assertEquals("Maven: org.springframework.boot:spring-boot-autoconfigure:3.3.5", jar.name)
        assertEquals(LuckyProjectKind.JAR, jar.kind)
        // 懒加载：构建时只带来源清单，分组/组件等展开时才构建
        assertEquals(1, jar.pending.size)
        assertSame(beanSource, jar.pending.single())
        assertTrue(jar.groups.isEmpty())
        assertEquals(1, jar.componentCount)

        val container = builder.deriveContainer(jar)
        val group = container.groups.single()
        assertEquals(LuckyNavigatorModelBuilder.SPRING_FRAMEWORK_GROUP, group.title)
        // 逐级推导：分组 → 包 → 组件行（纯字符串），补齐类级信息与条目才读 PSI
        val pkg = builder.derivePackages(group).packages.single()
        val row = builder.derivePackageRows(pkg).components.single()
        assertEquals("cacheAutoConfiguration", row.beanName)
        assertTrue(row.unloaded)
        val component = builder.loadComponentItems(project, row)
        // 浅层清单：只展示自身声明的 public 实例方法
        assertEquals(listOf("configure"), component.items.map { it.name })
        // 已加载节点再次推导直接原样返回
        assertSame(container, builder.deriveContainer(container))
    }

    /** 懒加载复用：已加载且本轮无框架 Bean 的 jar 直接复用；有 Bean 变化时回到未加载态。 */
    fun testLoadedLibraryJarReusedOnlyWithoutFreshBeanSources() {
        val psiClass = addClass(
            "StdClient",
            """
public interface StdClient {

    String call();
}
"""
        )
        val componentSource = LuckyNavigatorModelBuilder.LuckySource(
            psiClass = psiClass,
            kind = LuckyGroupKind.STD_CLIENT,
            type = "API",
            group = LuckyGroupKind.STD_CLIENT.title,
            priority = LuckyGroupKind.STD_CLIENT.priority
        )
        val builder = LuckyNavigatorModelBuilder()

        val first = builder.externalLibrariesNode(project, listOf(componentSource))
        val jarName = first.children.single().name
        // 逐级推导到组件行层，模拟用户展开后的 jar 节点
        val derivedJar = builder.deriveContainer(first.children.single())
        val loadedJar = derivedJar.copy(
            groups = derivedJar.groups.map { group ->
                val expanded = builder.derivePackages(group)
                expanded.copy(packages = expanded.packages.map { builder.derivePackageRows(it) })
            }
        )
        assertTrue(loadedJar.pending.isEmpty())
        assertTrue(loadedJar.groups.isNotEmpty())
        val previous = LuckyProjectNode(
            LuckyNavigatorModelBuilder.EXTERNAL_LIBRARIES,
            emptyList(),
            LuckyProjectKind.LIBRARY,
            listOf(loadedJar)
        )

        // 无框架 Bean 的增量构建：已加载 jar 原样复用，不重建分组/组件
        val reused = builder.externalLibrariesNode(project, listOf(componentSource), previousLibrary = previous)
        assertSame(loadedJar, reused.children.single())

        // 本轮该 jar 出现框架 Bean（运行期清单随容器启停变化）：回到未加载态重建
        val beanSource = LuckyNavigatorModelBuilder.LuckySource(
            psiClass = psiClass,
            kind = LuckyGroupKind.SPRING_BEAN,
            type = "BEAN",
            group = LuckyNavigatorModelBuilder.SPRING_FRAMEWORK_GROUP,
            priority = 7.5,
            beanName = "stdClient",
            shallowBeanItems = true
        )
        val reset = builder.externalLibrariesNode(
            project,
            listOf(componentSource),
            listOf(jarName to listOf(beanSource)),
            previousLibrary = previous
        )
        val freshJar = reset.children.single()
        assertEquals(jarName, freshJar.name)
        assertTrue(freshJar.groups.isEmpty())
        assertEquals(2, freshJar.pending.size)
    }

    /**
     * Spring MVC 的 controller 方法按「方法名 + 路径」展示，与 Lucky 组件同口径：
     * 类级 `@RequestMapping` 前缀与方法级路径拼接，`@RequestMapping(method=...)`
     * 也解析出请求方法；没有映射注解的方法仍展示完整签名。
     */
    fun testSpringMvcEndpointsShowNameAndPath() {
        addClass(
            "ChunkUploadController",
            """
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;

@RequestMapping("/chunk/upload")
public class ChunkUploadController {

    @PostMapping("/check")
    public String check() {
        return null;
    }

    @RequestMapping(value = "/status", method = RequestMethod.GET)
    public String status() {
        return null;
    }

    public String helper() {
        return null;
    }

    @RequestMapping("/global")
    public String unrestricted() {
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
    public ChunkUploadController chunkUploadController() {
        return new ChunkUploadController();
    }
}
"""
        )
        val model = LuckyNavigatorModelBuilder().build(project)
        val component = model.springBeansRoot().groups
            .flatMap { it.components }
            .single { it.title == "ChunkUploadController" }

        val items = component.items.filterIsInstance<LuckyItemNode.Api>()
        val check = items.single { it.name == "check" }
        assertEquals("POST", check.httpMethod)
        assertEquals("/chunk/upload/check", check.path?.text)
        // 有路径即按接口行展示，不再退化成完整签名
        assertNull(check.signature)
        assertEquals("/chunk/upload/check", check.subtitle)

        val status = items.single { it.name == "status" }
        assertEquals("GET", status.httpMethod)
        assertEquals("/chunk/upload/status", status.path?.text)

        val helper = items.single { it.name == "helper" }
        assertNull(helper.httpMethod)
        assertNotNull(helper.signature)

        // 未限定请求方法的 @RequestMapping 依然是端点：展示路径而不是签名
        val unrestricted = items.single { it.name == "unrestricted" }
        assertNull(unrestricted.httpMethod)
        assertEquals("/chunk/upload/global", unrestricted.path?.text)
        assertNull(unrestricted.signature)
        // 端点行排在普通方法之前
        assertTrue(items.indexOf(unrestricted) < items.indexOf(helper))

        // 有映射注解的方法取 Spring 官方 gutter 图标（与编辑器行标同源）
        val springIcon = runCatching {
            Class.forName("com.intellij.spring.SpringApiIcons\$Gutter", false, javaClass.classLoader)
                .getField("RequestMapping").get(null)
        }.getOrNull()
        assertNotNull(check.icon)
        assertSame(springIcon, check.icon)
        assertNull(helper.icon)
    }
}
