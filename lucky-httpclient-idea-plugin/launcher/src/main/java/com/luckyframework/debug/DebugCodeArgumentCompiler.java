package com.luckyframework.debug;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.FileObject;
import javax.tools.ForwardingJavaFileManager;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileManager;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Java 代码参数的编译器。
 *
 * 接口/抽象类无法由 Jackson 反序列化，插件在 Label 模式让用户写一段
 * Java 源码：源码里声明一个类并提供 `public <T> create()`。类必须标注
 * @Component 且 create() 为实例方法，由 Spring 容器创建实例并注入依赖；
 * 这里用 JDK 自带编译器在内存中编译，加载后调用 create() 得到方法参数。
 *
 * 编译 classpath 直接取 launcher 进程的 `java.class.path`，与容器本身
 * 使用同一套项目类和依赖；编译结果按「目标类型 + 源码」缓存，重复执行
 * 同一次调试不会反复编译。
 */
final class DebugCodeArgumentCompiler {

    /** 用户源码里的包声明；没有 package 时生成的类位于默认包。 */
    private static final Pattern PACKAGE_PATTERN =
            Pattern.compile("(?m)^\\s*package\\s+([\\w.]+)\\s*;");

    /** 优先匹配 public 类：public 类的文件名必须与类名一致。 */
    private static final Pattern PUBLIC_CLASS_PATTERN =
            Pattern.compile("(?m)^\\s*public[^\\n]*?\\bclass\\s+([A-Za-z_$][\\w$]*)");

    private static final Pattern CLASS_PATTERN =
            Pattern.compile("(?m)\\bclass\\s+([A-Za-z_$][\\w$]*)");

    /** 编译结果缓存：key 包含目标类型，避免同名源码复用到不同类型。 */
    private static final Map<String, Class<?>> CACHE = new ConcurrentHashMap<String, Class<?>>();

    private static final int MAX_MESSAGE_LENGTH = 2000;

    private DebugCodeArgumentCompiler() {
    }

    /**
     * 编译源码并返回 create() 生成的目标类型实例。
     *
     * @param source       用户编辑的 Java 源码
     * @param expectedType 方法参数的真实类型，用于校验 create() 的返回值
     * @param context      当前 Spring 容器，@Component 类由它创建实例
     */
    static Object create(String source, Class<?> expectedType, Object context) throws DebugException {
        if (source == null || source.trim().isEmpty()) {
            throw error("Java 代码参数为空");
        }
        String className = classNameOf(source, DebugProtocol.ERROR_ARGUMENT_CONVERT);
        String cacheKey = expectedType.getName() + '\u0000' + className + '\u0000' + source;
        Class<?> compiled = CACHE.get(cacheKey);
        if (compiled == null) {
            compiled = compile(className, source, DebugProtocol.ERROR_ARGUMENT_CONVERT);
            Class<?> existing = CACHE.putIfAbsent(cacheKey, compiled);
            if (existing != null) {
                compiled = existing;
            }
        }
        return instantiate(compiled, expectedType, context);
    }

    /**
     * 编译用户源码并返回加载后的类，不绑定目标参数类型。
     *
     * 结果处理脚本与参数代码共用同一套内存编译/类加载逻辑；
     * [errorCode] 决定编译失败时返回给插件的错误码。
     */
    static Class<?> compileUserClass(String source, String errorCode) throws DebugException {
        if (source == null || source.trim().isEmpty()) {
            throw error(errorCode, "Java 代码为空");
        }
        String className = classNameOf(source, errorCode);
        String cacheKey = "user-class\u0000" + className + '\u0000' + source;
        Class<?> compiled = CACHE.get(cacheKey);
        if (compiled == null) {
            compiled = compile(className, source, errorCode);
            Class<?> existing = CACHE.putIfAbsent(cacheKey, compiled);
            if (existing != null) {
                compiled = existing;
            }
        }
        return compiled;
    }

    /** 从源码解析二进制类名：包名 + 首个 public class（或普通 class）。 */
    static String classNameOf(String source, String errorCode) throws DebugException {
        String simpleName = null;
        Matcher publicMatcher = PUBLIC_CLASS_PATTERN.matcher(source);
        if (publicMatcher.find()) {
            simpleName = publicMatcher.group(1);
        }
        if (simpleName == null) {
            Matcher classMatcher = CLASS_PATTERN.matcher(source);
            if (classMatcher.find()) {
                simpleName = classMatcher.group(1);
            }
        }
        if (simpleName == null) {
            throw error(errorCode, "Java 代码里找不到 class 声明");
        }
        Matcher packageMatcher = PACKAGE_PATTERN.matcher(source);
        if (packageMatcher.find()) {
            String packageName = packageMatcher.group(1).trim();
            if (!packageName.isEmpty()) {
                return packageName + "." + simpleName;
            }
        }
        return simpleName;
    }

    /**
     * 调试源码编译参数。
     *
     * - `-proc:none`：Lombok 等注解处理器不参与调试代码编译；
     * - `-g`：生成完整调试信息（行号、源文件名、局部变量表），断点定位与
     *   调试器 Variables 视图显示局部变量名都依赖它；不指定时 javac 默认只
     *   生成行号和源文件名；
     * - `-classpath` 直接取 launcher 进程的类路径，与容器共用同一套项目类和依赖。
     */
    static List<String> compilerOptions(String classpath) {
        List<String> options = new ArrayList<String>();
        options.add("-proc:none");
        options.add("-g");
        options.add("-encoding");
        options.add("UTF-8");
        if (classpath != null && !classpath.trim().isEmpty()) {
            options.add("-classpath");
            options.add(classpath);
        }
        return options;
    }

    private static Class<?> compile(String className, String source, String errorCode) throws DebugException {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw error(errorCode, "当前 JVM 没有 Java 编译器（需要 JDK 运行容器），无法编译 Java 代码");
        }
        DiagnosticCollector<JavaFileObject> diagnostics =
                new DiagnosticCollector<JavaFileObject>();
        StandardJavaFileManager standard = compiler.getStandardFileManager(
                diagnostics, Locale.ROOT, StandardCharsets.UTF_8);
        MemoryFileManager fileManager = new MemoryFileManager(standard);
        try {
            List<String> options = compilerOptions(System.getProperty("java.class.path"));
            JavaFileObject sourceObject = new SourceFileObject(className, source);
            Boolean ok = compiler.getTask(
                    null,
                    fileManager,
                    diagnostics,
                    options,
                    null,
                    Collections.singletonList(sourceObject)
            ).call();
            if (ok == null || !ok.booleanValue()) {
                throw error(errorCode, "Java 代码编译失败：\n" + diagnosticsOf(diagnostics));
            }
            ClassLoader parent = Thread.currentThread().getContextClassLoader();
            if (parent == null) {
                parent = DebugCodeArgumentCompiler.class.getClassLoader();
            }
            MemoryClassLoader loader = new MemoryClassLoader(fileManager.classBytes(), parent);
            return Class.forName(className, true, loader);
        } catch (DebugException e) {
            throw e;
        } catch (Throwable e) {
            throw new DebugException(
                    errorCode,
                    "Java 代码编译失败：" + DebugJson.messageOf(e),
                    DebugJson.stackOf(e)
            );
        } finally {
            try {
                fileManager.close();
            } catch (Throwable ignored) {
                // 关闭文件管理器失败不影响已加载的类
            }
        }
    }

    private static Object instantiate(Class<?> generated, Class<?> expectedType, Object context)
            throws DebugException {
        Method create;
        try {
            create = generated.getMethod("create");
        } catch (NoSuchMethodException e) {
            throw error("Java 代码必须提供 public " + expectedType.getSimpleName()
                    + " create() 方法");
        }
        if (create.getParameterTypes().length != 0) {
            throw error("Java 代码的 create() 不能带参数");
        }
        // 只支持 @Component 实例方法：由容器创建实例，@Autowired/@Value 才会生效
        if (Modifier.isStatic(create.getModifiers()) || !DebugSpringBeans.isComponent(generated)) {
            throw error("Java 代码的 create() 必须是实例方法，并给类标注 @Component，"
                    + "launcher 会用 Spring 容器创建实例并注入依赖");
        }
        Object instance = DebugSpringBeans.createBean(
                generated, context, DebugProtocol.ERROR_ARGUMENT_CONVERT);
        Object value;
        try {
            value = create.invoke(instance);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            throw new DebugException(
                    DebugProtocol.ERROR_ARGUMENT_CONVERT,
                    "Java 代码参数 create() 执行失败：" + DebugJson.messageOf(cause),
                    DebugJson.stackOf(cause)
            );
        } catch (Throwable e) {
            throw new DebugException(
                    DebugProtocol.ERROR_ARGUMENT_CONVERT,
                    "Java 代码参数 create() 无法调用：" + DebugJson.messageOf(e),
                    DebugJson.stackOf(e)
            );
        }
        if (value == null) {
            throw error("Java 代码参数 create() 返回了 null");
        }
        if (!expectedType.isInstance(value)) {
            throw error("Java 代码返回值类型不匹配：期望 " + expectedType.getName()
                    + "，实际 " + value.getClass().getName());
        }
        return value;
    }

    /** 只保留编译错误，带行号；限制长度，避免超大源码撑满错误响应。 */
    private static String diagnosticsOf(DiagnosticCollector<JavaFileObject> diagnostics) {
        StringBuilder text = new StringBuilder();
        for (Diagnostic<? extends JavaFileObject> diagnostic : diagnostics.getDiagnostics()) {
            if (diagnostic.getKind() != Diagnostic.Kind.ERROR) {
                continue;
            }
            if (text.length() > 0) {
                text.append('\n');
            }
            text.append("line ").append(diagnostic.getLineNumber()).append(": ")
                    .append(diagnostic.getMessage(Locale.ROOT));
            if (text.length() > MAX_MESSAGE_LENGTH) {
                text.append("\n…");
                break;
            }
        }
        return text.length() == 0 ? "unknown error" : text.toString();
    }

    private static DebugException error(String message) {
        return error(DebugProtocol.ERROR_ARGUMENT_CONVERT, message);
    }

    private static DebugException error(String code, String message) {
        return new DebugException(code, message, null);
    }

    /** 源码对象：文件名由类名决定，满足 public class 的文件名要求。 */
    private static final class SourceFileObject extends SimpleJavaFileObject {

        private final String source;

        SourceFileObject(String className, String source) {
            super(
                    URI.create("string:///" + className.replace('.', '/') + Kind.SOURCE.extension),
                    Kind.SOURCE
            );
            this.source = source;
        }

        @Override
        public CharSequence getCharContent(boolean ignoreEncodingErrors) {
            return source;
        }
    }

    /** 输出写到内存：没有临时目录，也就不需要清理和延迟加载磁盘 class。 */
    private static final class MemoryFileManager
            extends ForwardingJavaFileManager<StandardJavaFileManager> {

        private final Map<String, ByteArrayOutputStream> outputs =
                new LinkedHashMap<String, ByteArrayOutputStream>();

        MemoryFileManager(StandardJavaFileManager fileManager) {
            super(fileManager);
        }

        @Override
        public JavaFileObject getJavaFileForOutput(
                JavaFileManager.Location location,
                final String className,
                JavaFileObject.Kind kind,
                FileObject sibling
        ) {
            final ByteArrayOutputStream output = new ByteArrayOutputStream();
            outputs.put(className, output);
            return new SimpleJavaFileObject(
                    URI.create("bytes:///" + className.replace('.', '/') + kind.extension),
                    kind
            ) {
                @Override
                public OutputStream openOutputStream() {
                    return output;
                }
            };
        }

        Map<String, byte[]> classBytes() {
            Map<String, byte[]> classes = new LinkedHashMap<String, byte[]>();
            for (Map.Entry<String, ByteArrayOutputStream> entry : outputs.entrySet()) {
                classes.put(entry.getKey(), entry.getValue().toByteArray());
            }
            return classes;
        }
    }

    /** 从内存字节加载生成的类；父加载器保证目标接口与容器使用同一个 Class。 */
    private static final class MemoryClassLoader extends ClassLoader {

        private final Map<String, byte[]> classes;

        MemoryClassLoader(Map<String, byte[]> classes, ClassLoader parent) {
            super(parent);
            this.classes = classes;
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            byte[] bytes = classes.get(name);
            if (bytes == null) {
                throw new ClassNotFoundException(name);
            }
            return defineClass(name, bytes, 0, bytes.length);
        }
    }
}
