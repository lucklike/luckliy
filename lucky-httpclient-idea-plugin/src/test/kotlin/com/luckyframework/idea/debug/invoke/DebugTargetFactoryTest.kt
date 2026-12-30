package com.luckyframework.idea.debug.invoke

import com.intellij.openapi.module.ModuleManager
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiMethod
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.luckyframework.idea.debug.protocol.DebugProtocol

/**
 * 调试目标的请求路径解析。
 *
 * 头部按「方法徽标 + 完整路径」展示，数据必须与侧边栏走同一套注解规则：
 * 请求方法沿元注解链读取，baseUrl 取类级 `url`，path 取方法级 `value`。
 */
class DebugTargetFactoryTest : BasePlatformTestCase() {

    override fun setUp() {
        super.setUp()
        myFixture.addFileToProject(
            "com/luckyframework/httpclient/proxy/annotations/RequestMethod.java",
            """
            package com.luckyframework.httpclient.proxy.annotations;

            public enum RequestMethod {
                GET, POST, NON
            }
            """.trimIndent()
        )
        myFixture.addFileToProject(
            "com/luckyframework/httpclient/proxy/annotations/HttpRequest.java",
            """
            package com.luckyframework.httpclient.proxy.annotations;

            public @interface HttpRequest {
                String url() default "";
                String func() default "";
                RequestMethod method() default RequestMethod.NON;
            }
            """.trimIndent()
        )
        myFixture.addFileToProject(
            "com/luckyframework/httpclient/proxy/annotations/Get.java",
            """
            package com.luckyframework.httpclient.proxy.annotations;

            @HttpRequest(method = RequestMethod.GET)
            public @interface Get {
                String value() default "";
            }
            """.trimIndent()
        )
    }

    fun testTargetCarriesRequestPathFromAnnotations() {
        val target = targetOf(
            """
            package p;

            import com.luckyframework.httpclient.proxy.annotations.Get;
            import com.luckyframework.httpclient.proxy.annotations.HttpRequest;

            @HttpRequest(url = "http://localhost:8080")
            public interface Api {

                @Get("/users")
                String users();
            }
            """
        )

        assertEquals("GET", target.httpMethod)
        assertEquals("http://localhost:8080", target.baseUrl)
        assertEquals("/users", target.requestPath)
    }

    fun testTargetCarriesReturnTypeFields() {
        myFixture.addFileToProject(
            "p/PageResult.java",
            """
            package p;

            public class PageResult {
                /** 总数 */
                private long total;
                private String name;
            }
            """.trimIndent()
        )
        val target = targetOf(
            """
            package p;

            public interface Api {

                PageResult query();
            }
            """
        )

        val returnType = target.returnType ?: error("return type should be collected")
        assertEquals("result", returnType.name)
        assertEquals(DebugParameterKind.OBJECT, returnType.kind)
        assertEquals(listOf("total", "name"), returnType.fields.map { it.name })
        assertEquals("总数", returnType.fields.first().description)
    }

    /** 继承方法的目标类与 baseUrl 取组件类，而不是声明它的父接口。 */
    fun testInheritedMethodUsesComponentClass() {
        myFixture.addFileToProject(
            "p/BaseApi.java",
            """
            package p;

            import com.luckyframework.httpclient.proxy.annotations.Get;

            public interface BaseApi {

                @Get("/base")
                String base();
            }
            """.trimIndent()
        )
        myFixture.configureByText(
            "ChildApi.java",
            """
            package p;

            import com.luckyframework.httpclient.proxy.annotations.HttpRequest;

            @HttpRequest(url = "http://localhost:8080")
            public interface ChildApi extends BaseApi {
            }
            """.trimIndent()
        )
        val child = (myFixture.file as PsiJavaFile).classes.single()
        val method = child.findMethodsByName("base", true).single()
        val module = ModuleManager.getInstance(project).modules.first()

        val target = DebugTargetFactory.of(module, method, child)
            ?: error("DebugTargetFactory returned null")

        assertEquals("p.ChildApi", target.className)
        assertEquals("http://localhost:8080", target.baseUrl)
        assertEquals("GET", target.httpMethod)
        assertEquals("/base", target.requestPath)
    }

    /**
     * 继承方法的参数/返回值按组件类的类型实参展开。
     *
     * 头部方法路径、Args 骨架与 Script 骨架都读取 collector 的结果：
     * `BaseApi<E>` 的 `E` 必须展示为 `UserEntity`，不能退化成擦除后的 Object。
     */
    fun testInheritedMethodTypesUseComponentTypeArguments() {
        myFixture.addFileToProject(
            "p/UserEntity.java",
            """
            package p;

            public class UserEntity {
            }
            """.trimIndent()
        )
        myFixture.addFileToProject(
            "p/LambdaClientQueryBuilder.java",
            """
            package p;

            public class LambdaClientQueryBuilder<T> {
            }
            """.trimIndent()
        )
        myFixture.addFileToProject(
            "p/BaseApi.java",
            """
            package p;

            public interface BaseApi<E> {

                LambdaClientQueryBuilder<E> lambdaQuery(E entity);

                E entityClass();
            }
            """.trimIndent()
        )
        myFixture.configureByText(
            "ChildApi.java",
            """
            package p;

            public interface ChildApi extends BaseApi<UserEntity> {
            }
            """.trimIndent()
        )
        val child = (myFixture.file as PsiJavaFile).classes.single()
        val module = ModuleManager.getInstance(project).modules.first()

        val target = DebugTargetFactory.of(module, child.findMethodsByName("lambdaQuery", true).single(), child)
            ?: error("DebugTargetFactory returned null")
        val entity = target.parameters.single()
        // 协议用声明视角的擦除签名：launcher 运行期只能拿 selectList(Object)
        assertEquals("java.lang.Object", entity.typeName)
        // 展示与骨架用组件视角：BaseApi<UserEntity> 的 E 已展开
        assertEquals("p.UserEntity", entity.displayTypeName)
        assertEquals("p.UserEntity", entity.genericTypeName)
        assertEquals(listOf("java.lang.Object"), target.parameterTypes)
        assertEquals(listOf("p.UserEntity"), target.displayParameterTypes)
        assertEquals("lambdaQuery(p.UserEntity)", target.signature)
        assertTrue(DebugCodeArguments.skeleton(entity).contains("public UserEntity create()"))

        val returnType = target.returnType ?: error("return type should be collected")
        assertEquals("p.LambdaClientQueryBuilder", returnType.typeName)
        assertEquals("p.LambdaClientQueryBuilder<p.UserEntity>", returnType.genericTypeName)
        assertTrue(DebugResultScript.skeleton(target).contains("LambdaClientQueryBuilder<UserEntity> result"))

        // 直接返回类型变量的方法同样要替换成组件类的实参
        val entityClass = DebugTargetFactory.of(module, child.findMethodsByName("entityClass", true).single(), child)
            ?: error("DebugTargetFactory returned null")
        assertEquals("p.UserEntity", entityClass.returnType?.genericTypeName)
    }

    /**
     * 有界类型变量的擦除取最左 extends 上界（JLS 4.6）。
     *
     * raw 继承（`extends BaseApi`）时组件类没有实参可替换，
     * 声明视角的 `E extends UserEntity` 运行期擦除仍是 `UserEntity`，
     * 协议必须发送它，否则有重载时 launcher 定位不到方法。
     */
    fun testBoundedTypeVariableErasesToItsBound() {
        myFixture.addFileToProject(
            "p/UserEntity.java",
            """
            package p;

            public class UserEntity {
            }
            """.trimIndent()
        )
        myFixture.addFileToProject(
            "p/BaseBoundedApi.java",
            """
            package p;

            public interface BaseBoundedApi<E extends UserEntity> {

                String save(E entity);
            }
            """.trimIndent()
        )
        myFixture.configureByText(
            "RawChildApi.java",
            """
            package p;

            public interface RawChildApi extends BaseBoundedApi {
            }
            """.trimIndent()
        )
        val child = (myFixture.file as PsiJavaFile).classes.single()
        val module = ModuleManager.getInstance(project).modules.first()

        val target = DebugTargetFactory.of(module, child.findMethodsByName("save", true).single(), child)
            ?: error("DebugTargetFactory returned null")
        val entity = target.parameters.single()
        // 无实参可替换时按上界擦除，不能退化为 Object
        assertEquals("p.UserEntity", entity.typeName)
        assertEquals("p.UserEntity", entity.displayTypeName)
        assertEquals(listOf("p.UserEntity"), target.parameterTypes)
    }

    /** 泛型方法自身的类型参数同样按最左上界擦除。 */
    fun testGenericMethodTypeParameterErasesToItsBound() {
        myFixture.addFileToProject(
            "p/BoundEntity.java",
            """
            package p;

            public class BoundEntity {
            }
            """.trimIndent()
        )
        val target = targetOf(
            """
            package p;

            public interface GenericApi {

                <T extends BoundEntity> String save(T value);
            }
            """
        )

        assertEquals("p.BoundEntity", target.parameters.single().typeName)
    }

    fun testMethodWithoutHttpAnnotationKeepsRequestPathEmpty() {
        val target = targetOf(
            """
            package p;

            public interface Api {

                String legacy();
            }
            """
        )

        assertNull(target.httpMethod)
        assertNull(target.baseUrl)
        assertNull(target.requestPath)
    }

    /**
     * Bean 节点带 beanName 时切到容器真实单例模式（Spring Beans 分组入口）：
     * 方法即使声明了 HTTP 注解也不再解析路径——Bean 方法不是远程接口，
     * launcher 按名字 getBean 后直接反射调用。
     */
    fun testBeanNameSwitchesTargetToBeanMode() {
        myFixture.configureByText(
            "Api.java",
            """
            package p;

            import com.luckyframework.httpclient.proxy.annotations.Get;
            import com.luckyframework.httpclient.proxy.annotations.HttpRequest;

            @HttpRequest(url = "http://localhost:8080")
            public interface Api {

                @Get("/users")
                String users();
            }
            """.trimIndent()
        )
        val method = PsiTreeUtil.findChildrenOfType(myFixture.file, PsiMethod::class.java)
            .first { !it.isConstructor }
        val module = ModuleManager.getInstance(project).modules.first()

        val target = DebugTargetFactory.of(module, method, null, "apiBean")
            ?: error("DebugTargetFactory returned null")

        assertEquals(DebugProtocol.MODE_BEAN, target.invokeMode)
        assertEquals("apiBean", target.beanName)
        assertEquals("p.Api", target.className)
        assertEquals("users()", target.signature)
        assertNull(target.httpMethod)
        assertNull(target.baseUrl)
        assertNull(target.requestPath)
    }

    /** 空白 beanName 视作非 Bean 入口，保持缺省 proxy 语义。 */
    fun testBlankBeanNameKeepsProxyMode() {
        myFixture.configureByText("Api2.java", "package p;\n\npublic interface Api2 {\n\n    String legacy();\n}\n")
        val method = PsiTreeUtil.findChildrenOfType(myFixture.file, PsiMethod::class.java)
            .first { !it.isConstructor }
        val module = ModuleManager.getInstance(project).modules.first()

        val bean = DebugTargetFactory.of(module, method, null, " ")
            ?: error("DebugTargetFactory returned null")

        assertEquals(DebugProtocol.MODE_PROXY, bean.invokeMode)
        assertNull(bean.beanName)
    }

    private fun targetOf(text: String): DebugTarget {
        myFixture.configureByText("Api.java", text.trimIndent())
        val method = PsiTreeUtil.findChildrenOfType(myFixture.file, PsiMethod::class.java)
            .first { !it.isConstructor }
        val module = ModuleManager.getInstance(project).modules.first()
        return DebugTargetFactory.of(module, method)
            ?: error("DebugTargetFactory returned null")
    }
}
