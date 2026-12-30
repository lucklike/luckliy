package com.luckyframework.debug;

import com.fasterxml.jackson.databind.JsonNode;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * invoke 请求的执行器：定位接口方法、取执行目标、绑定参数、编码结果。
 *
 * 默认（invokeMode=proxy）目标来自容器中的 __luckyHttpClientProxyFactory__，
 * 与 starter 内部注入使用的入口完全一致；invokeMode=bean 时目标改为容器
 * 管理的真实 Spring 单例（getBean，含 AOP 代理与内部状态），方法按实例
 * 实际类定位，供普通 Bean 方法调试使用。
 */
final class DebugInvoker {

    private static final Map<Class<?>, Class<?>> WRAPPERS = new HashMap<Class<?>, Class<?>>();

    static {
        WRAPPERS.put(boolean.class, Boolean.class);
        WRAPPERS.put(byte.class, Byte.class);
        WRAPPERS.put(short.class, Short.class);
        WRAPPERS.put(int.class, Integer.class);
        WRAPPERS.put(long.class, Long.class);
        WRAPPERS.put(float.class, Float.class);
        WRAPPERS.put(double.class, Double.class);
        WRAPPERS.put(char.class, Character.class);
    }

    private final DebugContainer container;
    private final DebugArgumentBinder binder;
    private final DebugResultEncoder encoder = new DebugResultEncoder(
            DebugProtocol.bundleMaxBytes(), DebugProtocol.DEFAULT_BUNDLE_MAX_ITEMS);

    DebugInvoker(DebugContainer container) {
        this.container = container;
        this.binder = new DebugArgumentBinder(container);
    }

    /**
     * invoke 的执行结果与阶段耗时。
     *
     * elapsedMs 只给出总时间，无法说明一次调用是“方法本身慢”还是
     * “首次取工厂 bean/创建代理触发了容器初始化”或“结果编码耗时”；
     * prepareMs、executeMs 与 encodeMs 把这三段分开，随响应头回传，
     * 历史记录可以分别展示。
     */
    static final class InvocationResult {
        final DebugResultEncoder.EncodedResult encoded;
        final long prepareMs;
        final long executeMs;
        final long encodeMs;

        InvocationResult(DebugResultEncoder.EncodedResult encoded,
                         long prepareMs, long executeMs, long encodeMs) {
            this.encoded = encoded;
            this.prepareMs = prepareMs;
            this.executeMs = executeMs;
            this.encodeMs = encodeMs;
        }
    }

    InvocationResult invoke(JsonNode request) throws DebugException {
        long startNs = System.nanoTime();
        // -1 表示阶段尚未开始：准备阶段失败时只有 prepare，执行阶段失败时两者都有
        long prepareEndNs = -1L;
        long executeEndNs = -1L;
        try {
            String className = DebugJson.text(request, "className", "");
            String methodName = DebugJson.text(request, "methodName", "");
            if (className.isEmpty() || methodName.isEmpty()) {
                throw new DebugException(DebugProtocol.ERROR_INTERNAL,
                        "className/methodName 不能为空", null);
            }

            ClassLoader loader = Thread.currentThread().getContextClassLoader();
            Class<?> apiClass = loadClass(className, loader);
            String mode = DebugJson.text(request, "invokeMode", DebugProtocol.MODE_PROXY);

            Method method;
            Object target;
            if (DebugProtocol.MODE_BEAN.equals(mode)) {
                // 首次取 bean 会触发单例创建/容器初始化，属于准备阶段
                target = container.bean(DebugJson.text(request, "beanName", ""), apiClass);
                // 按实例实际类定位：JDK/CGLIB 代理上可调用的方法集合才是真相，
                // 声明类独有而代理未实现的方法直接报 METHOD_NOT_FOUND
                method = findMethod(target.getClass(), methodName, request.path("parameterTypes"));
            } else {
                method = findMethod(apiClass, methodName, request.path("parameterTypes"));
                Object factory = container.factory();
                target = proxyOf(factory, apiClass);
            }
            // 继承方法的参数是父接口类型变量，先按组件类展开，避免 JSON 参数退化成 Map
            Type[] parameterTypes = DebugGenericTypes.parameterTypesOf(method, apiClass);
            Object[] arguments = binder.bind(request.path("arguments"), parameterTypes);

            // 结果处理脚本：有脚本时先执行脚本，脚本返回值才是 Result 展示的结果；
            // 没有脚本时等价于恒等脚本，launcher 不再做 Future/Optional 等自动解包。
            String scriptSource = DebugJson.text(request.path("resultScript"), "source", "");
            boolean scripted = scriptSource != null && !scriptSource.trim().isEmpty();

            prepareEndNs = System.nanoTime();
            Object result;
            try {
                result = method.invoke(target, arguments);
            } catch (InvocationTargetException e) {
                executeEndNs = System.nanoTime();
                Throwable cause = e.getCause() == null ? e : e.getCause();
                throw new DebugException(DebugProtocol.ERROR_INVOCATION_TARGET,
                        DebugJson.messageOf(cause), DebugJson.stackOf(cause));
            } catch (IllegalArgumentException e) {
                executeEndNs = System.nanoTime();
                throw new DebugException(DebugProtocol.ERROR_ARGUMENT_CONVERT,
                        DebugJson.messageOf(e), DebugJson.stackOf(e));
            } catch (IllegalAccessException e) {
                executeEndNs = System.nanoTime();
                throw new DebugException(DebugProtocol.ERROR_INTERNAL,
                        DebugJson.messageOf(e), DebugJson.stackOf(e));
            }
            executeEndNs = System.nanoTime();
            if (scripted) {
                result = DebugResultScript.execute(
                        scriptSource, result, container.applicationContext());
                // 结果脚本属于结果处理，归入执行阶段一起展示
                executeEndNs = System.nanoTime();
            }
            long encodeStartNs = System.nanoTime();
            DebugResultEncoder.EncodedResult encoded =
                    encoder.encode(method, result, scripted, container.applicationContext());
            long encodeEndNs = System.nanoTime();
            return new InvocationResult(
                    encoded,
                    elapsedMs(startNs, prepareEndNs),
                    elapsedMs(prepareEndNs, executeEndNs),
                    elapsedMs(encodeStartNs, encodeEndNs));
        } catch (DebugException e) {
            throw e.withTiming(
                    prepareEndNs < 0L ? elapsedMs(startNs, System.nanoTime()) : elapsedMs(startNs, prepareEndNs),
                    executeEndNs < 0L ? -1L : elapsedMs(prepareEndNs, executeEndNs));
        } catch (Throwable e) {
            // 脚本或编码阶段的运行时错误：与 RPC 层原来的兜底保持同一错误码，
            // 但补上阶段耗时，失败记录同样能区分准备与执行
            throw new DebugException(DebugProtocol.ERROR_INTERNAL,
                    DebugJson.messageOf(e), DebugJson.stackOf(e))
                    .withTiming(
                            prepareEndNs < 0L ? elapsedMs(startNs, System.nanoTime()) : elapsedMs(startNs, prepareEndNs),
                            executeEndNs < 0L ? -1L : elapsedMs(prepareEndNs, executeEndNs));
        }
    }

    private static long elapsedMs(long startNs, long endNs) {
        return Math.max(0L, (endNs - startNs) / 1_000_000L);
    }

    private Class<?> loadClass(String name, ClassLoader loader) throws DebugException {
        try {
            return Class.forName(name, false, loader);
        } catch (ClassNotFoundException e) {
            throw new DebugException(DebugProtocol.ERROR_CLASS_NOT_FOUND,
                    "接口类不存在: " + name, DebugJson.stackOf(e));
        } catch (LinkageError e) {
            throw new DebugException(DebugProtocol.ERROR_CLASS_NOT_FOUND,
                    "接口类加载失败: " + name + "，" + DebugJson.messageOf(e), DebugJson.stackOf(e));
        }
    }

    /**
     * 按名称、参数个数和参数类型定位重载。
     *
     * parameterTypes 缺失时退回第一个同名同参数的 public 方法，
     * 用于方法没有重载的常见场景；存在多个重载且类型都不匹配时直接报错，
     * 避免静默调用到错误的重载（例如把实体参数当成 Lambda 构建器）。
     */
    private Method findMethod(Class<?> apiClass, String name, JsonNode types) throws DebugException {
        int expectedCount = types != null && types.isArray() ? types.size() : -1;
        List<Method> candidates = new ArrayList<Method>();
        for (Method method : apiClass.getMethods()) {
            // 协变重写会生成桥接方法（参数是擦除后的 Object），
            // 声明视角的 Object 会误命中它，参数退化成 Map 后在 bridge 内 ClassCastException
            if (method.isBridge() || method.isSynthetic()) {
                continue;
            }
            if (!method.getName().equals(name)) {
                continue;
            }
            if (expectedCount >= 0 && method.getParameterCount() != expectedCount) {
                continue;
            }
            candidates.add(method);
            if (matches(method.getParameterTypes(), types)) {
                return accessible(method);
            }
        }
        if (candidates.size() == 1) {
            return accessible(candidates.get(0));
        }
        if (candidates.isEmpty()) {
            throw new DebugException(DebugProtocol.ERROR_METHOD_NOT_FOUND,
                    "方法不存在: " + apiClass.getName() + "#" + name, null);
        }
        throw new DebugException(DebugProtocol.ERROR_METHOD_NOT_FOUND,
                "无法定位方法: " + describe(name, types) + "，候选项: " + describe(candidates), null);
    }

    private String describe(String name, JsonNode types) {
        StringBuilder text = new StringBuilder(name).append('(');
        if (types != null && types.isArray()) {
            for (int i = 0; i < types.size(); i++) {
                if (i > 0) {
                    text.append(", ");
                }
                text.append(types.get(i).asText());
            }
        }
        return text.append(')').toString();
    }

    private String describe(List<Method> methods) {
        StringBuilder text = new StringBuilder();
        for (Method method : methods) {
            if (text.length() > 0) {
                text.append("; ");
            }
            text.append(method.getName()).append('(');
            Class<?>[] parameters = method.getParameterTypes();
            for (int i = 0; i < parameters.length; i++) {
                if (i > 0) {
                    text.append(", ");
                }
                text.append(parameters[i].getTypeName());
            }
            text.append(')');
        }
        return text.toString();
    }

    /**
     * 打开方法访问权限。
     *
     * 示例项目中的接口可以是包私有的（例如 org.example.api.std.StdSecondaryFilterApi），
     * getMethods() 仍能拿到 public abstract 方法，但声明类对外不可见，
     * 直接 invoke 会抛 IllegalAccessException。这里先尝试放开访问；
     * 受限环境（模块封闭/SecurityManager）下保持原状态，由 invoke 返回原始错误。
     */
    private Method accessible(Method method) {
        try {
            method.setAccessible(true);
        } catch (Throwable ignored) {
            // 无法开放访问时保留原状态
        }
        return method;
    }

    private boolean matches(Class<?>[] actual, JsonNode types) {
        if (types == null || !types.isArray()) {
            return true;
        }
        if (actual.length != types.size()) {
            return false;
        }
        for (int i = 0; i < actual.length; i++) {
            if (!sameType(actual[i], types.get(i).asText())) {
                return false;
            }
        }
        return true;
    }

    private boolean sameType(Class<?> actual, String expected) {
        if (expected == null || expected.trim().isEmpty()) {
            return true;
        }
        if (actual.getTypeName().equals(expected) || actual.getName().equals(expected)) {
            return true;
        }
        if (actual.isPrimitive()) {
            Class<?> wrapper = WRAPPERS.get(actual);
            return wrapper != null
                    && (wrapper.getTypeName().equals(expected) || wrapper.getName().equals(expected));
        }
        return false;
    }

    private Object proxyOf(Object factory, Class<?> apiClass) throws DebugException {
        try {
            Method method = factory.getClass().getMethod("getProxyObject", Class.class);
            return accessible(method).invoke(factory, apiClass);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            throw new DebugException(DebugProtocol.ERROR_INVOCATION_TARGET,
                    "创建代理失败: " + DebugJson.messageOf(cause), DebugJson.stackOf(cause));
        } catch (Throwable e) {
            throw new DebugException(DebugProtocol.ERROR_INVOCATION_TARGET,
                    "创建代理失败: " + DebugJson.messageOf(e), DebugJson.stackOf(e));
        }
    }
}
