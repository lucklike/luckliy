package com.luckyframework.idea.debug.expr

import com.luckyframework.idea.debug.invoke.DebugParameter
import java.util.concurrent.ConcurrentHashMap

/**
 * 结果表达式编辑器的补全上下文注册表。
 *
 * `EditorTextField` 在纯文本文件上运行，补全时拿不到 `DebugResultView` 的实例；
 * 这里按虚拟文件名登记「当前 `#root` 的 JSON 结构」，表达式编辑器创建时注册、
 * 结果变化时更新、销毁时移除。
 */
object ResultExpressionRegistry {

    /**
     * 一个表达式编辑器的补全上下文。
     *
     * [runtime] 是当前 `#root` 实际 JSON 的结构；[declared] 是方法返回值的静态
     * 字段树，只在运行时结构缺失（空数组、解析失败）时兜底。
     */
    data class Context(
        val runtime: ResultJsonModel? = null,
        val declared: ResultJsonModel? = null
    )

    private val contexts = ConcurrentHashMap<String, Context>()

    fun register(fileName: String, context: Context) {
        contexts[fileName] = context
    }

    /** 结果变化后刷新结构；未注册的文件名（如已释放的编辑器）忽略。 */
    fun update(fileName: String, runtime: ResultJsonModel?, declared: ResultJsonModel?) {
        contexts.computeIfPresent(fileName) { _, current ->
            current.copy(runtime = runtime, declared = declared)
        }
    }

    fun unregister(fileName: String) {
        contexts.remove(fileName)
    }

    fun find(fileName: String?): Context? = fileName?.let { contexts[it] }

    /** 从方法返回值元数据构建静态回退模型；没有字段结构时为 null。 */
    fun declaredModel(returnType: DebugParameter?): ResultJsonModel? =
        ResultJsonModel.fromParameter(returnType)
}
