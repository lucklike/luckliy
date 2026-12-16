package com.luckyframework.idea.debug.ui

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.TransactionGuard

/**
 * 在当前写安全上下文中执行 [action]；当前不在写安全上下文时排到写安全事件上执行。
 *
 * 2026.x 的 TransactionGuard 只把用户活动事件、以及经写安全模态包装的
 * invokeLater 视为可写：Swing Timer、Component/HierarchyEvent、主题或服务
 * 通知等非用户活动事件在 EDT 上运行却不在写安全上下文，直接写文档或
 * commitDocument 会报 "Write-unsafe context!"。已在写安全上下文时保持同步
 * 执行，避免改变现有交互时序；否则用当前模态（后台线程用非模态）的
 * invokeLater 重新排队，平台会按模态给出写安全包装。
 *
 * 注意不能用 [ModalityState.any]：它不提供写安全包装。
 *
 * 单元测试运行在 2024.1 平台，其 `isWritingAllowed()` 依赖写意图锁且测试
 * 依赖同步效果，因此测试模式下保持同步执行。
 */
internal fun runInWriteSafeContext(action: () -> Unit) {
    val application = ApplicationManager.getApplication()
    if (!application.isDispatchThread) {
        // 后台线程写模型同样需要切回 EDT；非模态保证平台开启写安全包装
        application.invokeLater(action, ModalityState.nonModal())
        return
    }
    if (application.isUnitTestMode || isWritingAllowedNow()) {
        action()
        return
    }
    // 保留当前模态：工具窗口内即非模态；对话框内则在该对话框模态下执行
    application.invokeLater(action, ModalityState.current())
}

private fun isWritingAllowedNow(): Boolean =
    runCatching { TransactionGuard.getInstance().isWritingAllowed() }.getOrDefault(false)
