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

        assertEquals("p.Api.Color", parameter.typeName)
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
        assertEquals("java.util.Map", parameters[2].typeName)
        assertEquals(DebugParameterKind.MAP, parameters[2].kind)
        assertEquals("java.util.List", parameters[3].typeName)
        assertEquals(DebugParameterKind.LIST, parameters[3].kind)
        assertEquals("java.lang.Object[]", parameters[4].typeName)
        assertEquals(DebugParameterKind.LIST, parameters[4].kind)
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
