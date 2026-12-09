package com.luckyframework.debug;

import java.lang.annotation.Annotation;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/**
 * 用 Spring 容器创建调试源码类。
 *
 * 用户代码在容器启动后编译、由内存 ClassLoader 加载，不在组件扫描范围内；
 * 类上的 @Component 只作为开关：launcher 通过 AutowireCapableBeanFactory
 * 创建实例，让 @Autowired/@Value 等注解按普通 bean 生效。
 *
 * Spring 类型全部按名称反射访问，launcher 的编译期不依赖 Spring，
 * 同一份 launcher 可运行在 Boot 2.7 与 3.x 上。
 */
final class DebugSpringBeans {

    private static final String COMPONENT_TYPE = "org.springframework.stereotype.Component";
    private static final String CONTEXT_TYPE = "org.springframework.context.ApplicationContext";
    private static final String FACTORY_TYPE =
            "org.springframework.beans.factory.config.AutowireCapableBeanFactory";

    private DebugSpringBeans() {
    }

    /** 类上是否标注了 @Component；缺少 Spring 或注解不可读时返回 false。 */
    static boolean isComponent(Class<?> type) {
        try {
            ClassLoader loader = type.getClassLoader();
            Class<?> component = Class.forName(COMPONENT_TYPE, false, loader);
            return type.isAnnotationPresent(component.asSubclass(Annotation.class));
        } catch (Throwable e) {
            return false;
        }
    }

    /**
     * 用容器创建实例并注入依赖。
     *
     * 实例不注册为容器单例，也不进入容器的销毁管理；每次执行都会新建，
     * 与调试代码「一次调用一个实例」的语义一致。
     */
    static Object createBean(Class<?> type, Object context, String errorCode) throws DebugException {
        if (context == null) {
            throw new DebugException(errorCode,
                    "Spring 容器尚未就绪，无法创建 " + type.getName(), null);
        }
        try {
            ClassLoader loader = context.getClass().getClassLoader();
            Class<?> contextType = Class.forName(CONTEXT_TYPE, false, loader);
            Object factory = contextType.getMethod("getAutowireCapableBeanFactory").invoke(context);
            Class<?> factoryType = Class.forName(FACTORY_TYPE, false, loader);
            Method createBean = factoryType.getMethod("createBean", Class.class);
            return createBean.invoke(factory, type);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            throw new DebugException(errorCode,
                    "创建 Spring Bean 失败：" + DebugJson.messageOf(cause),
                    DebugJson.stackOf(cause));
        } catch (Throwable e) {
            throw new DebugException(errorCode,
                    "创建 Spring Bean 失败：" + DebugJson.messageOf(e),
                    DebugJson.stackOf(e));
        }
    }
}
