package com.luckyframework.idea.async

/**
 * 异步执行相关注解的源码桩。
 *
 * 与真实声明保持一致的关键点：
 *
 * - `@AsyncExecutor#value` 与 `executor` 互为别名；
 * - `@Async` 是 `@AsyncExecutor` 的组合注解，四个属性通过 `@AliasFor` 映射；
 * - `@Async#enable` 只控制 void 方法是否异步化；
 * - `Model.USE_COMMON` 表示使用全局异步模型。
 *
 * 测试不引入框架 jar，避免插件测试工程依赖完整框架。
 */
object AsyncRuntimeStubs {

    const val ASYNC_EXECUTOR_PATH =
        "com/luckyframework/httpclient/proxy/annotations/AsyncExecutor.java"

    const val ASYNC_PATH =
        "com/luckyframework/httpclient/proxy/annotations/Async.java"

    const val MODEL_PATH =
        "com/luckyframework/httpclient/proxy/async/Model.java"

    const val ASYNC_TASK_EXECUTOR_PATH =
        "com/luckyframework/httpclient/proxy/async/AsyncTaskExecutor.java"

    val STUBS: Map<String, String> = mapOf(
        ASYNC_EXECUTOR_PATH to """
package com.luckyframework.httpclient.proxy.annotations;

import com.luckyframework.httpclient.proxy.async.Model;
import org.springframework.core.annotation.AliasFor;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Target({ElementType.METHOD, ElementType.TYPE, ElementType.ANNOTATION_TYPE})
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Inherited
public @interface AsyncExecutor {

    @AliasFor("executor")
    String value() default "";

    @AliasFor("value")
    String executor() default "";

    String concurrency() default "";

    Model model() default Model.USE_COMMON;
}
""",
        ASYNC_PATH to """
package com.luckyframework.httpclient.proxy.annotations;

import com.luckyframework.httpclient.proxy.async.Model;
import org.springframework.core.annotation.AliasFor;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Target({ElementType.METHOD, ElementType.TYPE, ElementType.ANNOTATION_TYPE})
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Inherited
@AsyncExecutor
public @interface Async {

    @AliasFor(annotation = AsyncExecutor.class, attribute = "value")
    String value() default "";

    @AliasFor(annotation = AsyncExecutor.class, attribute = "executor")
    String executor() default "";

    @AliasFor(annotation = AsyncExecutor.class, attribute = "concurrency")
    String concurrency() default "";

    @AliasFor(annotation = AsyncExecutor.class, attribute = "model")
    Model model() default Model.USE_COMMON;

    boolean enable() default true;
}
""",
        MODEL_PATH to """
package com.luckyframework.httpclient.proxy.async;

public enum Model {
    JAVA_THREAD,
    KOTLIN_COROUTINE,
    USE_COMMON
}
""",
        ASYNC_TASK_EXECUTOR_PATH to """
package com.luckyframework.httpclient.proxy.async;

import java.util.concurrent.Executor;

public interface AsyncTaskExecutor extends Executor {
}
"""
    )
}
