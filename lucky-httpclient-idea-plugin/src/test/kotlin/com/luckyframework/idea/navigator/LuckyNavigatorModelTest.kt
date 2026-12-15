package com.luckyframework.idea.navigator

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.NavigatablePsiElement
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiType
import com.intellij.psi.search.GlobalSearchScope
import com.luckyframework.idea.spel.highlight.SpelTextAttributes
import com.luckyframework.idea.spel.settings.LuckyHttpClientSettings
import com.luckyframework.idea.spel.symbol.SpelRuntimeSymbols

/**
 * [LuckyNavigatorModelBuilder] 的分组与条目规则：
 *
 * - `@StdHttpClient` 接口单独成组，组件灰字是类级 baseUrl；
 * - `@LuckyComponent` 按声明类型分组（含 DATABASE 数据库客户端），`AUTO` 按结构推导；
 * - 分组与组件之间按包名分层；
 * - 项目源码归属模块节点，模块按内容根目录嵌套，空模块不展示；
 * - 依赖 jar 中的组件先归入 External Libraries，再按 jar 分类；
 * - 接口方法项带 HTTP 方法与路径，函数项带签名/返回类型；
 * - 标准客户端未配置请求方法时按运行期规则展示默认 POST；
 * - 所有条目都指向可导航的源码 PSI 方法。
 */
class LuckyNavigatorModelTest : NavigatorFixtureTestCase() {

    fun testStdClientGroupWithApiItems() {
        addClass(
            "DemoClient",
            """
import io.github.lucklike.httpclient.std.StdHttpClient;
import com.luckyframework.httpclient.proxy.annotations.Get;
import com.luckyframework.httpclient.proxy.annotations.HttpRequest;
import com.luckyframework.httpclient.proxy.annotations.Post;

@StdHttpClient
@HttpRequest("http://api.example.com")
public interface DemoClient {

    @Get("/users/{id}")
    String getUser(String id);

    @Post("/users")
    String createUser(String body);

    String plain();
}
"""
        )
        val model = LuckyNavigatorModelBuilder().build(project)

        val projectNode = model.projects.single { node ->
            node.groups.any { it.kind == LuckyGroupKind.STD_CLIENT }
        }
        // 测试夹具中的源码属于项目内容根，必须归入模块节点而不是外部库
        assertEquals(LuckyProjectKind.MODULE, projectNode.kind)
        assertEquals(1, projectNode.componentCount)
        assertTrue(model.projects.none { it.kind == LuckyProjectKind.LIBRARY })
        val group = projectNode.groups.single { it.kind == LuckyGroupKind.STD_CLIENT }
        // 分组与组件之间插入包节点
        assertEquals(listOf("demo"), group.packages.map { it.name })
        val client = group.components.single()
        assertEquals("DemoClient", client.title)
        assertEquals("http://api.example.com", client.subtitle)
        // 组件行的 baseUrl 与 path 同样保留富文本片段
        assertEquals("http://api.example.com", client.baseUrl?.text)
        assertEquals(3, client.items.size)

        val apis = client.items.filterIsInstance<LuckyItemNode.Api>()
        val get = apis.single { it.name == "getUser" }
        assertEquals("GET", get.httpMethod)
        assertEquals("/users/{id}", get.subtitle)
        assertTrue((get.element as NavigatablePsiElement).canNavigate())
        assertEquals("getUser", (get.element as PsiMethod).name)

        val post = apis.single { it.name == "createUser" }
        assertEquals("POST", post.httpMethod)
        assertEquals("/users", post.subtitle)

        // 未声明 HTTP 注解的标准客户端方法仍会被代理，运行期默认 POST；
        // path 未声明时按地址栏习惯显示 /
        val plain = apis.single { it.name == "plain" }
        assertEquals("POST", plain.httpMethod)
        assertEquals("/", plain.subtitle)
        assertNull(plain.signature)
    }

    /**
     * 父接口声明的 HTTP 方法出现在子接口组件下，并按子接口的 baseUrl
     * 解析；条目的 ownerClass 指向组件，调试时才会创建子接口的代理。
     */
    fun testInheritedMethodsAreListedUnderComponent() {
        addClass(
            "BaseClient",
            """
import com.luckyframework.httpclient.proxy.annotations.Get;

public interface BaseClient {

    /**
     * 按 ID 查询用户。
     */
    @Get("/users/{id}")
    String getUser(String id);
}
"""
        )
        addClass(
            "ChildClient",
            """
import io.github.lucklike.httpclient.std.StdHttpClient;
import com.luckyframework.httpclient.proxy.annotations.HttpRequest;
import com.luckyframework.httpclient.proxy.annotations.Post;

@StdHttpClient
@HttpRequest("http://api.example.com")
public interface ChildClient extends BaseClient {

    @Post("/users")
    String createUser(String body);
}
"""
        )
        val model = LuckyNavigatorModelBuilder().build(project)

        val component = model.projects.flatMap { it.groups }
            .flatMap { it.components }
            .single { it.title == "ChildClient" }
        val apis = component.items.filterIsInstance<LuckyItemNode.Api>()
        assertEquals(setOf("createUser", "getUser"), apis.map { it.name }.toSet())

        val inherited = apis.single { it.name == "getUser" }
        assertEquals("GET", inherited.httpMethod)
        assertEquals("/users/{id}", inherited.subtitle)
        // 条目属于子接口组件，方法声明仍在父接口；行内标注声明类供区分
        assertEquals("demo.ChildClient", inherited.ownerClass?.qualifiedName)
        assertEquals("demo.BaseClient", (inherited.element as PsiMethod).containingClass?.qualifiedName)
        assertEquals("BaseClient", inherited.declaredIn)
        assertEquals("按 ID 查询用户。", inherited.comment?.text)

        val own = apis.single { it.name == "createUser" }
        assertNull(own.declaredIn)
    }

    /**
     * 继承方法的类型参数按组件类的类型实参展示：`Child extends Base<User>`
     * 中 Base 声明的 `E` 展示为 `User`，签名不再暴露无意义的类型变量。
     */
    fun testInheritedMethodSignatureUsesComponentTypeArguments() {
        addDbClientAnnotation()
        addClass(
            "GenericBaseApi",
            """
public interface GenericBaseApi<E> {

    E entityClass();

    Wrapper<E> wrapped();

    void save(E entity);
}
"""
        )
        // 测试夹具没有真实 JDK，嵌套泛型用项目内的 Wrapper<T> 验证
        addClass("Wrapper", """
public class Wrapper<T> {
}
""")
        addClass("UserEntity", """
public class UserEntity {
}
""")
        addClass(
            "GenericDbApi",
            """
import io.github.lucklike.httpclient.dbclient.annotation.DBClient;

@DBClient
public interface GenericDbApi extends GenericBaseApi<UserEntity> {
}
"""
        )
        val model = LuckyNavigatorModelBuilder().build(project)

        val component = model.projects.flatMap { it.groups }
            .flatMap { it.components }
            .single { it.title == "GenericDbApi" }
        val apis = component.items.filterIsInstance<LuckyItemNode.Api>()
        assertEquals("entityClass(): UserEntity", apis.single { it.name == "entityClass" }.signature)
        assertEquals("wrapped(): Wrapper<UserEntity>", apis.single { it.name == "wrapped" }.signature)
        assertEquals("save(UserEntity): void", apis.single { it.name == "save" }.signature)
    }

    /** 组件 baseUrl 与 path 共用富文本：`${'$'}{...}` 保留键片段与折叠值。 */
    fun testComponentBaseUrlKeepsRichSegments() {
        myFixture.addFileToProject(
            "src/main/resources/application.properties",
            "api.host=example.com\n"
        )
        addClass(
            "RichBaseUrlClient",
            """
import com.luckyframework.httpclient.proxy.annotations.Get;
import com.luckyframework.httpclient.proxy.annotations.HttpRequest;

@HttpRequest("${'$'}{api.host}")
public interface RichBaseUrlClient {

    @Get("/users")
    String list();
}
"""
        )
        val model = LuckyNavigatorModelBuilder().build(project)

        val component = model.projects.flatMap { it.groups }.flatMap { it.components }
            .single { it.title == "RichBaseUrlClient" }
        assertEquals("\${api.host}", component.subtitle)
        val baseUrl = component.baseUrl ?: error("组件缺少 baseUrl")
        assertEquals("\${api.host}", baseUrl.text)
        val key = baseUrl.segments.single { it.text == "api.host" }
        assertEquals(SpelTextAttributes.SPRING_PLACEHOLDER, key.attributesKey)
        assertEquals("example.com", key.fold?.text)
    }

    /** legacy `@HttpClient` 接口既没有 `@LuckyComponent` 元注解，也没有请求方法注解。 */
    fun testLegacyHttpClientIsCollectedByRootAnnotation() {
        addClass(
            "LegacyClient",
            """
import io.github.lucklike.httpclient.discovery.HttpClient;

@HttpClient(value = "http://legacy.example.com", path = "api/")
public interface LegacyClient {

    String legacy();
}
"""
        )
        val model = LuckyNavigatorModelBuilder().build(project)

        val group = model.projects.flatMap { it.groups }.single { it.kind == LuckyGroupKind.API }
        val component = group.components.single { it.title == "LegacyClient" }
        // legacy `@HttpClient` 不在 `@HttpRequest` 元注解链上，baseUrl 仍需识别；
        // 同时声明的 value 与 path 按运行期规则拼接
        assertEquals("http://legacy.example.com/api/", component.subtitle)
        assertEquals("http://legacy.example.com/api/", component.baseUrl?.text)
    }

    /** `@StdHttpClient` 的 `path` 参与 baseUrl 拼接；没有注解 URL 与 YAML 时单独展示。 */
    fun testStdHttpClientPathContributesToBaseUrl() {
        addClass(
            "StdPathClient",
            """
import io.github.lucklike.httpclient.std.StdHttpClient;
import com.luckyframework.httpclient.proxy.annotations.Get;

@StdHttpClient(path = "v1/")
public interface StdPathClient {

    @Get("/users")
    String list();
}
"""
        )
        val model = LuckyNavigatorModelBuilder().build(project)

        val component = model.projects.flatMap { it.groups }
            .single { it.kind == LuckyGroupKind.STD_CLIENT }
            .components
            .single { it.title == "StdPathClient" }
        // `@StdHttpClient` 的元注解链上含 `@HttpRequest`，path 不能被 HTTP 分支吞掉
        assertEquals("v1/", component.subtitle)
        assertEquals("v1/", component.baseUrl?.text)
    }

    /** `@HttpClient#pathFunc` 静态无法执行，按函数名拼接到 baseUrl。 */
    fun testLegacyHttpClientPathFuncContributesToBaseUrl() {
        addClass(
            "PathFuncClient",
            """
import io.github.lucklike.httpclient.discovery.HttpClient;

@HttpClient(value = "http://legacy.example.com", pathFunc = "testPath")
public interface PathFuncClient {

    String legacy();

    static String testPath() {
        return "/aTest";
    }
}
"""
        )
        val model = LuckyNavigatorModelBuilder().build(project)

        val component = model.projects.flatMap { it.groups }
            .single { it.kind == LuckyGroupKind.API }
            .components
            .single { it.title == "PathFuncClient" }
        assertEquals("http://legacy.example.com/testPath", component.subtitle)
        assertEquals("http://legacy.example.com/testPath", component.baseUrl?.text)
    }

    /** legacy `@SpELFunction` 类没有注册调用，只能按根注解清单收集。 */
    fun testLegacySpelFunctionIsCollectedByRootAnnotation() {
        addClass(
            "LegacyFunctions",
            """
import io.github.lucklike.httpclient.annotation.SpELFunction;

@SpELFunction
public final class LegacyFunctions {

    public static String hello(String name) {
        return "hello " + name;
    }
}
"""
        )
        val model = LuckyNavigatorModelBuilder().build(project)

        val group = model.projects.flatMap { it.groups }.single { it.kind == LuckyGroupKind.FUNCTION }
        val component = group.components.single { it.title == "LegacyFunctions" }
        assertEquals(listOf("hello"), component.items.map { it.name })
    }

    /** 方法命中时只保留命中的方法，并默认展开；折叠与展开由视图层按命中集合决定。 */
    fun testFilterByMethodKeepsOnlyMatchingMethodAndExpands() {
        val model = demoClientModel()

        val filtered = LuckyNavigatorFilter.filter(model, "getUser")
        val client = filtered.projects.flatMap { it.groups }
            .single { it.kind == LuckyGroupKind.STD_CLIENT }
            .components
            .single()

        assertEquals(listOf("getUser"), client.items.map { it.name })
        assertEquals(
            setOf("demo.DemoClient"),
            LuckyNavigatorFilter.autoExpandedComponents(filtered, "getUser")
        )
    }

    /** 只有组件名命中时保留方法清单供展开，但组件默认保持折叠。 */
    fun testFilterByComponentNameKeepsComponentCollapsed() {
        val filtered = LuckyNavigatorFilter.filter(demoClientModel(), "democlient")
        val client = filtered.projects.flatMap { it.groups }
            .single { it.kind == LuckyGroupKind.STD_CLIENT }
            .components
            .single()

        assertEquals("DemoClient", client.title)
        assertEquals(3, client.items.size)
        assertTrue(LuckyNavigatorFilter.autoExpandedComponents(filtered, "democlient").isEmpty())
    }

    /** 搜索分组标题时保留分组下的组件行与方法清单，但组件不默认展开。 */
    fun testFilterByGroupTitleKeepsComponentsCollapsed() {
        val filtered = LuckyNavigatorFilter.filter(demoClientModel(), "std")
        val group = filtered.projects.flatMap { it.groups }
            .single { it.kind == LuckyGroupKind.STD_CLIENT }

        assertEquals(listOf("DemoClient"), group.components.map { it.title })
        assertEquals(3, group.components.single().items.size)
        assertTrue(LuckyNavigatorFilter.autoExpandedComponents(filtered, "std").isEmpty())
    }

    /** 搜索 baseUrl 片段命中组件时保留方法清单供展开，但组件不默认展开。 */
    fun testFilterByBaseUrlKeepsComponentCollapsed() {
        addClass(
            "TdiPathClient",
            """
import io.github.lucklike.httpclient.std.StdHttpClient;
import com.luckyframework.httpclient.proxy.annotations.Get;
import com.luckyframework.httpclient.proxy.annotations.HttpRequest;

@StdHttpClient
@HttpRequest("http://localhost:8106/tdi/api")
public interface TdiPathClient {

    @Get("/purchase")
    String purchase();
}
"""
        )
        val filtered = LuckyNavigatorFilter.filter(
            LuckyNavigatorModelBuilder().build(project),
            "tdi"
        )
        val client = filtered.projects.flatMap { it.groups }
            .single { it.kind == LuckyGroupKind.STD_CLIENT }
            .components
            .single()

        assertEquals("TdiPathClient", client.title)
        assertEquals(listOf("purchase"), client.items.map { it.name })
        assertTrue(LuckyNavigatorFilter.autoExpandedComponents(filtered, "tdi").isEmpty())
    }

    /** 请求方法命中时只保留命中的方法（未声明注解的标准客户端方法默认 POST），并默认展开该组件。 */
    fun testFilterByHttpMethodMatchesApis() {
        val filtered = LuckyNavigatorFilter.filter(demoClientModel(), "post")
        val client = filtered.projects.flatMap { it.groups }
            .single { it.kind == LuckyGroupKind.STD_CLIENT }
            .components
            .single()

        assertEquals(setOf("createUser", "plain"), client.items.map { it.name }.toSet())
        assertEquals(
            setOf("demo.DemoClient"),
            LuckyNavigatorFilter.autoExpandedComponents(filtered, "post")
        )
    }

    fun testFilterWithoutMatchReturnsEmptyModel() {
        assertTrue(LuckyNavigatorFilter.filter(demoClientModel(), "no-such-api").projects.isEmpty())
    }

    /**
     * 多级搜索：所有条件都需命中，按输入顺序逐级收窄结果；
     * 空白条件忽略，没有任何有效条件时返回原模型。
     */
    fun testMultiQueryFilterIntersectsResults() {
        val model = twoClientModel()

        // 第一级 "demo"：包名命中两个组件
        val byPackage = LuckyNavigatorFilter.filter(model, listOf("demo"))
        assertEquals(setOf("DemoClient", "OrderClient"), componentTitles(byPackage))

        // 第二级 "post"：只剩含 POST 方法的 DemoClient，而不是 OR 放大结果
        val narrowed = LuckyNavigatorFilter.filter(model, listOf("demo", "post"))
        assertEquals(setOf("DemoClient"), componentTitles(narrowed))
        assertEquals(
            setOf("createUser", "plain"),
            narrowed.projects.flatMap { it.groups }
                .flatMap { it.components }
                .single()
                .items
                .map { it.name }
                .toSet()
        )
        assertEquals(
            setOf("demo.DemoClient"),
            LuckyNavigatorFilter.autoExpandedComponents(narrowed, listOf("demo", "post"))
        )

        // 多条件与单条件委托结果一致，空白条件被忽略
        assertSame(model, LuckyNavigatorFilter.filter(model, listOf("  ", "")))
        assertEquals(
            LuckyNavigatorFilter.filter(model, "getUser").contentSignature(),
            LuckyNavigatorFilter.filter(model, listOf("getUser")).contentSignature()
        )
        assertEquals(
            LuckyNavigatorFilter.autoExpandedComponents(model, "getUser"),
            LuckyNavigatorFilter.autoExpandedComponents(model, listOf("getUser"))
        )

        // 互斥条件得到空模型
        assertTrue(
            LuckyNavigatorFilter.filter(model, listOf("demo", "listorders", "post"))
                .projects.isEmpty()
        )
    }

    /**
     * 长注释只匹配行内 50 字预览：类注释尾部与某方法注释各自命中一个条件时
     * 不能合成命中，也不能把不匹配的方法一并展示。
     */
    fun testMultiQueryFilterIgnoresHiddenCommentTail() {
        addClass(
            "LongDocApi",
            """
import io.github.lucklike.httpclient.discovery.HttpClient;
import com.luckyframework.httpclient.proxy.annotations.Get;

/**
 * OAuth2 认证客户端（RFC 6749）。
 * <pre>
 *     演示如何使用框架级OAuth2注解套件（oauth2.annotation包）声明式地对接OAuth2认证服务器，
 *     服务器地址、超时时间以及各方法的Mock配置在httpclient-configuration.yml中配置，
 *     授权码模式中生成授权URL的步骤由 GenerateAuthorizationUrlProxyPlugin 插件实现，
 * </pre>
 */
@HttpClient
public interface LongDocApi {

    /** 生成授权请求URL，由 GenerateAuthorizationUrlProxyPlugin 插件拦截执行，返回完整授权地址。 */
    @Get("/oauth2/authorize")
    String buildAuthorizationUrl(String clientId);

    @Get("/userinfo")
    String userInfo(String accessToken);

    @Get("/profile")
    String profile();
}
"""
        )
        val model = LuckyNavigatorModelBuilder().build(project)
        val component = model.projects.flatMap { it.groups }
            .single { it.kind == LuckyGroupKind.API }
            .components
            .single { it.title == "LongDocApi" }
        // 夹具确认：完整类注释含 mock/plugin，但超出 50 字预览；方法注释只命中 plugin
        assertTrue(component.comment!!.text.contains("Mock", ignoreCase = true))
        assertTrue(component.comment.text.contains("Plugin", ignoreCase = true))
        assertTrue(
            component.items.first { it.name == "buildAuthorizationUrl" }
                .comment!!.text.contains("Plugin", ignoreCase = true)
        )

        val queries = listOf("mock", "plugin")
        val filtered = LuckyNavigatorFilter.filter(model, queries)
        assertTrue(filtered.projects.isEmpty())
        assertTrue(LuckyNavigatorFilter.autoExpandedComponents(filtered, queries).isEmpty())
    }

    /**
     * 条件可由组件行与方法行共同满足，但必须落在同一个方法上；
     * 组件行自身覆盖全部条件时保留全部方法且不自动展开。
     */
    fun testMultiQueryFilterCombinesComponentAndMethod() {
        addClass(
            "MockPluginApi",
            """
import com.luckyframework.httpclient.proxy.spel.meta.LuckyComponent;
import com.luckyframework.httpclient.proxy.spel.meta.LuckyComponentType;
import com.luckyframework.httpclient.proxy.annotations.Get;
import com.luckyframework.httpclient.proxy.annotations.HttpRequest;

/** 使用插件实现的模拟接口。 */
@LuckyComponent(type = LuckyComponentType.API)
@HttpRequest("http://localhost:9999/mock-plugin")
public interface MockPluginApi {

    /** 获取资源列表。 */
    @Get("/resources")
    String resources();

    @Get("/stream")
    String inputStreamArray();
}
"""
        )
        val model = LuckyNavigatorModelBuilder().build(project)
        fun singleComponent(filtered: LuckyNavigatorModel): LuckyComponentNode =
            filtered.projects.flatMap { it.groups }
                .flatMap { it.packages }
                .flatMap { it.components }
                .single()

        val queries = listOf("plugin", "resources")
        val filtered = LuckyNavigatorFilter.filter(model, queries)
        val component = singleComponent(filtered)
        assertEquals("MockPluginApi", component.title)
        assertEquals(listOf("resources"), component.items.map { it.name })
        assertEquals(
            setOf("demo.MockPluginApi"),
            LuckyNavigatorFilter.autoExpandedComponents(filtered, queries)
        )

        val wholeQueries = listOf("mock", "plugin")
        val whole = LuckyNavigatorFilter.filter(model, wholeQueries)
        val wholeComponent = singleComponent(whole)
        assertEquals(
            setOf("resources", "inputStreamArray"),
            wholeComponent.items.map { it.name }.toSet()
        )
        assertTrue(LuckyNavigatorFilter.autoExpandedComponents(whole, wholeQueries).isEmpty())
    }

    private fun twoClientModel(): LuckyNavigatorModel {
        addClass(
            "DemoClient",
            """
import io.github.lucklike.httpclient.std.StdHttpClient;
import com.luckyframework.httpclient.proxy.annotations.Get;
import com.luckyframework.httpclient.proxy.annotations.Post;

@StdHttpClient
public interface DemoClient {

    @Get("/users/{id}")
    String getUser(String id);

    @Post("/users")
    String createUser(String body);

    String plain();
}
"""
        )
        addClass(
            "OrderClient",
            """
import io.github.lucklike.httpclient.std.StdHttpClient;
import com.luckyframework.httpclient.proxy.annotations.Get;

@StdHttpClient
public interface OrderClient {

    @Get("/orders")
    String listOrders();
}
"""
        )
        return LuckyNavigatorModelBuilder().build(project)
    }

    private fun componentTitles(model: LuckyNavigatorModel): Set<String> =
        model.projects.flatMap { it.groups }
            .flatMap { it.packages }
            .flatMap { it.components }
            .map { it.title }
            .toSet()

    private fun demoClientModel(): LuckyNavigatorModel {
        addClass(
            "DemoClient",
            """
import io.github.lucklike.httpclient.std.StdHttpClient;
import com.luckyframework.httpclient.proxy.annotations.Get;
import com.luckyframework.httpclient.proxy.annotations.Post;

@StdHttpClient
public interface DemoClient {

    @Get("/users/{id}")
    String getUser(String id);

    @Post("/users")
    String createUser(String body);

    String plain();
}
"""
        )
        return LuckyNavigatorModelBuilder().build(project)
    }

    fun testApiGroupIsNotShownWhenStdClientWins() {
        // @Get 的元注解链会在真实框架中把接口标记为 API 组件，
        // 同一接口必须只出现在 StdHttpClient 分组里
        addClass(
            "DuplicatedClient",
            """
import io.github.lucklike.httpclient.std.StdHttpClient;
import com.luckyframework.httpclient.proxy.annotations.Get;

@StdHttpClient
public interface DuplicatedClient {

    @Get("/dup")
    String dup();
}
"""
        )
        val model = LuckyNavigatorModelBuilder().build(project)

        val components = model.projects
            .flatMap { it.groups }
            .filter { it.kind == LuckyGroupKind.STD_CLIENT || it.kind == LuckyGroupKind.API }
            .flatMap { it.components }
        assertEquals(1, components.count { it.title == "DuplicatedClient" })
        assertTrue(
            model.projects.flatMap { it.groups }
                .single { it.kind == LuckyGroupKind.STD_CLIENT }
                .components
                .any { it.title == "DuplicatedClient" }
        )
    }

    fun testFunctionComponentUsesPublicStaticMethods() {
        addClass(
            "MathFunctions",
            """
import com.luckyframework.httpclient.proxy.spel.meta.LuckyComponent;
import com.luckyframework.httpclient.proxy.spel.meta.LuckyComponentType;

@LuckyComponent(type = LuckyComponentType.FUNCTION)
public final class MathFunctions {

    public static int add(int a, int b) {
        return a + b;
    }

    public static String greet(String name) {
        return "hi " + name;
    }

    private static int hidden() {
        return 0;
    }
}
"""
        )
        val model = LuckyNavigatorModelBuilder().build(project)

        val group = model.projects.flatMap { it.groups }
            .single { it.kind == LuckyGroupKind.FUNCTION }
        val component = group.components.single { it.title == "MathFunctions" }
        // 包名作为非 HTTP 组件的灰色副标题
        assertEquals("demo", component.subtitle)
        assertEquals(listOf("add", "greet"), component.items.map { it.name })

        val add = component.items.first() as LuckyItemNode.Function
        assertEquals("int", add.subtitle)
        assertTrue((add.element as NavigatablePsiElement).canNavigate())
        assertEquals("add", (add.element as PsiMethod).name)
    }

    /** `@DBClient` 的 `@LuckyComponent(type = DATABASE)` 应归入 `db` 分组。 */
    fun testDbClientAnnotationUsesDatabaseGroup() {
        addDbClientAnnotation()
        addClass(
            "DbUserApi",
            """
import io.github.lucklike.httpclient.dbclient.annotation.DBClient;

@DBClient
public interface DbUserApi {

    String findById(String id);
}
"""
        )
        val model = LuckyNavigatorModelBuilder().build(project)

        val group = model.projects.flatMap { it.groups }
            .single { it.kind == LuckyGroupKind.DATABASE }
        assertEquals("db", group.title)
        assertEquals(-1.0, group.priority)
        val component = group.components.single { it.title == "DbUserApi" }
        assertEquals(listOf("findById"), component.items.map { it.name })
    }

    /** HTTP 方法未写 path 时显示 `/`；非 HTTP 方法显示完整签名，重载不再无法区分。 */
    fun testMethodRowsShowSlashAndFullSignature() {
        addClass(
            "SignatureApi",
            """
import io.github.lucklike.httpclient.discovery.HttpClient;
import com.luckyframework.httpclient.proxy.annotations.Get;

@HttpClient
public interface SignatureApi {

    @Get
    String ping();

    String find(String id);

    String find(String id, int version);

    void save(String value, int version);
}
"""
        )
        val model = LuckyNavigatorModelBuilder().build(project)

        val group = model.projects.flatMap { it.groups }
            .single { it.kind == LuckyGroupKind.API }
        val component = group.components.single { it.title == "SignatureApi" }
        val items = component.items.filterIsInstance<LuckyItemNode.Api>()

        val ping = items.single { it.name == "ping" }
        assertEquals("GET", ping.httpMethod)
        assertEquals("/", ping.subtitle)
        assertNull(ping.signature)
        // HTTP 方法固定排在非 HTTP 方法前面（组内保持声明顺序）
        assertEquals("ping", items.first().name)

        val findById = items.single { it.signature == "find(String): String" }
        assertNull(findById.httpMethod)
        assertNull(findById.subtitle)
        assertEquals("find(String): String", findById.signature)

        val findByIdWithVersion = items.single { it.signature == "find(String, int): String" }
        assertEquals("find(String, int): String", findByIdWithVersion.signature)

        val save = items.single { it.signature == "save(String, int): void" }
        assertEquals("save(String, int): void", save.signature)
    }

    /**
     * 注释进入模型：组件的类注释与方法注释都按单行归一化；
     * 没有注释的方法不生成注释项，行内不展示折叠标记。
     */
    fun testApiItemsCarryMethodComments() {
        addCommentApi()
        val model = LuckyNavigatorModelBuilder().build(project)

        val component = model.projects.flatMap { it.groups }
            .single { it.kind == LuckyGroupKind.API }
            .components
            .single { it.title == "CommentApi" }
        assertEquals("演示组件。 提供天气与票房查询。", component.comment?.text)
        assertEquals("demo.CommentApi", component.comment?.key)
        val items = component.items.filterIsInstance<LuckyItemNode.Api>()

        val weather = items.single { it.name == "weather" }
        assertEquals("查询天气。 支持按城市名查询。", weather.comment?.text)
        assertEquals("demo.CommentApi#weather(String)", weather.comment?.key)

        val box = items.single { it.name == "box" }
        assertEquals("查询电影票房 支持分页", box.comment?.text)

        assertNull(items.single { it.name == "plain" }.comment)
    }

    /**
     * 搜索命中注释：方法名/路径之外的 Javadoc、行注释和组件注释都参与匹配。
     * 方法注释命中的组件默认展开；只命中组件注释时保留组件行但保持折叠。
     */
    fun testFilterMatchesComments() {
        addCommentApi()
        val model = LuckyNavigatorModelBuilder().build(project)

        val byJavadoc = LuckyNavigatorFilter.filter(model, "城市名")
        assertEquals(1, byJavadoc.projects.flatMap { it.groups }.flatMap { it.components }.size)
        assertEquals(
            setOf("demo.CommentApi"),
            LuckyNavigatorFilter.autoExpandedComponents(byJavadoc, "城市名")
        )

        val byLineComment = LuckyNavigatorFilter.filter(model, "支持分页")
        assertEquals(1, byLineComment.projects.flatMap { it.groups }.flatMap { it.components }.size)
        assertEquals(
            setOf("demo.CommentApi"),
            LuckyNavigatorFilter.autoExpandedComponents(byLineComment, "支持分页")
        )

        val byComponentComment = LuckyNavigatorFilter.filter(model, "演示组件")
        assertEquals(1, byComponentComment.projects.flatMap { it.groups }.flatMap { it.components }.size)
        assertTrue(
            LuckyNavigatorFilter.autoExpandedComponents(byComponentComment, "演示组件").isEmpty()
        )
    }

    /** `@DBClient` 注解夹具：`@LuckyComponent(type = DATABASE)` 的组件入口。 */
    private fun addDbClientAnnotation() {
        myFixture.addFileToProject(
            "io/github/lucklike/httpclient/dbclient/annotation/DBClient.java",
            """
package io.github.lucklike.httpclient.dbclient.annotation;

import com.luckyframework.httpclient.proxy.spel.meta.LuckyComponent;
import com.luckyframework.httpclient.proxy.spel.meta.LuckyComponentType;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@LuckyComponent(type = LuckyComponentType.DATABASE, group = "db", priority = -1)
public @interface DBClient {}
"""
        )
    }

    /** `CommentApi` 夹具：组件注释、Javadoc 方法、行注释方法与无注释方法各一个。 */
    private fun addCommentApi() {
        addClass(
            "CommentApi",
            """
import io.github.lucklike.httpclient.discovery.HttpClient;
import com.luckyframework.httpclient.proxy.annotations.Get;

/**
 * 演示组件。
 * 提供天气与票房查询。
 */
@HttpClient
public interface CommentApi {

    /**
     * 查询天气。
     * 支持按城市名查询。
     * @param city 城市
     */
    @Get("/weather")
    String weather(String city);

    // 查询电影票房
    // 支持分页
    @Get("/box")
    String box();

    @Get("/plain")
    String plain();
}
"""
        )
    }

    /** 新元注解暂不可解析时，legacy `@HttpClient` 仍应通过根注解清单被收集。 */
    fun testLegacyClientCollectedWithoutLuckyComponentMetaAnnotation() {
        val metaAnnotationFile = myFixture.findFileInTempDir(
            "com/luckyframework/httpclient/proxy/spel/meta/LuckyComponent.java"
        )
        assertNotNull(metaAnnotationFile)
        WriteCommandAction.runWriteCommandAction(project) { metaAnnotationFile!!.delete(this) }
        assertNull(
            JavaPsiFacade.getInstance(project)
                .findClass(
                    "com.luckyframework.httpclient.proxy.spel.meta.LuckyComponent",
                    GlobalSearchScope.allScope(project)
                )
        )
        SpelRuntimeSymbols.invalidate(project)

        addClass(
            "LegacyClientWithoutMeta",
            """
import io.github.lucklike.httpclient.discovery.HttpClient;

@HttpClient
public interface LegacyClientWithoutMeta {

    String call();
}
"""
        )
        val model = LuckyNavigatorModelBuilder().build(project)

        val group = model.projects.flatMap { it.groups }
            .single { it.kind == LuckyGroupKind.API }
        assertTrue(group.components.any { it.title == "LegacyClientWithoutMeta" })
    }

    fun testAutoComponentInfersApiGroup() {
        addClass(
            "AutoApi",
            """
import com.luckyframework.httpclient.proxy.annotations.Get;
import com.luckyframework.httpclient.proxy.spel.meta.LuckyComponent;

@LuckyComponent
public interface AutoApi {

    @Get("/auto")
    String fetch();
}
"""
        )
        val model = LuckyNavigatorModelBuilder().build(project)

        val group = model.projects.flatMap { it.groups }
            .single { it.kind == LuckyGroupKind.API }
        val component = group.components.single { it.title == "AutoApi" }
        val item = component.items.single() as LuckyItemNode.Api
        assertEquals("GET", item.httpMethod)
        assertEquals("/auto", item.subtitle)
    }

    /** 旧版注解没有 group/priority 属性时，回退到枚举内置的兜底标题。 */
    fun testFallbackGroupTitlesUseKindNames() {
        assertEquals("std", LuckyGroupKind.STD_CLIENT.title)
        assertEquals("httpclient", LuckyGroupKind.API.title)
        assertEquals("db", LuckyGroupKind.DATABASE.title)
        assertEquals("function", LuckyGroupKind.FUNCTION.title)
        assertEquals("config", LuckyGroupKind.CONFIG.title)
        assertEquals("support", LuckyGroupKind.SUPPORT.title)
        assertEquals("other", LuckyGroupKind.OTHER.title)
    }

    /** 兜底优先级升序：std、httpclient、db、function、config、support、other。 */
    fun testFallbackGroupPrioritiesAreAscending() {
        assertEquals(
            LuckyGroupKind.values().toList(),
            LuckyGroupKind.values().sortedBy { it.priority }
        )
    }

    /** 分组名称与顺序读取 `@LuckyComponent`：priority 小的组在前，与枚举声明顺序无关。 */
    fun testGroupsFollowDeclaredGroupAndPriority() {
        addGroupAnnotation("AlphaApi", "alpha", 10)
        addGroupAnnotation("ZetaApi", "zeta", 30)
        addClientOfAnnotation("AlphaApi", "AlphaClient")
        addClientOfAnnotation("ZetaApi", "ZetaClient")

        val groups = LuckyNavigatorModelBuilder().build(project).projects.single().groups

        assertEquals(listOf("alpha", "zeta"), groups.map { it.title })
        assertEquals(listOf(10.0, 30.0), groups.map { it.priority })
    }

    /** 同一分组来自多个组件时，组优先级取组内最小值。 */
    fun testGroupPriorityUsesMinimumOfMembers() {
        addGroupAnnotation("SharedHighApi", "shared", 20)
        addGroupAnnotation("SharedLowApi", "shared", 5)
        addGroupAnnotation("MiddleApi", "middle", 10)
        addClientOfAnnotation("SharedHighApi", "SharedHighClient")
        addClientOfAnnotation("SharedLowApi", "SharedLowClient")
        addClientOfAnnotation("MiddleApi", "MiddleClient")

        val groups = LuckyNavigatorModelBuilder().build(project).projects.single().groups

        assertEquals(listOf("shared", "middle"), groups.map { it.title })
        assertEquals(listOf(5.0, 10.0), groups.map { it.priority })
    }

    /** 在 `demo` 包下声明一个带 group/priority 的 API 组件元注解。 */
    private fun addGroupAnnotation(name: String, group: String, priority: Int) {
        addClass(
            name,
            """
import com.luckyframework.httpclient.proxy.spel.meta.LuckyComponent;
import com.luckyframework.httpclient.proxy.spel.meta.LuckyComponentType;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@LuckyComponent(type = LuckyComponentType.API, group = "$group", priority = $priority)
public @interface $name {}
"""
        )
    }

    /** 声明一个使用指定组件元注解的接口，接口方法无需 HTTP 注解。 */
    private fun addClientOfAnnotation(annotationName: String, clientName: String) {
        addClass(
            clientName,
            """
@$annotationName
public interface $clientName {

    String call();
}
"""
        )
    }

    fun testEmptyProjectReturnsEmptyModel() {
        val model = LuckyNavigatorModelBuilder().build(project)
        assertTrue(model.projects.isEmpty())
    }

    /** 模块按内容根目录嵌套：子模块归属路径最深的祖先模块。 */
    fun testModuleParentsFollowContentRootNesting() {
        assertEquals(
            mapOf(
                "auth-server" to "ldemo",
                "service" to "ldemo"
            ),
            moduleParentsOf(
                listOf(
                    LuckyModuleLocation("ldemo", "D:/lucklike/ldemo"),
                    LuckyModuleLocation("auth-server", "D:/lucklike/ldemo/auth-server"),
                    LuckyModuleLocation("service", "D:/lucklike/ldemo/service"),
                    LuckyModuleLocation("other", "D:/lucklike/other")
                )
            )
        )
    }

    /** 搜索命中子模块时保留父模块，清空搜索后层级不会丢失。 */
    fun testFilterKeepsParentModuleWithMatchingChild() {
        val psiClass = addClass("NestedApi", "public class NestedApi {}")
        val component = LuckyComponentNode(
            title = "NestedApi",
            qualifiedName = "demo.NestedApi",
            subtitle = null,
            psiClass = psiClass,
            items = emptyList()
        )
        val child = LuckyProjectNode(
            "auth-server",
            listOf(
                LuckyGroupNode(
                    LuckyGroupKind.API,
                    listOf(LuckyPackageNode("demo", listOf(component)))
                )
            ),
            LuckyProjectKind.MODULE
        )
        val parent = LuckyProjectNode(
            "ldemo",
            emptyList(),
            LuckyProjectKind.MODULE,
            listOf(child)
        )

        val filtered = LuckyNavigatorFilter.filter(
            LuckyNavigatorModel(listOf(parent)),
            "NestedApi"
        )

        val root = filtered.projects.single()
        assertEquals("ldemo", root.name)
        assertEquals("auth-server", root.children.single().name)
        assertEquals(1, root.componentCount)
    }

    /** 搜索 jar 名时保留 External Libraries 与 jar 层级。 */
    fun testFilterByLibraryNameKeepsJarLevel() {
        val psiClass = addClass("JarApi", "public class JarApi {}")
        val component = LuckyComponentNode(
            title = "JarApi",
            qualifiedName = "demo.JarApi",
            subtitle = null,
            psiClass = psiClass,
            items = emptyList()
        )
        val jar = LuckyProjectNode(
            "Maven: com.example:demo-lib:1.0",
            listOf(
                LuckyGroupNode(
                    LuckyGroupKind.API,
                    listOf(LuckyPackageNode("demo", listOf(component)))
                )
            ),
            LuckyProjectKind.JAR
        )
        val libraries = LuckyProjectNode(
            LuckyNavigatorModelBuilder.EXTERNAL_LIBRARIES,
            emptyList(),
            LuckyProjectKind.LIBRARY,
            listOf(jar)
        )

        val filtered = LuckyNavigatorFilter.filter(
            LuckyNavigatorModel(listOf(libraries)),
            "demo-lib"
        )

        val root = filtered.projects.single()
        assertEquals(LuckyProjectKind.LIBRARY, root.kind)
        assertEquals("Maven: com.example:demo-lib:1.0", root.children.single().name)
    }

    /** 包名默认展示；关闭后只隐藏包名副标题，baseUrl 等副标题仍保留。 */
    fun testPackageSubtitleVisibility() {
        val psiClass = addClass("PackageOnly", "public class PackageOnly {}")
        val component = LuckyComponentNode(
            title = "PackageOnly",
            qualifiedName = "demo.PackageOnly",
            subtitle = "demo",
            psiClass = psiClass,
            items = emptyList()
        )

        assertTrue(isPackageSubtitle(component))
        assertFalse(isPackageSubtitle(component.copy(subtitle = "http://api.example.com")))
        assertTrue(LuckyHttpClientSettings().isShowPackageNames)
    }

    /** 增量构建：脏模块重建，未指定脏模块时直接复用上次节点。 */
    fun testIncrementalBuildReusesUnchangedModules() {
        val psiClass = addClass(
            "IncrementalClient",
            """
import com.luckyframework.httpclient.proxy.annotations.HttpRequest;

@HttpRequest("http://api.example.com")
public interface IncrementalClient {
    String first();
}
"""
        )
        val moduleName = ModuleUtilCore.findModuleForPsiElement(psiClass)?.name
            ?: error("测试类没有归属模块")
        val builder = LuckyNavigatorModelBuilder()
        val initial = builder.build(project)
        val initialComponent = initial.projects.flatMap { it.groups }
            .flatMap { it.components }
            .single { it.qualifiedName == "demo.IncrementalClient" }
        assertEquals(1, initialComponent.items.size)

        WriteCommandAction.runWriteCommandAction(project) {
            psiClass.add(
                JavaPsiFacade.getElementFactory(project)
                    .createMethod("second", PsiType.VOID)
            )
        }

        val refreshed = builder.build(project, initial, setOf(moduleName))
        val refreshedComponent = refreshed.projects.flatMap { it.groups }
            .flatMap { it.components }
            .single { it.qualifiedName == "demo.IncrementalClient" }
        assertEquals(2, refreshedComponent.items.size)
        assertNotSame(
            "声明变化后模型签名必须变化",
            initial.contentSignature(),
            refreshed.contentSignature()
        )

        // 没有脏模块时模型节点原样复用，避免再次构建包/组件树
        val reused = builder.build(project, refreshed, emptySet())
        assertSame(refreshed.projects.single(), reused.projects.single())
        assertEquals(refreshed.contentSignature(), reused.contentSignature())
    }
}
