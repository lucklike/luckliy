package com.luckyframework.debug

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.io.InputStream

/**
 * [DebugResultSession]：invoke 结果中未加载集合条目的按需加载与生命周期。
 *
 * 条目只加载一次（流读后缓存），超单条上限、不可加载、读取失败分别抛出
 * 对应协议错误码；close 释放仍未读取的流并阻止后续加载。
 */
class DebugResultSessionTest {

    @Test
    fun `stream item loads once and is cached`() {
        val stream = TrackedInputStream(byteArrayOf(1, 2, 3))
        val session = DebugResultSession(
            listOf(DebugResultEncoder.BundleItem.ofStream(1, "a.bin", stream))
        )

        val first = session.load(1, 1024L)

        assertArrayEquals(byteArrayOf(1, 2, 3), first)
        assertTrue("stream should be closed after loading", stream.closed)
        assertEquals("a.bin", session.nameOf(1))
        val readsAfterFirst = stream.readCalls
        val second = session.load(1, 1024L)
        assertSame("cached bytes are returned directly", first, second)
        assertEquals("cached item must not re-read the stream", readsAfterFirst, stream.readCalls)
    }

    @Test
    fun `byte array item respects single item limit`() {
        val session = DebugResultSession(
            listOf(DebugResultEncoder.BundleItem.ofBytes(0, "a.bin", byteArrayOf(1, 2, 3)))
        )

        try {
            session.load(0, 2L)
            fail("expected ITEM_TOO_LARGE")
        } catch (e: DebugException) {
            assertEquals(DebugProtocol.ERROR_ITEM_TOO_LARGE, e.code)
        }

        // 未缓存时放宽上限仍可加载
        assertArrayEquals(byteArrayOf(1, 2, 3), session.load(0, 3L))
    }

    @Test
    fun `empty byte array item loads without body`() {
        val session = DebugResultSession(
            listOf(DebugResultEncoder.BundleItem.ofBytes(2, "empty.bin", byteArrayOf()))
        )

        assertEquals(0, session.load(2, 8L).size)
        assertEquals("empty.bin", session.nameOf(2))
    }

    @Test
    fun `unknown item throws ITEM_NOT_LOADABLE`() {
        val session = DebugResultSession(emptyList())

        try {
            session.load(3, 1024L)
            fail("expected ITEM_NOT_LOADABLE")
        } catch (e: DebugException) {
            assertEquals(DebugProtocol.ERROR_ITEM_NOT_LOADABLE, e.code)
            assertTrue(e.message.orEmpty().contains("#3"))
        }
        assertNull(session.nameOf(3))
    }

    @Test
    fun `stream over single item limit is closed and rejected`() {
        val stream = TrackedInputStream(byteArrayOf(1, 2, 3, 4, 5))
        val session = DebugResultSession(
            listOf(DebugResultEncoder.BundleItem.ofStream(0, "big.bin", stream))
        )

        try {
            session.load(0, 3L)
            fail("expected ITEM_TOO_LARGE")
        } catch (e: DebugException) {
            assertEquals(DebugProtocol.ERROR_ITEM_TOO_LARGE, e.code)
        }
        assertTrue("oversized stream should be closed immediately", stream.closed)

        // 流已被消费并释放：再次请求不再尝试读取
        try {
            session.load(0, 3L)
            fail("expected ITEM_NOT_LOADABLE")
        } catch (e: DebugException) {
            assertEquals(DebugProtocol.ERROR_ITEM_NOT_LOADABLE, e.code)
        }
    }

    @Test
    fun `failing stream reports ITEM_READ_FAILED and is released`() {
        val stream = FailingInputStream()
        val session = DebugResultSession(
            listOf(DebugResultEncoder.BundleItem.ofStream(0, "bad.bin", stream))
        )

        try {
            session.load(0, 1024L)
            fail("expected ITEM_READ_FAILED")
        } catch (e: DebugException) {
            assertEquals(DebugProtocol.ERROR_ITEM_READ_FAILED, e.code)
            assertTrue(e.message.orEmpty().contains("boom"))
        }
        assertTrue("failed stream should be closed", stream.closed)

        try {
            session.load(0, 1024L)
            fail("expected ITEM_NOT_LOADABLE")
        } catch (e: DebugException) {
            assertEquals(DebugProtocol.ERROR_ITEM_NOT_LOADABLE, e.code)
        }
    }

    @Test
    fun `close releases unread streams and blocks further loads`() {
        val unread = TrackedInputStream(byteArrayOf(1, 2))
        val session = DebugResultSession(
            listOf(
                DebugResultEncoder.BundleItem.ofStream(0, "a.bin", unread),
                DebugResultEncoder.BundleItem.ofBytes(1, "b.bin", byteArrayOf(3))
            )
        )

        session.close()

        assertTrue("unread stream should be closed on session close", unread.closed)
        assertNull(session.nameOf(0))
        try {
            session.load(1, 1024L)
            fail("expected RESULT_EXPIRED")
        } catch (e: DebugException) {
            assertEquals(DebugProtocol.ERROR_RESULT_EXPIRED, e.code)
        }
        // 重复关闭幂等
        session.close()
    }

    @Test
    fun `session expires after ttl`() {
        val session = DebugResultSession(emptyList())
        val created = session.createdAt()

        assertFalse(
            session.isExpired(
                created + DebugProtocol.RESULT_SESSION_TTL_MILLIS,
                DebugProtocol.RESULT_SESSION_TTL_MILLIS
            )
        )
        assertTrue(
            session.isExpired(
                created + DebugProtocol.RESULT_SESSION_TTL_MILLIS + 1L,
                DebugProtocol.RESULT_SESSION_TTL_MILLIS
            )
        )
    }

    /** 记录读取次数与关闭状态的流：验证加载一次后不再读取、超限/关闭会释放句柄。 */
    private class TrackedInputStream(private val bytes: ByteArray) : InputStream() {
        var readCalls = 0
            private set
        var closed = false
            private set

        private var position = 0

        override fun read(): Int {
            readCalls++
            return if (position < bytes.size) {
                bytes[position++].toInt() and 0xFF
            } else {
                -1
            }
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            readCalls++
            if (position >= bytes.size) {
                return -1
            }
            val count = minOf(len, bytes.size - position)
            System.arraycopy(bytes, position, b, off, count)
            position += count
            return count
        }

        override fun close() {
            closed = true
        }
    }

    private class FailingInputStream : InputStream() {
        var closed = false
            private set

        override fun read(): Int = throw IOException("boom")

        override fun close() {
            closed = true
        }
    }
}
