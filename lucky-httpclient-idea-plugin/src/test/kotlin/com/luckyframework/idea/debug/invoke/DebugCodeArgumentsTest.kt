package com.luckyframework.idea.debug.invoke

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Label 模式 Java 骨架的生成规则。
 *
 * 返回类型必须保留泛型实参并按简单名 + import 输出；骨架类标注 @Component，
 * launcher 用 Spring 容器创建实例并注入依赖，create() 因此是实例方法。
 */
class DebugCodeArgumentsTest {

    @Test
    fun `skeleton keeps generic arguments and imports them`() {
        val parameter = DebugParameter(
            index = 0,
            name = "handler",
            typeName = "com.luckyframework.httpclient.proxy.handle.ResultHandler",
            kind = DebugParameterKind.CODE,
            genericTypeName = "com.luckyframework.httpclient.proxy.handle.ResultHandler" +
                "<com.luckyframework.httpclient.core.meta.Response>"
        )

        assertEquals(
            """
            import com.luckyframework.httpclient.core.meta.Response;
            import com.luckyframework.httpclient.proxy.handle.ResultHandler;
            import org.springframework.stereotype.Component;

            @Component
            public class LuckyDebugArg0 {
                /**
                 * Build the argument value handed to the target method.
                 *
                 * The debug launcher compiles this class against your project classpath
                 * and creates it as a Spring bean, so @Autowired / @Value fields are
                 * injected from the running context. Return a ResultHandler instance;
                 * keep the class name, @Component and this create() signature.
                 */
                public ResultHandler<Response> create() throws Throwable {
                    // TODO: return a ResultHandler instance
                    return null;
                }
            }
            """.trimIndent() + "\n",
            DebugCodeArguments.skeleton(parameter)
        )
    }

    @Test
    fun `skeleton without generic arguments stays single import`() {
        val parameter = DebugParameter(
            index = 1,
            name = "listener",
            typeName = "com.example.EventListener",
            kind = DebugParameterKind.CODE
        )

        assertEquals(
            """
            import com.example.EventListener;
            import org.springframework.stereotype.Component;

            @Component
            public class LuckyDebugArg1 {
                /**
                 * Build the argument value handed to the target method.
                 *
                 * The debug launcher compiles this class against your project classpath
                 * and creates it as a Spring bean, so @Autowired / @Value fields are
                 * injected from the running context. Return a EventListener instance;
                 * keep the class name, @Component and this create() signature.
                 */
                public EventListener create() throws Throwable {
                    // TODO: return a EventListener instance
                    return null;
                }
            }
            """.trimIndent() + "\n",
            DebugCodeArguments.skeleton(parameter)
        )
    }

    @Test
    fun `skeleton simplifies java lang arguments and keeps wildcards`() {
        val parameter = DebugParameter(
            index = 2,
            name = "handler",
            typeName = "p.Handler",
            kind = DebugParameterKind.CODE,
            genericTypeName = "p.Handler<p.Result<java.lang.String, ? extends java.lang.Number>>"
        )

        val source = DebugCodeArguments.skeleton(parameter)

        // java.lang 的顶层类不需要 import，嵌套泛型与通配符结构原样保留
        assertTrue(
            source,
            source.contains("public Handler<Result<String, ? extends Number>> create()")
        )
        assertTrue(source, source.contains("import p.Handler;"))
        assertTrue(source, source.contains("import p.Result;"))
        assertTrue(source, source.contains("import org.springframework.stereotype.Component;"))
        assertFalse(source, source.contains("import java.lang.String;"))
        assertFalse(source, source.contains("import java.lang.Number;"))
    }

    @Test
    fun `skeleton keeps default package types as simple names`() {
        val parameter = DebugParameter(
            index = 3,
            name = "handler",
            typeName = "Handler",
            kind = DebugParameterKind.CODE,
            genericTypeName = "Handler<Response>"
        )

        val source = DebugCodeArguments.skeleton(parameter)

        // 默认包的类型无法 import，与骨架类同包，直接用简单名
        assertFalse(source, source.contains("import Handler;"))
        assertFalse(source, source.contains("import Response;"))
        assertTrue(source, source.contains("import org.springframework.stereotype.Component;"))
        assertTrue(source, source.contains("public Handler<Response> create()"))
    }

    @Test
    fun `skeleton renders nested generics wildcards and arrays`() {
        val nested = DebugParameter(
            index = 4,
            name = "handler",
            typeName = "p.Handler",
            kind = DebugParameterKind.CODE,
            genericTypeName = "p.Handler<p.Result<p.Response>>"
        )

        assertEquals(
            """
            import org.springframework.stereotype.Component;
            import p.Handler;
            import p.Response;
            import p.Result;

            @Component
            public class LuckyDebugArg4 {
                /**
                 * Build the argument value handed to the target method.
                 *
                 * The debug launcher compiles this class against your project classpath
                 * and creates it as a Spring bean, so @Autowired / @Value fields are
                 * injected from the running context. Return a Handler instance;
                 * keep the class name, @Component and this create() signature.
                 */
                public Handler<Result<Response>> create() throws Throwable {
                    // TODO: return a Handler instance
                    return null;
                }
            }
            """.trimIndent() + "\n",
            DebugCodeArguments.skeleton(nested)
        )

        val superWildcard = DebugParameter(
            index = 5,
            name = "handler",
            typeName = "p.Handler",
            kind = DebugParameterKind.CODE,
            genericTypeName = "p.Handler<? super p.Response>"
        )

        assertEquals(
            """
            import org.springframework.stereotype.Component;
            import p.Handler;
            import p.Response;

            @Component
            public class LuckyDebugArg5 {
                /**
                 * Build the argument value handed to the target method.
                 *
                 * The debug launcher compiles this class against your project classpath
                 * and creates it as a Spring bean, so @Autowired / @Value fields are
                 * injected from the running context. Return a Handler instance;
                 * keep the class name, @Component and this create() signature.
                 */
                public Handler<? super Response> create() throws Throwable {
                    // TODO: return a Handler instance
                    return null;
                }
            }
            """.trimIndent() + "\n",
            DebugCodeArguments.skeleton(superWildcard)
        )

        val array = DebugParameter(
            index = 6,
            name = "handler",
            typeName = "p.Handler",
            kind = DebugParameterKind.CODE,
            genericTypeName = "p.Handler<java.lang.String[]>"
        )

        assertEquals(
            """
            import org.springframework.stereotype.Component;
            import p.Handler;

            @Component
            public class LuckyDebugArg6 {
                /**
                 * Build the argument value handed to the target method.
                 *
                 * The debug launcher compiles this class against your project classpath
                 * and creates it as a Spring bean, so @Autowired / @Value fields are
                 * injected from the running context. Return a Handler instance;
                 * keep the class name, @Component and this create() signature.
                 */
                public Handler<String[]> create() throws Throwable {
                    // TODO: return a Handler instance
                    return null;
                }
            }
            """.trimIndent() + "\n",
            DebugCodeArguments.skeleton(array)
        )
    }

    @Test
    fun `skeleton renders parameterized array type arguments`() {
        val parameter = DebugParameter(
            index = 7,
            name = "handler",
            typeName = "p.Handler",
            kind = DebugParameterKind.CODE,
            genericTypeName = "p.Handler<java.util.List<p.Response>[]>"
        )

        // 数组维度尾在泛型实参之后，必须先剥掉 [] 再解析 <>，否则会切坏 '>'
        assertEquals(
            """
            import java.util.List;
            import org.springframework.stereotype.Component;
            import p.Handler;
            import p.Response;

            @Component
            public class LuckyDebugArg7 {
                /**
                 * Build the argument value handed to the target method.
                 *
                 * The debug launcher compiles this class against your project classpath
                 * and creates it as a Spring bean, so @Autowired / @Value fields are
                 * injected from the running context. Return a Handler instance;
                 * keep the class name, @Component and this create() signature.
                 */
                public Handler<List<Response>[]> create() throws Throwable {
                    // TODO: return a Handler instance
                    return null;
                }
            }
            """.trimIndent() + "\n",
            DebugCodeArguments.skeleton(parameter)
        )
    }

    @Test
    fun `skeleton imports nested types by source name`() {
        val parameter = DebugParameter(
            index = 8,
            name = "handler",
            typeName = "p.Api\$Outer\$InnerHandler",
            kind = DebugParameterKind.CODE,
            genericTypeName = "p.Api.Outer.InnerHandler"
        )

        // 擦除名是 $ 连接的 binary name，源码骨架必须回到 import 能接受的规范名
        val source = DebugCodeArguments.skeleton(parameter)

        assertTrue(source, source.contains("import p.Api.Outer.InnerHandler;"))
        assertTrue(source, source.contains("public InnerHandler create() throws Throwable"))
        assertTrue(source, source.contains("@Component"))
        assertFalse(source, source.contains("import p.Api\$Outer\$InnerHandler;"))
    }
}
