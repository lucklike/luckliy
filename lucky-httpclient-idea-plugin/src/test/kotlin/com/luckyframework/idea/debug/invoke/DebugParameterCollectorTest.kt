package com.luckyframework.idea.debug.invoke

import com.intellij.openapi.module.ModuleManager
import com.intellij.psi.PsiMethod
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase

/**
 * 调试参数收集的 fixture 测试。
 *
 * 覆盖运行期最容易出错的三个边界：`@Param` 名称覆盖与编译期参数名回退、
 * 数组/可变参数/枚举的 kind、泛型与类型变量的擦除结果。
 */
class DebugParameterCollectorTest : BasePlatformTestCase() {

    private val collector = DebugParameterCollector()

    override fun setUp() {
        super.setUp()
        myFixture.addFileToProject(
            "com/luckyframework/reflect/Param.java",
            """
            package com.luckyframework.reflect;

            public @interface Param {
                String value() default "";
            }
            """.trimIndent()
        )
        // MockJdk 不含 java.lang/java.util，补上测试用到的类型，
        // 否则 PsiClassType.resolve() 返回 null，类型名会退化为短名
        myFixture.addFileToProject("java/lang/String.java", "package java.lang; public class String {}")
        myFixture.addFileToProject("java/lang/Number.java", "package java.lang; public abstract class Number {}")
        myFixture.addFileToProject("java/lang/Integer.java", "package java.lang; public class Integer {}")
        myFixture.addFileToProject("java/lang/Boolean.java", "package java.lang; public class Boolean {}")
        myFixture.addFileToProject("java/math/BigDecimal.java", "package java.math; public class BigDecimal {}")
        myFixture.addFileToProject("java/lang/CharSequence.java", "package java.lang; public interface CharSequence {}")
        myFixture.addFileToProject("java/util/List.java", "package java.util; public interface List<E> {}")
        myFixture.addFileToProject("java/util/Map.java", "package java.util; public interface Map<K, V> {}")
        myFixture.addFileToProject("java/io/InputStream.java", "package java.io; public abstract class InputStream {}")
    }

    fun testParamNameUsesAnnotationAndFallsBackToSourceName() {
        configure(
            """
            package p;

            import com.luckyframework.reflect.Param;

            class Api {
                void save(@Param("uid") String token, String plain, @Param("") String empty) {
                }
            }
            """
        )

        val parameters = collect("save")

        assertEquals(listOf("uid", "plain", "empty"), parameters.map { it.name })
    }

    fun testArrayAndVarargKinds() {
        configure(
            """
            package p;

            class Api {
                void accept(String[] names, byte[] bytes, int[] numbers, String... more) {
                }
            }
            """
        )

        val parameters = collect("accept")

        assertEquals("java.lang.String[]", parameters[0].typeName)
        assertEquals(DebugParameterKind.LIST, parameters[0].kind)
        assertEquals("byte[]", parameters[1].typeName)
        assertEquals(DebugParameterKind.BYTES, parameters[1].kind)
        assertEquals("int[]", parameters[2].typeName)
        assertEquals(DebugParameterKind.LIST, parameters[2].kind)
        assertEquals("java.lang.String[]", parameters[3].typeName)
        assertEquals(DebugParameterKind.LIST, parameters[3].kind)
    }

    fun testEnumConstants() {
        configure(
            """
            package p;

            class Api {
                enum Color { RED, GREEN }

                void paint(Color color) {
                }
            }
            """
        )

        val parameter = collect("paint").single()

        // 嵌套枚举的擦除名是 binary name，与 launcher 的 Class#getTypeName() 对齐
        assertEquals("p.Api\$Color", parameter.typeName)
        assertEquals("Color", parameter.simpleTypeName)
        assertEquals(DebugParameterKind.ENUM, parameter.kind)
        assertEquals(listOf("RED", "GREEN"), parameter.enumConstants)
    }

    fun testGenericTypesAreErased() {
        configure(
            """
            package p;

            import java.util.List;
            import java.util.Map;

            class Api {
                <T> void generic(T value, List<String> strings, Map<String, Integer> map,
                                  List<? extends Number> numbers, T[] values) {
                }
            }
            """
        )

        val parameters = collect("generic")

        assertEquals("java.lang.Object", parameters[0].typeName)
        assertEquals(DebugParameterKind.OBJECT, parameters[0].kind)
        assertEquals("java.util.List", parameters[1].typeName)
        assertEquals(DebugParameterKind.LIST, parameters[1].kind)
        // launcher 只能用擦除名，但代码骨架需要保留泛型实参
        assertEquals("java.util.List<java.lang.String>", parameters[1].genericTypeName)
        assertEquals("java.util.Map", parameters[2].typeName)
        assertEquals(DebugParameterKind.MAP, parameters[2].kind)
        assertEquals("java.util.List", parameters[3].typeName)
        assertEquals(DebugParameterKind.LIST, parameters[3].kind)
        assertEquals("java.util.List<? extends java.lang.Number>", parameters[3].genericTypeName)
        assertEquals("java.lang.Object[]", parameters[4].typeName)
        assertEquals(DebugParameterKind.LIST, parameters[4].kind)
        // 类型变量无法出现在骨架里，仍按擦除结果处理
        assertEquals("java.lang.Object[]", parameters[4].genericTypeName)
    }

    fun testTargetFactoryBuildsFromCollectedParameters() {
        configure(
            """
            package p;

            import com.luckyframework.reflect.Param;

            class Api {
                void save(@Param("uid") String token) {
                }
            }
            """
        )

        val method = PsiTreeUtil.findChildrenOfType(myFixture.file, PsiMethod::class.java)
            .first { it.name == "save" }
        val module = ModuleManager.getInstance(project).modules.first()
        val target = DebugTargetFactory.of(module, method)
            ?: error("DebugTargetFactory returned null")

        assertEquals("p.Api", target.className)
        assertEquals("save", target.methodName)
        assertEquals("save(java.lang.String)", target.signature)
        assertEquals(listOf("uid"), target.parameters.map { it.name })
    }

    fun testObjectParameterExpandsFieldsAndDescriptions() {
        configure(
            """
            package p;

            import java.util.List;

            /** 天气请求。 */
            class Request {
                /** 城市名。 */
                private String city;
                private Location location;
                private List<Day> days;
                private static int shared;
            }

            class Location {
                /** 纬度。 */
                private double lat;
            }

            class Day {
                private String date;
            }

            class Api {
                /**
                 * 查询天气。
                 *
                 * @param request 请求体
                 */
                void weather(Request request) {
                }
            }
            """
        )

        val parameter = collect("weather").single()

        assertEquals(DebugParameterKind.OBJECT, parameter.kind)
        assertEquals("请求体", parameter.description)
        // 静态字段不参与反序列化，不进入表单与 JSON 骨架
        assertEquals(listOf("city", "location", "days"), parameter.fields.map { it.name })
        assertEquals("城市名。", parameter.fields[0].description)
        assertEquals(listOf("lat"), parameter.fields[1].fields.map { it.name })
        assertEquals("纬度。", parameter.fields[1].fields.single().description)
        assertEquals(DebugParameterKind.LIST, parameter.fields[2].kind)
        assertEquals(listOf("date"), parameter.fields[2].element?.fields?.map { it.name })
    }

    fun testReturnTypeCollectsInheritedFieldDescriptions() {
        configure(
            """
            package p;

            import java.util.List;

            class Page {
                /** 每页记录数。 */
                private long pageSize;
                /** 总记录数。 */
                private long totalCount;
                /** 分页策略，不参与 JSON。 */
                private transient Object strategy;
            }

            class PageResult<T> extends Page {
                /** 当前页数据记录。 */
                private List<T> records;
            }

            class Api {
                PageResult<String> query() {
                    return null;
                }
            }
            """
        )

        val method = PsiTreeUtil.findChildrenOfType(myFixture.file, PsiMethod::class.java)
            .first { it.name == "query" }
        val returnType = collector.collectReturnType(method)
            ?: error("collectReturnType returned null")

        assertEquals(DebugParameterKind.OBJECT, returnType.kind)
        // allFields 必须覆盖父类字段，否则 PageResult 的分页字段没有说明；本类字段排在父类前
        assertEquals(
            listOf("records", "pageSize", "totalCount", "strategy"),
            returnType.fields.map { it.name }
        )
        assertEquals("当前页数据记录。", returnType.fields[0].description)
        assertEquals("每页记录数。", returnType.fields[1].description)
        assertEquals("总记录数。", returnType.fields[2].description)
        val comments = DebugJsonDocumentation.fieldCommentsOf(returnType)
        assertEquals("每页记录数。", comments["pageSize"])
        assertEquals("总记录数。", comments["totalCount"])
        assertEquals("当前页数据记录。", comments["records"])
    }

    fun testGenericReturnTypeResolvesElementFieldDescriptions() {
        configure(
            """
            package p;

            import java.util.List;

            class PageResult<T> {
                /** 当前页数据记录。 */
                private List<T> records;
            }

            class Item {
                /** 分布标签。 */
                private String label;
                /** 样本量。 */
                private long count;
            }

            class Api {
                PageResult<Item> query() {
                    return null;
                }
            }
            """
        )

        val method = PsiTreeUtil.findChildrenOfType(myFixture.file, PsiMethod::class.java)
            .first { it.name == "query" }
        val returnType = collector.collectReturnType(method)
            ?: error("collectReturnType returned null")

        val records = returnType.fields.first { it.name == "records" }
        assertEquals(DebugParameterKind.LIST, records.kind)
        // PageResult<T> 的 T 必须映射到 Item，才能继续展开元素字段
        assertEquals("p.Item", records.element?.typeName)
        assertEquals(listOf("label", "count"), records.element?.fields?.map { it.name })
        val comments = DebugJsonDocumentation.fieldCommentsOf(returnType)
        assertEquals("当前页数据记录。", comments["records"])
        assertEquals("分布标签。", comments["records.label"])
        assertEquals("样本量。", comments["records.count"])
    }

    fun testStreamParameterUsesBase64Payload() {
        configure(
            """
            package p;

            import java.io.InputStream;

            class Api {
                void read(InputStream stream) {
                }
            }
            """
        )

        val parameter = collect("read").single()

        assertEquals(DebugParameterKind.BYTES, parameter.kind)
        assertNull(parameter.unsupportedReason)
    }

    fun testReturnTypeIncludesGetterOnlyProperties() {
        configure(
            """
            package p;

            class Page {
                /** 每页记录数。 */
                private long pageSize;

                /** 获取起始偏移量。 */
                public long getOffset() {
                    return 0;
                }

                /** 是否第一页。 */
                public boolean isFirst() {
                    return true;
                }

                /** 与字段同名的 getter 不重复。 */
                public long getPageSize() {
                    return pageSize;
                }

                /** has 前缀不是 JavaBeans 属性。 */
                public boolean hasNext() {
                    return false;
                }
            }

            class Api {
                Page query() {
                    return null;
                }
            }
            """
        )

        val returnType = collectReturnType("query")

        // 字段在前，没有同名字段的 getXxx/isXxx 计算属性在后
        assertEquals(listOf("pageSize", "offset", "first"), returnType.fields.map { it.name })
        assertEquals(DebugParameterKind.LONG, returnType.fields[1].kind)
        assertEquals(DebugParameterKind.BOOLEAN, returnType.fields[2].kind)
        val comments = DebugJsonDocumentation.fieldCommentsOf(returnType)
        assertEquals("获取起始偏移量。", comments["offset"])
        assertEquals("是否第一页。", comments["first"])
    }

    fun testParameterObjectExcludesGetterOnlyProperties() {
        configure(
            """
            package p;

            class Page {
                /** 每页记录数。 */
                private long pageSize;

                /** 获取起始偏移量。 */
                public long getOffset() {
                    return 0;
                }
            }

            class Api {
                void query(Page page) {
                }
            }
            """
        )

        val parameter = collect("query").single()

        // 参数表单不能出现 getter 计算属性，否则用户会填一个不可反序列化的键
        assertEquals(listOf("pageSize"), parameter.fields.map { it.name })
    }

    fun testInterfaceParameterUsesCodeArgument() {
        configure(
            """
            package p;

            interface EventListener {
                void onEvent(String data);
            }

            class Api {
                void chatStream(Object body, EventListener listener) {
                }
            }
            """
        )

        val parameters = collect("chatStream")

        // 接口无法由 Jackson 反序列化，方法参数标记为 Java 代码参数
        assertEquals(DebugParameterKind.CODE, parameters[1].kind)
        assertEquals("p.EventListener", parameters[1].typeName)
        assertTrue(parameters[1].fields.isEmpty())
    }

    fun testCodeArgumentKeepsGenericTypeForSkeleton() {
        configure(
            """
            package p;

            interface ResultHandler<T> {
                void handle(T result);
            }

            class Response {
            }

            class Api {
                void handler(ResultHandler<Response> handler) {
                }
            }
            """
        )

        val parameter = collect("handler").single()

        // 擦除名用于 launcher 定位重载，泛型名用于 Label 模式的 Java 骨架
        assertEquals(DebugParameterKind.CODE, parameter.kind)
        assertEquals("p.ResultHandler", parameter.typeName)
        assertEquals("p.ResultHandler<p.Response>", parameter.genericTypeName)
    }

    fun testGenericCodeSkeletonVariants() {
        configure(
            """
            package p;

            import java.util.List;

            interface Handler<T> {
                void handle(T value);
            }

            class Response {
            }

            class Result<T> {
                private T data;
            }

            class Api {
                void nested(Handler<Result<Response>> handler) {
                }

                void wildcards(Handler<? extends Response> extendsHandler,
                               Handler<? super Response> superHandler,
                               Handler<?> anyHandler) {
                }

                void arrays(Handler<Response[]> objectArray, Handler<String[]> stringArray,
                            Handler<List<Response>[]> nestedArray) {
                }
            }
            """
        )

        // 嵌套泛型：每一层类型都要 import，签名保留完整嵌套结构
        val nested = collect("nested").single()
        assertEquals("p.Handler", nested.typeName)
        assertEquals("p.Handler<p.Result<p.Response>>", nested.genericTypeName)
        val nestedSource = DebugCodeArguments.skeleton(nested)
        assertTrue(nestedSource, nestedSource.contains("import p.Handler;"))
        assertTrue(nestedSource, nestedSource.contains("import p.Response;"))
        assertTrue(nestedSource, nestedSource.contains("import p.Result;"))
        assertTrue(nestedSource, nestedSource.contains("public static Handler<Result<Response>> create()"))

        // 通配符：extends/super/无界都保留在原位，只给边界类型加 import
        val wildcards = collect("wildcards")
        assertEquals("p.Handler<? extends p.Response>", wildcards[0].genericTypeName)
        assertEquals("p.Handler<? super p.Response>", wildcards[1].genericTypeName)
        assertEquals("p.Handler<?>", wildcards[2].genericTypeName)
        val extendsSource = DebugCodeArguments.skeleton(wildcards[0])
        assertTrue(extendsSource, extendsSource.contains("import p.Response;"))
        assertTrue(extendsSource, extendsSource.contains("public static Handler<? extends Response> create()"))
        val superSource = DebugCodeArguments.skeleton(wildcards[1])
        assertTrue(superSource, superSource.contains("public static Handler<? super Response> create()"))
        val anySource = DebugCodeArguments.skeleton(wildcards[2])
        assertFalse(anySource, anySource.contains("import p.Response;"))
        assertTrue(anySource, anySource.contains("public static Handler<?> create()"))

        // 数组类型实参：保留 []，java.lang 组件不生成 import
        val arrays = collect("arrays")
        assertEquals("p.Handler<p.Response[]>", arrays[0].genericTypeName)
        assertEquals("p.Handler<java.lang.String[]>", arrays[1].genericTypeName)
        assertEquals("p.Handler<java.util.List<p.Response>[]>", arrays[2].genericTypeName)
        val objectArraySource = DebugCodeArguments.skeleton(arrays[0])
        assertTrue(objectArraySource, objectArraySource.contains("import p.Response;"))
        assertTrue(objectArraySource, objectArraySource.contains("public static Handler<Response[]> create()"))
        val stringArraySource = DebugCodeArguments.skeleton(arrays[1])
        assertFalse(stringArraySource, stringArraySource.contains("import java.lang.String;"))
        assertTrue(stringArraySource, stringArraySource.contains("public static Handler<String[]> create()"))
        // 参数化类型的数组：[] 必须留在泛型实参末尾，不能被当成 <> 的闭合符
        val nestedArraySource = DebugCodeArguments.skeleton(arrays[2])
        assertTrue(nestedArraySource, nestedArraySource.contains("import java.util.List;"))
        assertTrue(nestedArraySource, nestedArraySource.contains("public static Handler<List<Response>[]> create()"))
        assertFalse(nestedArraySource, nestedArraySource.contains(">[;"))
    }

    fun testTargetErasesGenericCodeArgumentsForLauncherLookup() {
        configure(
            """
            package p;

            interface ResultHandler<T> {
                void handle(T result);
            }

            class Response {
            }

            class Api {
                void handler(ResultHandler<Response> handler, Response[] raw, String[] names) {
                }
            }
            """
        )

        val method = PsiTreeUtil.findChildrenOfType(myFixture.file, PsiMethod::class.java)
            .first { it.name == "handler" }
        val module = ModuleManager.getInstance(project).modules.first()
        val target = DebugTargetFactory.of(module, method)
            ?: error("DebugTargetFactory returned null")

        // launcher 用 Class#getTypeName() 对比：泛型必须擦除，数组保留 []
        assertEquals(
            listOf("p.ResultHandler", "p.Response[]", "java.lang.String[]"),
            target.parameterTypes
        )
        assertEquals("handler(p.ResultHandler, p.Response[], java.lang.String[])", target.signature)
    }

    fun testNestedClassParametersUseBinaryNameForLauncherLookup() {
        configure(
            """
            package p;

            class Api {
                interface Outer {
                    interface InnerHandler {
                        void handle(String data);
                    }
                }

                static class NestedItem {
                    private String name;
                }

                void handler(Outer.InnerHandler handler, NestedItem[] items) {
                }
            }
            """
        )

        val method = PsiTreeUtil.findChildrenOfType(myFixture.file, PsiMethod::class.java)
            .first { it.name == "handler" }
        val module = ModuleManager.getInstance(project).modules.first()
        val target = DebugTargetFactory.of(module, method)
            ?: error("DebugTargetFactory returned null")

        val handler = target.parameters[0]
        // launcher 用 Class#getTypeName() 比对，嵌套类在运行期是 $ 连接的 binary name
        assertEquals("p.Api\$Outer\$InnerHandler", handler.typeName)
        assertEquals("InnerHandler", handler.simpleTypeName)
        assertEquals(DebugParameterKind.CODE, handler.kind)
        // 源码骨架用规范名，import 只接受 p.Outer.Inner 这种写法
        assertEquals("p.Api.Outer.InnerHandler", handler.genericTypeName)
        val source = DebugCodeArguments.skeleton(handler)
        assertTrue(source, source.contains("import p.Api.Outer.InnerHandler;"))
        assertTrue(source, source.contains("public static InnerHandler create() throws Throwable"))

        // 嵌套类数组同样用 binary name，getTypeName() 的数组形式是 `类型名[]`
        assertEquals("p.Api\$NestedItem[]", target.parameters[1].typeName)
        assertEquals(
            listOf("p.Api\$Outer\$InnerHandler", "p.Api\$NestedItem[]"),
            target.parameterTypes
        )
        assertEquals(
            "handler(p.Api\$Outer\$InnerHandler, p.Api\$NestedItem[])",
            target.signature
        )
    }

    fun testAbstractClassParameterUsesCodeArgument() {
        configure(
            """
            package p;

            abstract class BaseListener {
                abstract void onEvent(String data);
            }

            class Api {
                void listen(BaseListener listener) {
                }
            }
            """
        )

        assertEquals(DebugParameterKind.CODE, collect("listen").single().kind)
    }

    fun testConcreteClassWithoutJacksonCreatorFallsBackToJavaCode() {
        configure(
            """
            package p;

            class Page {
                private final Integer pageNum;
                private final Integer pageSize;

                private Page(Integer pageNum, Integer pageSize) {
                    this.pageNum = pageNum;
                    this.pageSize = pageSize;
                }

                public static Page of(Integer pageNum, Integer pageSize) {
                    return new Page(pageNum, pageSize);
                }
            }

            class Api {
                void query(Page page) {
                }
            }
            """
        )

        val parameter = collect("query").single()

        // 只有带参构造与普通静态工厂，没有 @JsonCreator：Jackson 无法反序列化
        assertEquals(DebugParameterKind.OBJECT, parameter.kind)
        assertFalse(parameter.jsonCreatable)
        assertEquals(DebugLabelMode.JAVA, parameter.defaultLabelMode)
        // 字段仍保留，Form/Label 的 JSON 模板可以继续展示结构
        assertEquals(listOf("pageNum", "pageSize"), parameter.fields.map { it.name })
    }

    fun testJacksonCreationEntryPointsKeepJsonMode() {
        configure(
            """
            package p;

            import com.fasterxml.jackson.annotation.JsonCreator;

            class Implicit {
                private String city;
            }

            class PrivateNoArg {
                private PrivateNoArg() {
                }
            }

            class Factory {
                private Factory(String city) {
                }

                @JsonCreator
                public static Factory of(String city) {
                    return new Factory(city);
                }
            }

            record Recorded(int pageNum) {
            }

            class Api {
                void query(Implicit implicit, PrivateNoArg privateNoArg,
                           Factory factory, Recorded recorded) {
                }
            }
            """
        )

        val parameters = collect("query")

        // 隐式无参构造、私有或无参构造、@JsonCreator 与 record 都有 Jackson 创建入口
        assertTrue(parameters[0].jsonCreatable)
        assertTrue(parameters[1].jsonCreatable)
        assertTrue(parameters[2].jsonCreatable)
        assertTrue(parameters[3].jsonCreatable)
        assertEquals(DebugLabelMode.JSON, parameters[0].defaultLabelMode)
        assertEquals(DebugLabelMode.JSON, parameters[2].defaultLabelMode)
    }

    fun testNestedNonCreatableTypesPropagateToOuterParameter() {
        configure(
            """
            package p;

            import java.util.List;
            import java.util.Map;

            class Page {
                private Page(Integer pageNum) {
                }
            }

            class Request {
                private Page page;
            }

            class Outer {
                class Inner {
                }
            }

            class Api {
                void query(Request request, List<Page> pages, Map<String, Page> pageMap,
                           Outer.Inner inner) {
                }
            }
            """
        )

        val parameters = collect("query")

        // 上层对象、列表、Map 与内部类都要递归检查，否则运行期才会抛出反序列化异常
        assertFalse(parameters[0].jsonCreatable)
        assertFalse(parameters[1].jsonCreatable)
        assertFalse(parameters[2].jsonCreatable)
        assertFalse(parameters[3].jsonCreatable)
        assertEquals(DebugLabelMode.JAVA, parameters[0].defaultLabelMode)
    }

    fun testJacksonPolymorphicAndCustomDeserializerFieldsKeepJsonMode() {
        configure(
            """
            package p;

            import com.fasterxml.jackson.annotation.JsonTypeInfo;
            import com.fasterxml.jackson.databind.annotation.JsonDeserialize;

            @JsonTypeInfo(use = JsonTypeInfo.Id.CLASS)
            interface Event {
            }

            @JsonDeserialize(using = MoneyDeserializer.class)
            class Money {
                private Money(int cents) {
                }
            }

            class Request {
                private Event event;
                private Money money;
            }

            class Api {
                void send(Request request) {
                }
            }
            """
        )

        val parameter = collect("send").single()

        // 多态接口由 @JsonTypeInfo 按类型标识构造子类，
        // @JsonDeserialize(using=...) 把实例化交给自定义反序列化器
        assertTrue(parameter.jsonCreatable)
        assertTrue(parameter.fields.all { it.jsonCreatable })
    }

    fun testJsonCapableInterfacesStayJsonArguments() {
        configure(
            """
            package p;

            import java.lang.CharSequence;
            import java.lang.Number;
            import java.util.List;

            class Api {
                void accept(CharSequence text, Number number, List<String> ids) {
                }
            }
            """
        )

        val parameters = collect("accept")

        // CharSequence/Number 能由文本或 Jackson 转换，不应当成代码参数；List 仍按列表处理
        assertEquals(DebugParameterKind.OBJECT, parameters[0].kind)
        assertEquals(DebugParameterKind.OBJECT, parameters[1].kind)
        assertEquals(DebugParameterKind.LIST, parameters[2].kind)
    }

    fun testInterfaceReturnTypeStaysJsonObject() {
        configure(
            """
            package p;

            interface Result {
            }

            class Api {
                Result query() {
                    return null;
                }
            }
            """
        )

        // 返回值不参与传参，接口不能被标成 CODE，否则 Result 页会误引导到 Label
        assertEquals(DebugParameterKind.OBJECT, collectReturnType("query").kind)
    }

    fun testInterfaceFieldStaysJsonObject() {
        configure(
            """
            package p;

            interface Listener {
            }

            class Request {
                private Listener listener;
            }

            class Api {
                void send(Request request) {
                }
            }
            """
        )

        val parameter = collect("send").single()

        assertEquals(DebugParameterKind.OBJECT, parameter.kind)
        // 字段由 JSON 组装，不提供 Java 代码入口
        assertEquals(DebugParameterKind.OBJECT, parameter.fields.single().kind)
    }

    fun testLabelModesDefaultByParameterType() {
        configure(
            """
            package p;

            import java.math.BigDecimal;
            import java.util.List;
            import java.util.Map;

            interface Listener {
            }

            abstract class BaseHandler {
            }

            class Api {
                void send(int count, Integer boxed, boolean flag, Boolean boxedFlag,
                          BigDecimal amount, String token, List<String> ids, Map<String, String> map,
                          Listener listener, BaseHandler handler) {
                }
            }
            """
        )

        val parameters = collect("send")

        // 基本类型直接输入字面量；包装类与复杂类型给出 JSON 值；接口/抽象类写 Java 代码
        assertEquals(DebugLabelMode.SIMPLE, parameters[0].defaultLabelMode)
        assertEquals(DebugLabelMode.JSON, parameters[1].defaultLabelMode)
        assertEquals(DebugLabelMode.SIMPLE, parameters[2].defaultLabelMode)
        assertEquals(DebugLabelMode.JSON, parameters[3].defaultLabelMode)
        assertEquals(DebugLabelMode.JSON, parameters[4].defaultLabelMode)
        assertEquals(DebugLabelMode.SIMPLE, parameters[5].defaultLabelMode)
        assertEquals(DebugLabelMode.JSON, parameters[6].defaultLabelMode)
        assertEquals(DebugLabelMode.JSON, parameters[7].defaultLabelMode)
        assertEquals(DebugLabelMode.JAVA, parameters[8].defaultLabelMode)
        assertEquals(DebugLabelMode.JAVA, parameters[9].defaultLabelMode)
    }

    fun testValidationRulesAreCollectedFromParametersAndFields() {
        myFixture.addFileToProject(
            "jakarta/validation/constraints/NotBlank.java",
            "package jakarta.validation.constraints; public @interface NotBlank {}"
        )
        myFixture.addFileToProject(
            "jakarta/validation/constraints/NotNull.java",
            "package jakarta.validation.constraints; public @interface NotNull {}"
        )
        myFixture.addFileToProject(
            "jakarta/validation/constraints/Size.java",
            "package jakarta.validation.constraints; public @interface Size { int min() default 0; int max() default 0; }"
        )
        myFixture.addFileToProject(
            "jakarta/validation/constraints/Pattern.java",
            "package jakarta.validation.constraints; public @interface Pattern { String regexp(); }"
        )
        myFixture.addFileToProject(
            "jakarta/validation/constraints/Min.java",
            "package jakarta.validation.constraints; public @interface Min { long value(); }"
        )
        configure(
            """
            package p;

            import jakarta.validation.constraints.*;

            class Api {
                static class User {
                    @NotNull
                    @Size(min = 2, max = 8)
                    String name;

                    @Min(1)
                    int age;
                }

                void save(@NotBlank @Pattern(regexp = "\\d+") String code, User user) {
                }
            }
            """
        )

        val parameters = collect("save")
        val code = parameters[0]
        assertEquals(
            listOf(DebugValidationKind.NOT_BLANK, DebugValidationKind.PATTERN),
            code.validationRules.map { it.kind }
        )
        assertEquals("\\d+", code.validationRules.last().attributes["regexp"])

        val user = parameters[1]
        val name = user.fields.first { it.name == "name" }
        assertEquals(
            listOf(DebugValidationKind.NOT_NULL, DebugValidationKind.SIZE),
            name.validationRules.map { it.kind }
        )
        assertEquals("2", name.validationRules.last().attributes["min"])
        assertEquals("8", name.validationRules.last().attributes["max"])
        val age = user.fields.first { it.name == "age" }
        assertEquals(DebugValidationKind.MIN, age.validationRules.single().kind)
        assertEquals("1", age.validationRules.single().attributes["value"])
    }

    private fun configure(text: String) {
        myFixture.configureByText("Api.java", text.trimIndent())
    }

    private fun collect(methodName: String): List<DebugParameter> {
        val method = PsiTreeUtil.findChildrenOfType(myFixture.file, PsiMethod::class.java)
            .first { it.name == methodName }
        return collector.collect(method)
    }

    private fun collectReturnType(methodName: String): DebugParameter {
        val method = PsiTreeUtil.findChildrenOfType(myFixture.file, PsiMethod::class.java)
            .first { it.name == methodName }
        return collector.collectReturnType(method)
            ?: error("collectReturnType returned null")
    }
}
