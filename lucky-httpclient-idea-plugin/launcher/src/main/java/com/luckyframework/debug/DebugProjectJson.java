package com.luckyframework.debug;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.lang.reflect.Method;
import java.util.WeakHashMap;

/**
 * 复用项目自己的 JSON 框架序列化调试结果。
 *
 * launcher 内置的 {@link DebugJson#MAPPER} 是裸实例，不带项目注册的模块与
 * 序列化定制（例如 java.time 需要 jsr310 模块，缺失时含 Instant 字段的返回值
 * 会整体降级成 text）。这里按优先级解析目标容器里的真实序列化器：
 * <ol>
 *     <li>Spring 中的 {@code ObjectMapper} Bean：{@code getBean(Class)} 自动
 *         命中 @Primary，多个且无 Primary 视为不可用，进入下一级；</li>
 *     <li>Spring 中的 {@code Gson} Bean；</li>
 *     <li>{@code com.alibaba.fastjson2.JSON} / {@code com.alibaba.fastjson.JSON}
 *         静态入口（fastjson 系不注册 Bean，按 classpath 类探测）。</li>
 * </ol>
 * 全部查找走反射，launcher 不新增 Gson/fastjson 编译依赖。解析结果按容器
 * 实例缓存（WeakHashMap），热更新重启容器后旧 context 被回收、自动重解析。
 */
final class DebugProjectJson {

    private static final WeakHashMap<Object, Strategy> CACHE = new WeakHashMap<Object, Strategy>();

    /** 按项目 JSON 框架序列化结果；context 为 null 或项目没有可用序列化器时返回 null。 */
    static String serialize(Object applicationContext, Object value) throws Exception {
        Strategy strategy = strategyOf(applicationContext);
        return strategy == null ? null : strategy.toJson(value);
    }

    /** 项目的 ObjectMapper Bean；项目不用 Jackson（Gson/fastjson/无 Bean）时返回 null。 */
    static ObjectMapper jacksonOf(Object applicationContext) {
        Strategy strategy = strategyOf(applicationContext);
        return strategy == null ? null : strategy.jackson;
    }

    private static Strategy strategyOf(Object applicationContext) {
        if (applicationContext == null) {
            return null;
        }
        synchronized (CACHE) {
            Strategy cached = CACHE.get(applicationContext);
            if (cached == null) {
                cached = resolve(applicationContext);
                CACHE.put(applicationContext, cached);
            }
            return cached.isEmpty() ? null : cached;
        }
    }

    private static Strategy resolve(Object context) {
        ClassLoader loader = context.getClass().getClassLoader();
        Object jacksonBean = beanOf(context, loader, "com.fasterxml.jackson.databind.ObjectMapper");
        Object gsonBean = beanOf(context, loader, "com.google.gson.Gson");
        Method fastjson2 = staticToJson(loader, "com.alibaba.fastjson2.JSON");
        Method fastjson = staticToJson(loader, "com.alibaba.fastjson.JSON");
        return new Strategy(
                jacksonBean instanceof ObjectMapper ? (ObjectMapper) jacksonBean : null,
                gsonBean,
                fastjson2,
                fastjson);
    }

    /** 按类型取容器 Bean；类不在 classpath、Bean 不存在或多个 Bean 无 Primary 都统一视为不可用。 */
    private static Object beanOf(Object context, ClassLoader loader, String className) {
        try {
            Class<?> type = Class.forName(className, false, loader);
            Class<?> contextType = Class.forName(DebugProtocol.CONTEXT_TYPE, false, loader);
            Method getBean = contextType.getMethod("getBean", Class.class);
            return getBean.invoke(context, type);
        } catch (Throwable ignored) {
            // ClassNotFoundException / NoSuchBeanDefinition / NoUniqueBeanDefinition /
            // 反射调用失败，都只说明这一级不可用，继续下一级
            return null;
        }
    }

    private static Method staticToJson(ClassLoader loader, String className) {
        try {
            Class<?> type = Class.forName(className, false, loader);
            return type.getMethod("toJSONString", Object.class);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 一个容器解析出的序列化器组合；调用优先级与 {@link #resolve} 的解析顺序一致。 */
    private static final class Strategy {
        private final ObjectMapper jackson;
        private final Object gson;
        private final Method gsonToJson;
        private final Method fastjson2ToJson;
        private final Method fastjsonToJson;

        private Strategy(ObjectMapper jackson, Object gson, Method fastjson2, Method fastjson) {
            this.jackson = jackson;
            this.gson = gson;
            this.gsonToJson = methodOf(gson == null ? null : gson.getClass(), "toJson", Object.class);
            this.fastjson2ToJson = fastjson2;
            this.fastjsonToJson = fastjson;
        }

        boolean isEmpty() {
            return jackson == null && gsonToJson == null
                    && fastjson2ToJson == null && fastjsonToJson == null;
        }

        String toJson(Object value) throws Exception {
            if (jackson != null) {
                return jackson.writeValueAsString(value);
            }
            if (gsonToJson != null) {
                return (String) gsonToJson.invoke(gson, value);
            }
            if (fastjson2ToJson != null) {
                return (String) fastjson2ToJson.invoke(null, value);
            }
            return (String) fastjsonToJson.invoke(null, value);
        }

        private static Method methodOf(Class<?> type, String name, Class<?>... params) {
            if (type == null) {
                return null;
            }
            try {
                return type.getMethod(name, params);
            } catch (NoSuchMethodException e) {
                return null;
            }
        }
    }

    private DebugProjectJson() {
    }
}
