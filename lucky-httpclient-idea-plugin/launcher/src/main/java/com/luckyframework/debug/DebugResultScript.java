package com.luckyframework.debug;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashMap;
import java.util.Map;

/**
 * 结果处理脚本执行器。
 *
 * 插件在 Script 页编辑一段 Java 源码，源码里声明一个类并提供
 * `public Object handle(&lt;返回类型&gt; result)`。类必须标注 @Component 且
 * handle() 为实例方法，由 Spring 容器创建实例并注入依赖。launcher 在方法
 * 返回后用与 Java 代码参数相同的编译器加载并执行它，脚本的返回值就是最终结果。
 *
 * 脚本在容器进程内运行，能直接访问返回对象（Future、Response、流等），
 * 结果不需要先经过 RPC。常见的 Future.get()、Optional.orElse()、
 * Flux.collectList() 等处理都由用户显式完成。
 */
final class DebugResultScript {

    private static final String METHOD_NAME = "handle";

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

    private DebugResultScript() {
    }

    /**
     * 编译并执行脚本，把方法返回值交给脚本处理。
     *
     * @param source  用户编辑的 Java 源码
     * @param result  方法调用的原始返回值
     * @param context 当前 Spring 容器，@Component 脚本由它创建实例
     * @return 脚本返回值，作为 Result 页展示的最终结果
     */
    static Object execute(String source, Object result, Object context) throws DebugException {
        Class<?> type = DebugCodeArgumentCompiler.compileUserClass(
                source, DebugProtocol.ERROR_SCRIPT_COMPILE);
        Method handle = handleOf(type, result);
        // 只支持 @Component 类：由容器创建实例，@Autowired/@Value 才会生效
        if (!DebugSpringBeans.isComponent(type)) {
            throw new DebugException(
                    DebugProtocol.ERROR_SCRIPT_COMPILE,
                    "Script 的类必须标注 @Component，launcher 会用 Spring 容器创建实例并注入依赖",
                    null
            );
        }
        Object instance = DebugSpringBeans.createBean(
                type, context, DebugProtocol.ERROR_SCRIPT_EXECUTION);
        try {
            return handle.invoke(instance, result);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            throw new DebugException(
                    DebugProtocol.ERROR_SCRIPT_EXECUTION,
                    "Script handle() 执行失败：" + DebugJson.messageOf(cause),
                    DebugJson.stackOf(cause)
            );
        } catch (Throwable e) {
            throw new DebugException(
                    DebugProtocol.ERROR_SCRIPT_EXECUTION,
                    "Script handle() 无法调用：" + DebugJson.messageOf(e),
                    DebugJson.stackOf(e)
            );
        }
    }

    /**
     * 定位脚本入口：方法名 handle、只有 result 一个参数，且必须是实例方法。
     *
     * 强类型骨架的参数通常是 Future&lt;T&gt;、Optional&lt;T&gt; 这类引用类型，
     * 按运行时对象是否可赋值挑选重载；result 为 null（void 方法）时退回
     * 第一个同名单参数实例方法，由反射调用给出准确错误。
     */
    private static Method handleOf(Class<?> type, Object result) throws DebugException {
        Method fallback = null;
        for (Method method : type.getMethods()) {
            if (!METHOD_NAME.equals(method.getName())
                    || Modifier.isStatic(method.getModifiers())
                    || method.getParameterCount() != 1) {
                continue;
            }
            if (fallback == null) {
                fallback = method;
            }
            if (result == null || accepts(method.getParameterTypes()[0], result)) {
                method.setAccessible(true);
                return method;
            }
        }
        if (fallback != null) {
            fallback.setAccessible(true);
            return fallback;
        }
        throw new DebugException(
                DebugProtocol.ERROR_SCRIPT_COMPILE,
                "Script 必须提供 public Object handle(<返回值类型> result) 实例方法，"
                        + "并给类标注 @Component",
                null
        );
    }

    private static boolean accepts(Class<?> parameter, Object value) {
        if (parameter.isInstance(value)) {
            return true;
        }
        Class<?> wrapper = WRAPPERS.get(parameter);
        return wrapper != null && wrapper.isInstance(value);
    }
}
