package com.luckyframework.idea.debug.invoke

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 骨架重置的结构合并：类声明/方法签名取模板，import 区与方法体保留用户代码。
 *
 * 纯文本级测试，不依赖平台；定位规则是「类声明后的第一个方法体」。
 */
class DebugCodeSkeletonBodyTest {

    private val template = """
        // header
        import org.springframework.stereotype.Component;

        @Component
        public class LuckyDebugArg0 {
            public EventListener create() throws Throwable {
                // TODO: return a EventListener instance
                return null;
            }
        }
    """.trimIndent()

    @Test
    fun `keeps the method body and restores the structure`() {
        val current = """
            // user comment
            import org.springframework.stereotype.Component;

            @Component
            public class Renamed {
                public Object create(String extra) {
                    System.out.println("kept");
                    return null;
                }
            }
        """.trimIndent()
        val merged = DebugCodeSkeletonBody.merge(template, current)
        assertTrue(merged, merged.contains("public class LuckyDebugArg0"))
        assertTrue(merged, merged.contains("public EventListener create() throws Throwable"))
        assertTrue(merged, merged.contains("System.out.println(\"kept\");"))
        // 用户注释与方法签名都在结构里，由模板替换；方法体原样保留
        assertFalse(merged, merged.contains("Renamed"))
        assertFalse(merged, merged.contains("// user comment"))
        assertFalse(merged, merged.contains("TODO"))
    }

    @Test
    fun `falls back to the template when the method is missing`() {
        val current = """
            import org.springframework.stereotype.Component;

            @Component
            public class LuckyDebugArg0 {
            }
        """.trimIndent()
        assertEquals(template, DebugCodeSkeletonBody.merge(template, current))
    }

    @Test
    fun `renamed entry method keeps the other members`() {
        val current = """
            import org.springframework.stereotype.Component;

            @Component
            public class LuckyDebugArg0 {
                public EventListener build() throws Throwable {
                    return helper();
                }

                private EventListener helper() {
                    return new EventListener() {
                        public void onEvent(Object event) {}
                    };
                }
            }
        """.trimIndent()
        val merged = DebugCodeSkeletonBody.merge(template, current)
        // 入口方法改名后：恢复标准入口方法，类体里原有成员一个不丢
        assertTrue(merged, merged.contains("public EventListener create() throws Throwable"))
        assertTrue(merged, merged.contains("public EventListener build() throws Throwable"))
        assertTrue(merged, merged.contains("private EventListener helper()"))
        assertTrue(merged, merged.contains("return helper();"))
        assertTrue(merged, merged.contains("public void onEvent(Object event) {}"))
    }

    @Test
    fun `deleted entry method keeps the other members`() {
        val current = """
            import org.springframework.stereotype.Component;

            @Component
            public class LuckyDebugArg0 {
                private EventListener helper() {
                    return null;
                }
            }
        """.trimIndent()
        val merged = DebugCodeSkeletonBody.merge(template, current)
        // 入口方法被删后：工具方法保留，并补回标准入口方法
        assertTrue(merged, merged.contains("public EventListener create() throws Throwable"))
        assertTrue(merged, merged.contains("private EventListener helper()"))
    }

    @Test
    fun `braces in comments and strings do not break matching`() {
        val current = """
            // a comment with } and {
            import org.springframework.stereotype.Component;

            @Component
            public class LuckyDebugArg0 {
                public EventListener create() throws Throwable {
                    String text = "} not the end {";
                    /* } block comment */
                    return new EventListener() {
                        public void onEvent(Object event) {}
                    };
                }
            }
        """.trimIndent()
        val merged = DebugCodeSkeletonBody.merge(template, current)
        assertTrue(merged, merged.contains("String text = \"} not the end {\";"))
        assertTrue(merged, merged.contains("return new EventListener() {"))
        assertTrue(merged, merged.contains("public class LuckyDebugArg0"))
        // 类体之外的注释由模板替换，不残留用户文本
        assertFalse(merged, merged.contains("// a comment with } and {"))
    }

    @Test
    fun `keeps the user import block`() {
        val current = """
            import org.springframework.stereotype.Component;
            import java.util.List;
            import static java.util.Collections.emptyList;

            @Component
            public class LuckyDebugArg0 {
                public EventListener create() throws Throwable {
                    List<String> names = emptyList();
                    return null;
                }
            }
        """.trimIndent()
        val merged = DebugCodeSkeletonBody.merge(template, current)
        // import 区原样保留：新增的 import 不会被模板还原掉
        assertTrue(merged, merged.contains("import java.util.List;"))
        assertTrue(merged, merged.contains("import static java.util.Collections.emptyList;"))
        // 结构与方法体照旧
        assertTrue(merged, merged.contains("public class LuckyDebugArg0"))
        assertTrue(merged, merged.contains("List<String> names = emptyList();"))
    }

    @Test
    fun `removed imports stay removed`() {
        val current = """
            @Component
            public class LuckyDebugArg0 {
                public EventListener create() throws Throwable {
                    return null;
                }
            }
        """.trimIndent()
        val merged = DebugCodeSkeletonBody.merge(template, current)
        // 用户删光了 import：重置不回填模板的 import
        assertFalse(merged, merged.lines().any { it.trimStart().startsWith("import ") })
        assertTrue(merged, merged.contains("public class LuckyDebugArg0"))
    }

    @Test
    fun `keeps comments inside the import block`() {
        val current = """
            // shared imports
            import org.springframework.stereotype.Component;
            // extra list types
            import java.util.List;

            @Component
            public class LuckyDebugArg0 {
                public EventListener create() throws Throwable {
                    return null;
                }
            }
        """.trimIndent()
        val merged = DebugCodeSkeletonBody.merge(template, current)
        assertTrue(merged, merged.contains("// extra list types"))
        assertTrue(merged, merged.contains("import java.util.List;"))
        // import 区之前的注释属于结构，由模板替换
        assertFalse(merged, merged.contains("// shared imports"))
    }

    @Test
    fun `keeps helper methods after the entry method`() {
        val current = """
            import org.springframework.stereotype.Component;

            @Component
            public class LuckyDebugArg0 {
                public EventListener create() throws Throwable {
                    return helper();
                }

                private EventListener helper() {
                    return new EventListener() {
                        public void onEvent(Object event) {}
                    };
                }
            }
        """.trimIndent()
        val merged = DebugCodeSkeletonBody.merge(template, current)
        // 入口方法之后的工具方法与内部方法全部保留
        assertTrue(merged, merged.contains("private EventListener helper()"))
        assertTrue(merged, merged.contains("public void onEvent(Object event) {}"))
        assertTrue(merged, merged.contains("return helper();"))
        assertTrue(merged, merged.contains("public EventListener create() throws Throwable"))
    }

    @Test
    fun `keeps fields and helper methods before the entry method`() {
        val current = """
            import org.springframework.stereotype.Component;

            @Component
            public class LuckyDebugArg0 {
                private final String prefix = "x";

                private void log(String text) {
                    System.out.println(text);
                }

                public EventListener create() throws Throwable {
                    log(prefix);
                    return null;
                }
            }
        """.trimIndent()
        val merged = DebugCodeSkeletonBody.merge(template, current)
        // 入口方法之前的字段与工具方法也不能丢
        assertTrue(merged, merged.contains("private final String prefix = \"x\";"))
        assertTrue(merged, merged.contains("private void log(String text)"))
        assertTrue(merged, merged.contains("log(prefix);"))
        // 入口方法被模板签名替换后仍然只有一个
        assertEquals(1, Regex("""\bpublic EventListener create\(\)""").findAll(merged).count())
    }

    @Test
    fun `keeps helper classes after the skeleton class`() {
        val current = """
            import org.springframework.stereotype.Component;

            @Component
            public class LuckyDebugArg0 {
                public EventListener create() throws Throwable {
                    return new HelperListener();
                }
            }

            class HelperListener implements EventListener {
                public void onEvent(Object event) {}
            }
        """.trimIndent()
        val merged = DebugCodeSkeletonBody.merge(template, current)
        // 类外的辅助类同样保留
        assertTrue(merged, merged.contains("class HelperListener implements EventListener"))
        assertTrue(merged, merged.contains("public void onEvent(Object event) {}"))
        assertTrue(merged, merged.contains("public class LuckyDebugArg0"))
    }

    @Test
    fun `entry javadoc with a semicolon line is not duplicated`() {
        // 回归：label Java 骨架的 javadoc 含一行以 ; 结尾（“...instance;”），
        // 旧逻辑在此提前停止回溯，导致注释前半被当成方法之前的成员保留，
        // 与模板自带的完整 javadoc 拼出重复块。
        val docTemplate = """
            import org.springframework.stereotype.Component;

            @Component
            public class LuckyDebugArg0 {
                /**
                 * Build the argument value handed to the target method.
                 *
                 * The launcher injects fields. Return a EventListener instance;
                 * keep the class name, @Component and this create() signature.
                 */
                public EventListener create() throws Throwable {
                    return null;
                }
            }
        """.trimIndent()
        val current = docTemplate.replace("public class LuckyDebugArg0", "public class Renamed")
        val merged = DebugCodeSkeletonBody.merge(docTemplate, current)
        // javadoc 只出现一次，且整体与原始骨架一致
        assertEquals(1, Regex("""Build the argument value handed""").findAll(merged).count())
        assertEquals(1, merged.split("*/").size - 1)
        assertEquals(docTemplate, merged)
    }

    @Test
    fun `identical body keeps the template unchanged`() {
        assertEquals(template, DebugCodeSkeletonBody.merge(template, template))
    }
}
