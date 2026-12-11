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
 * invoke 请求的执行器：定位接口方法、取代理对象、绑定参数、编码结果。
 *
 * 代理对象来自容器中的 __luckyHttpClientProxyFactory__，
 * 与 starter 内部注入使用的入口完全一致。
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
    private final DebugResultEncoder encoder = new DebugResultEncoder();

    DebugInvoker(DebugContainer container) {
        this.container = container;
        this.binder = new DebugArgumentBinder(container);
    }

    DebugResultEncoder.EncodedResult invoke(JsonNode request) throws DebugException {
        String className = DebugJson.text(request, "className", "");
        String methodName = DebugJson.text(request, "methodName", "");
        if (className.isEmpty() || methodName.isEmpty()) {
            throw new DebugException(DebugProtocol.ERROR_INTERNAL,
                    "className/methodName 不能为空", null);
        }

        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        Class<?> apiClass = loadClass(className, loader);
        Method method = findMethod(apiClass, methodName, request.path("parameterTypes"));

        Object factory = container.factory();
        Object proxy = proxyOf(factory, apiClass);
        // 继承方法的参数是父接口类型变量，先按组件类展开，避免 JSON 参数退化成 Map
        Type[] parameterTypes = DebugGenericTypes.parameterTypesOf(method, apiClass);
        Object[] arguments = binder.bind(request.path("arguments"), parameterTypes);

        // 结果处理脚本：有脚本时先执行脚本，脚本返回值才是 Result 展示的结果；
        // 没有脚本时等价于恒等脚本，launcher 不再做 Future/Optional 等自动解包。
        String scriptSource = DebugJson.text(request.path("resultScript"), "source", "");
        boolean scripted = scriptSource != null && !scriptSource.trim().isEmpty();

        try {
            Object result = method.invoke(proxy, arguments);
            if (scripted) {
                result = DebugResultScript.execute(
                        scriptSource, result, container.applicationContext());
            }
            return encoder.encode(method, result, scripted);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            throw new DebugException(DebugProtocol.ERROR_INVOCATION_TARGET,
                    DebugJson.messageOf(cause), DebugJson.stackOf(cause));
        } catch (IllegalArgumentException e) {
            throw new DebugException(DebugProtocol.ERROR_ARGUMENT_CONVERT,
                    DebugJson.messageOf(e), DebugJson.stackOf(e));
        } catch (IllegalAccessException e) {
            throw new DebugException(DebugProtocol.ERROR_INTERNAL,
                    DebugJson.messageOf(e), DebugJson.stackOf(e));
        }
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
