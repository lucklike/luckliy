package com.luckyframework.idea.debug.ui

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

/**
 * Result 页加载卡片的取消/停止按钮：
 *
 * - 方法调用显示 Cancel（取消等待），容器启动显示 Stop（终止启动），其它过渡态不显示；
 * - 点击后立刻回调导航面板并禁用自己，避免重复点击；
 * - 任何结果收尾（成功/失败/提示）都会把按钮收起来。
 */
class DebugResultCancelInvokeTest : BasePlatformTestCase() {

    fun testCancelButtonOnlyShowsForCancellableLoading() {
        var cancelled = 0
        val view = createView(onCancelInvoke = { cancelled++ })
        try {
            ApplicationManager.getApplication().invokeAndWait {
                view.showLoading(
                    "Invoking method…",
                    "demo.Api#run",
                    cancel = LoadingCancel.CANCEL_INVOKE
                )

                assertTrue(view.loadingShownForTest())
                assertTrue(view.loadingCancellableForTest())
                assertTrue(view.cancelInvokeEnabledForTest())
                assertEquals("Invoking method…" to "demo.Api#run", view.loadingTextsForTest())
                assertEquals("Cancel", view.loadingCancelLabelForTest())

                // 无取消动作的过渡加载不给按钮
                view.showLoading("Rendering…", "module")
                assertFalse(view.loadingCancellableForTest())
            }
        } finally {
            disposeView(view)
        }
    }

    fun testContainerStartupShowsStopButton() {
        var stopped = 0
        val view = createView(onStopContainer = { stopped++ })
        try {
            ApplicationManager.getApplication().invokeAndWait {
                view.showLoading(
                    "Starting container…",
                    "module",
                    cancel = LoadingCancel.STOP_CONTAINER
                )

                assertTrue(view.loadingShownForTest())
                assertTrue(view.loadingCancellableForTest())
                assertEquals("Stop", view.loadingCancelLabelForTest())

                view.cancelInvokeClickForTest()
                assertEquals(1, stopped)
                // 点击后禁用，避免重复停止
                assertFalse(view.cancelInvokeEnabledForTest())

                // 新一轮启动加载重新可用
                view.showLoading(
                    "Starting container…",
                    "module",
                    cancel = LoadingCancel.STOP_CONTAINER
                )
                assertTrue(view.cancelInvokeEnabledForTest())
            }
        } finally {
            disposeView(view)
        }
    }

    fun testClickNotifiesOwnerAndDisablesButton() {
        var cancelled = 0
        val view = createView(onCancelInvoke = { cancelled++ })
        try {
            ApplicationManager.getApplication().invokeAndWait {
                view.showLoading("Invoking method…", "demo.Api#run", cancel = LoadingCancel.CANCEL_INVOKE)

                view.cancelInvokeClickForTest()
                view.cancelInvokeClickForTest()

                assertEquals(1, cancelled)
                assertFalse(view.cancelInvokeEnabledForTest())

                // 新一轮加载重新可用，取消按钮不会因为上一次点击而永久失效
                view.showLoading("Invoking method…", "demo.Api#run", cancel = LoadingCancel.CANCEL_INVOKE)
                assertTrue(view.cancelInvokeEnabledForTest())
            }
        } finally {
            disposeView(view)
        }
    }

    fun testResultCardsHideCancelButton() {
        var cancelled = 0
        val view = createView(onCancelInvoke = { cancelled++ })
        try {
            ApplicationManager.getApplication().invokeAndWait {
                view.showLoading("Invoking method…", "demo.Api#run", cancel = LoadingCancel.CANCEL_INVOKE)
                view.showSuccess("demo.User", "json", """{"name":"lucky"}""", 12)
                assertFalse(view.loadingCancellableForTest())
                assertFalse(view.loadingShownForTest())

                view.showLoading("Invoking method…", "demo.Api#run", cancel = LoadingCancel.CANCEL_INVOKE)
                view.showFailure("Socket closed", "", 30L)
                assertFalse(view.loadingCancellableForTest())

                view.showLoading("Invoking method…", "demo.Api#run", cancel = LoadingCancel.CANCEL_INVOKE)
                view.showMessage("Invocation cancelled")
                assertFalse(view.loadingCancellableForTest())
                assertFalse(view.loadingShownForTest())
            }
        } finally {
            disposeView(view)
        }
    }

    private fun createView(
        onCancelInvoke: () -> Unit = {},
        onStopContainer: () -> Unit = {}
    ): DebugResultView {
        lateinit var view: DebugResultView
        ApplicationManager.getApplication().invokeAndWait {
            view = DebugResultView(
                project,
                onCancelInvoke = onCancelInvoke,
                onStopContainer = onStopContainer
            )
        }
        return view
    }

    private fun disposeView(view: DebugResultView) {
        ApplicationManager.getApplication().invokeAndWait { Disposer.dispose(view) }
    }
}
