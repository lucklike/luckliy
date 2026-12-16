package com.luckyframework.idea.debug.ui

import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.xdebugger.impl.XDebuggerUtilImpl

/**
 * 调试器打开源码的拦截实现。
 *
 * 断点/单步停住时，平台执行点导航（[com.intellij.xdebugger.impl.ExecutionPositionNavigator]）
 * 以及旧版执行点高亮都会调用 `XDebuggerUtil.openTextEditor(OpenFileDescriptor)` 在主编辑区
 * 打开源码。调试源码（Result Script / Args Java）已经有 Lucky 面板内嵌编辑器，主编辑区不应
 * 再打开对应虚拟文件；更重要的是 2026.3 的新编辑器模型在文件提供者被抑制后仍会先创建
 * 空 `EditorComposite` 标签再异步关闭，导致代码编辑区瞬间闪动。
 *
 * 这里通过覆盖平台 `XDebuggerUtil` 服务，在进入 `FileEditorManager` 之前直接对调试源码
 * 返回 null，完全避免创建临时标签；其它文件位置继续交给平台默认实现。
 */
class LuckyDebuggerUtil : XDebuggerUtilImpl() {

    override fun openTextEditor(descriptor: OpenFileDescriptor): Editor? {
        if (DebugCodeDaemonSupport.isCodeArgumentFile(descriptor.file)) {
            return null
        }
        return super.openTextEditor(descriptor)
    }
}
