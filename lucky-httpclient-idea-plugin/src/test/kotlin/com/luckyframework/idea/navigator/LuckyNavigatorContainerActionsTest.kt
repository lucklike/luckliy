package com.luckyframework.idea.navigator

import com.luckyframework.idea.debug.container.DebugContainerService.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LuckyNavigatorContainerActionsTest {

    @Test
    fun `stopped project only offers start`() {
        assertEquals(listOf(ContainerAction.START), containerActionsFor(null))
        assertEquals(listOf(ContainerAction.START), containerActionsFor(State.STOPPED))
    }

    @Test
    fun `failed project offers start and logs`() {
        assertEquals(
            listOf(ContainerAction.START, ContainerAction.LOG),
            containerActionsFor(State.FAILED)
        )
        assertEquals(
            listOf(ContainerAction.START, ContainerAction.LOG),
            containerActionsFor(State.SUSPENDED)
        )
    }

    @Test
    fun `ready project offers restart and stop`() {
        assertEquals(
            listOf(ContainerAction.RESTART, ContainerAction.STOP),
            containerActionsFor(State.READY)
        )
    }

    @Test
    fun `transitioning project hides container actions`() {
        assertTrue(containerActionsFor(State.STARTING).isEmpty())
        assertTrue(containerActionsFor(State.RESTARTING).isEmpty())
        assertTrue(containerActionsFor(State.STOPPING).isEmpty())
    }

    @Test
    fun `power button toggles container by state`() {
        assertEquals(ContainerAction.START, containerPowerAction(null))
        assertEquals(ContainerAction.START, containerPowerAction(State.STOPPED))
        assertEquals(ContainerAction.STOP, containerPowerAction(State.STARTING))
        assertEquals(ContainerAction.STOP, containerPowerAction(State.RESTARTING))
        assertEquals(ContainerAction.STOP, containerPowerAction(State.READY))
        assertEquals(ContainerAction.STOP, containerPowerAction(State.FAILED))
        assertEquals(ContainerAction.STOP, containerPowerAction(State.SUSPENDED))
        assertNull(containerPowerAction(State.STOPPING))
    }

    @Test
    fun `power context menu follows container state`() {
        assertEquals(
            listOf(ContainerAction.START, ContainerAction.DEBUG_START),
            containerContextMenuActions(null, debugActive = false)
        )
        assertEquals(
            listOf(ContainerAction.START, ContainerAction.DEBUG_START),
            containerContextMenuActions(State.STOPPED, debugActive = false)
        )
        assertEquals(
            listOf(ContainerAction.LOG, ContainerAction.START, ContainerAction.DEBUG_START),
            containerContextMenuActions(State.FAILED, debugActive = false)
        )
        assertEquals(
            listOf(ContainerAction.LOG, ContainerAction.START, ContainerAction.DEBUG_START),
            containerContextMenuActions(State.SUSPENDED, debugActive = false)
        )
        assertEquals(
            listOf(ContainerAction.STOP, ContainerAction.LOG),
            containerContextMenuActions(State.STARTING, debugActive = false)
        )
        assertEquals(
            listOf(ContainerAction.STOP, ContainerAction.LOG),
            containerContextMenuActions(State.RESTARTING, debugActive = false)
        )
        assertEquals(
            listOf(
                ContainerAction.STOP,
                ContainerAction.RESTART,
                ContainerAction.START_DEBUG,
                ContainerAction.LOG
            ),
            containerContextMenuActions(State.READY, debugActive = false)
        )
        assertEquals(
            listOf(ContainerAction.STOP, ContainerAction.RESTART, ContainerAction.LOG),
            containerContextMenuActions(State.READY, debugActive = true)
        )
        assertEquals(
            listOf(ContainerAction.LOG),
            containerContextMenuActions(State.STOPPING, debugActive = false)
        )
    }

    @Test
    fun `debug session menu item is labelled for starting a debug session`() {
        assertEquals("Start Debug Session", ContainerAction.START_DEBUG.tooltip)
    }

    /**
     * 「Debug Start」只在容器未运行时出现，紧跟普通启动；
     * 运行中的容器仍用「Start Debug Session」单独发起会话。
     */
    @Test
    fun `debug start is offered together with plain start`() {
        assertEquals("Debug Start", ContainerAction.DEBUG_START.tooltip)
        assertTrue(containerContextMenuActions(State.STOPPED, debugActive = false).contains(ContainerAction.DEBUG_START))
        assertTrue(containerContextMenuActions(State.FAILED, debugActive = false).contains(ContainerAction.DEBUG_START))
        assertTrue(
            "running container should not offer Debug Start",
            !containerContextMenuActions(State.READY, debugActive = false).contains(ContainerAction.DEBUG_START)
        )
        assertTrue(
            "transitioning container should not offer Debug Start",
            !containerContextMenuActions(State.STARTING, debugActive = false).contains(ContainerAction.DEBUG_START)
        )
    }

    @Test
    fun `power color reflects container state`() {
        assertEquals(containerStateColor(State.READY), containerPowerColor(State.READY))
        assertEquals(containerStateColor(State.FAILED), containerPowerColor(State.FAILED))
        assertEquals(containerStateColor(State.STARTING), containerPowerColor(State.STARTING))
        assertNotEquals(containerPowerColor(State.READY), containerPowerColor(null))
        assertEquals(containerPowerColor(null), containerPowerColor(State.STOPPED))
    }
}
