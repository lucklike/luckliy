package com.luckyframework.idea.debug.expr

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonParseException
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.module.Module
import com.luckyframework.idea.spel.evaluator.EvaluatorClassLoader
import com.luckyframework.idea.spel.evaluator.EvaluatorForbiddenException
import com.luckyframework.idea.spel.evaluator.EvaluatorLoadResult
import com.luckyframework.idea.spel.evaluator.EvaluatorUnavailableException
import com.luckyframework.idea.spel.evaluator.SpringEvaluatorEngine
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * 一次结果表达式求值的结果。
 *
 * 成功时 [json] 是紧凑 JSON 文本（同时作为下一条表达式的 `#root`）；
 * 展示时的缩进与换行由平台格式化器完成，这里只负责序列化。
 * 失败时 [error] 是面向用户的提示。两者互斥，成功判断只看 [json]。
 */
data class ResultExpressionOutcome(val json: String? = null, val error: String? = null) {

    val isSuccess: Boolean
        get() = json != null

    companion object {
        fun success(json: String): ResultExpressionOutcome = ResultExpressionOutcome(json = json)

        fun failure(message: String): ResultExpressionOutcome = ResultExpressionOutcome(error = message)
    }
}

/**
 * 结果表达式求值器：以 [rootJson] 为 `#root` 计算 [expression]。
 *
 * 抽成接口便于 UI 测试注入同步实现；默认实现反射调用模块 classpath 中的
 * `spring-expression`，不在插件里打包 Spring。
 */
fun interface ResultExpressionEvaluator {
    fun evaluate(expression: String, rootJson: String, module: Module?): ResultExpressionOutcome
}

/**
 * 默认实现：Gson 解析 JSON → 后台线程 SpEL 求值（限制时间）→ Gson 序列化为 JSON。
 *
 * `#root` 由 [SpringEvaluatorEngine] 的 root 重载设置，Map 属性访问器让
 * `#root.records`、`#this.id` 这类 JSON 字段读取可用。
 */
class SpringResultExpressionEvaluator(
    private val timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS
) : ResultExpressionEvaluator {

    override fun evaluate(
        expression: String,
        rootJson: String,
        module: Module?
    ): ResultExpressionOutcome {
        val text = expression.trim()
        if (text.isEmpty()) {
            return ResultExpressionOutcome.failure("请输入 SpEL 表达式")
        }
        val root = try {
            Gson().fromJson(rootJson, Any::class.java)
        } catch (e: JsonParseException) {
            return ResultExpressionOutcome.failure("当前结果不是合法 JSON：${messageOf(e)}")
        }
        if (module == null) {
            return ResultExpressionOutcome.failure("无法确定当前模块，无法求值")
        }
        val loader = when (
            val load = ReadAction.compute<EvaluatorLoadResult, RuntimeException> {
                EvaluatorClassLoader.fromModule(module).load()
            }
        ) {
            is EvaluatorLoadResult.Missing -> return ResultExpressionOutcome.failure(load.message)
            is EvaluatorLoadResult.Available -> load.loader
        }

        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "ResultExpressionEvaluator").apply { isDaemon = true }
        }
        val future = executor.submit<Any?> {
            SpringEvaluatorEngine(loader).evaluate(text, emptyMap(), root)
        }
        val value = try {
            future.get(timeoutMillis, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            future.cancel(true)
            return ResultExpressionOutcome.failure("求值超时（${(timeoutMillis + 999) / 1000} 秒）")
        } catch (e: ExecutionException) {
            return ResultExpressionOutcome.failure(messageOf(e.cause ?: e))
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            return ResultExpressionOutcome.failure("求值被中断")
        } finally {
            executor.shutdownNow()
        }
        return outcomeOf(value)
    }

    /**
     * 结果转 JSON；Gson 无法序列化时（Stream 的 JDK 内部字段不可反射、
     * 含 `Class` 等特殊值）退回 `toString()` 文本，保证表达式仍能出结果。
     *
     * 兜底必须覆盖所有 Throwable：异常漏到执行器线程会让回调丢失，
     * 表达式栏会一直停在禁用（busy）状态。
     */
    internal fun outcomeOf(value: Any?): ResultExpressionOutcome {
        if (value == null) {
            return ResultExpressionOutcome.success("null")
        }
        return try {
            ResultExpressionOutcome.success(toJson(value))
        } catch (e: Throwable) {
            fallbackToString(value, e)
        }
    }

    /** 退化为 `toString()`；`toString()` 也失败时才报序列化错误。 */
    private fun fallbackToString(value: Any, cause: Throwable): ResultExpressionOutcome =
        try {
            ResultExpressionOutcome.success(toJson(value.toString()))
        } catch (e: Throwable) {
            ResultExpressionOutcome.failure("结果无法序列化为 JSON：${messageOf(cause)}")
        }

    /** 结果统一按 JSON 展示：null 也序列化为 `null`，避免空白面板。 */
    private fun toJson(value: Any?): String {
        if (value == null) {
            return "null"
        }
        // 只做序列化，不自己排版：展示层用平台格式化器统一缩进与换行
        return GsonBuilder()
            .serializeNulls()
            .disableHtmlEscaping()
            .create()
            .toJson(value)
    }

    private fun messageOf(error: Throwable): String {
        findCause<EvaluatorForbiddenException>(error)?.let {
            return it.message ?: "操作被禁止"
        }
        findCause<EvaluatorUnavailableException>(error)?.let {
            return it.message ?: "无法加载 spring-expression"
        }
        var current: Throwable? = error
        var message: String? = null
        while (current != null) {
            if (current !is InvocationTargetException &&
                current !is ExecutionException &&
                !current.message.isNullOrBlank()
            ) {
                message = current.message
                break
            }
            val cause = current.cause
            current = if (cause === current) null else cause
        }
        val text = message ?: error.javaClass.simpleName
        val position = positionOf(error)
        return if (position != null && !text.contains(position.toString())) {
            "$text（位置 $position）"
        } else {
            text
        }
    }

    /** Spring 的解析异常带 `getPosition()`；缺失时沿 cause 链继续找。 */
    private fun positionOf(error: Throwable): Int? {
        var current: Throwable? = error
        while (current != null) {
            val position = runCatching {
                current.javaClass.getMethod("getPosition").invoke(current) as? Int
            }.getOrNull()
            if (position != null && position > 0) {
                return position
            }
            val cause = current.cause
            current = if (cause === current) null else cause
        }
        return null
    }

    private inline fun <reified T : Throwable> findCause(error: Throwable): T? {
        var current: Throwable? = error
        while (current != null) {
            if (current is T) {
                return current
            }
            val cause = current.cause
            current = if (cause === current) null else cause
        }
        return null
    }

    companion object {
        const val DEFAULT_TIMEOUT_MILLIS = 3000L
    }
}
