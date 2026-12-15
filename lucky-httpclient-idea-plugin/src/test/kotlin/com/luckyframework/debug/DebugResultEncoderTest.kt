package com.luckyframework.debug

import com.fasterxml.jackson.databind.JsonNode
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.lang.reflect.Method
import java.nio.file.Files

/**
 * [DebugResultEncoder] 的集合结果分支：
 *
 * - 元素全是 byte[]/InputStream/InputStreamSource 或 File/Path 时编码为 bundle；
 * - 二进制条目按 offset/length 指向同一帧体，file 条目只回传路径与元信息；
 * - 空集合、含普通元素的集合与基本类型数组回落原有 JSON 路径。
 */
class DebugResultEncoderTest {

    private val encoder = DebugResultEncoder()

    @Test
    fun `byte array collection becomes bundle with segmented body`() {
        val encoded = encoder.encode(
            method("bytesList"),
            listOf(byteArrayOf(1, 2, 3), byteArrayOf(4, 5)),
            false
        )

        assertEquals("bundle", encoded.payload.get("resultKind").asText())
        assertEquals(2, encoded.payload.get("count").asInt())
        assertEquals(0, encoded.payload.get("omittedCount").asInt())
        assertEquals(5L, encoded.payload.get("bodyBytes").asLong())
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5), encoded.body)

        val items = encoded.payload.get("items")
        assertBinaryItem(items.get(0), index = 0, name = "[0]", size = 3, offset = 0, length = 3)
        assertBinaryItem(items.get(1), index = 1, name = "[1]", size = 2, offset = 3, length = 2)
    }

    @Test
    fun `empty byte array item keeps zero length without body`() {
        val encoded = encoder.encode(method("bytesList"), listOf(byteArrayOf()), false)

        assertEquals("bundle", encoded.payload.get("resultKind").asText())
        assertNull(encoded.body)
        assertBinaryItem(
            encoded.payload.get("items").get(0),
            index = 0,
            name = "[0]",
            size = 0,
            offset = 0,
            length = 0
        )
    }

    @Test
    fun `map values become bundle items named by key`() {
        val encoded = encoder.encode(
            method("bytesList"),
            linkedMapOf("a.png" to byteArrayOf(9, 8), "b.bin" to byteArrayOf(7)),
            false
        )

        assertEquals("bundle", encoded.payload.get("resultKind").asText())
        val items = encoded.payload.get("items")
        assertBinaryItem(items.get(0), index = 0, name = "a.png", size = 2, offset = 0, length = 2)
        assertBinaryItem(items.get(1), index = 1, name = "b.bin", size = 1, offset = 2, length = 1)
        assertArrayEquals(byteArrayOf(9, 8, 7), encoded.body)
    }

    @Test
    fun `file collection becomes file items without body`() {
        val existing = Files.createTempFile("lucky-bundle", ".txt").toFile()
        val missing = File(existing.parentFile, "lucky-bundle-missing.txt")
        existing.writeText("hello")
        try {
            val encoded = encoder.encode(method("fileList"), listOf(existing, missing), false)

            assertEquals("bundle", encoded.payload.get("resultKind").asText())
            assertNull(encoded.body)
            val items = encoded.payload.get("items")
            val existingNode = items.get(0)
            assertEquals("file", existingNode.get("kind").asText())
            assertEquals(existing.name, existingNode.get("name").asText())
            assertEquals(existing.absolutePath, existingNode.get("path").asText())
            assertEquals(5L, existingNode.get("size").asLong())
            assertTrue(existingNode.get("exists").asBoolean())

            val missingNode = items.get(1)
            assertEquals("file", missingNode.get("kind").asText())
            assertEquals(missing.name, missingNode.get("name").asText())
            assertEquals(0L, missingNode.get("size").asLong())
            assertFalse(missingNode.get("exists").asBoolean())
        } finally {
            existing.delete()
            missing.delete()
        }
    }

    @Test
    fun `path collection becomes file items`() {
        val file = Files.createTempFile("lucky-path", ".txt").toFile()
        try {
            val encoded = encoder.encode(method("fileList"), listOf(file.toPath()), false)

            assertEquals("bundle", encoded.payload.get("resultKind").asText())
            assertEquals(file.absolutePath, encoded.payload.get("items").get(0).get("path").asText())
        } finally {
            file.delete()
        }
    }

    @Test
    fun `input stream collection is drained into bundle body`() {
        val encoded = encoder.encode(
            method("objectList"),
            listOf(ByteArrayInputStream(byteArrayOf(1, 2)), ByteArrayInputStream(byteArrayOf(3))),
            false
        )

        assertEquals("bundle", encoded.payload.get("resultKind").asText())
        val items = encoded.payload.get("items")
        assertBinaryItem(items.get(0), index = 0, name = "[0]", size = 2, offset = 0, length = 2)
        assertBinaryItem(items.get(1), index = 1, name = "[1]", size = 1, offset = 2, length = 1)
        assertArrayEquals(byteArrayOf(1, 2, 3), encoded.body)
    }

    @Test
    fun `failing stream skips only that item`() {
        val encoded = encoder.encode(
            method("objectList"),
            listOf(FailingInputStream(), byteArrayOf(4, 5)),
            false
        )

        assertEquals("bundle", encoded.payload.get("resultKind").asText())
        val items = encoded.payload.get("items")
        val skipped = items.get(0)
        assertEquals("skipped", skipped.get("kind").asText())
        assertTrue(skipped.get("reason").asText().startsWith("read failed"))
        assertBinaryItem(items.get(1), index = 1, name = "[1]", size = 2, offset = 0, length = 2)
        assertEquals(1, encoded.payload.get("omittedCount").asInt())
        assertArrayEquals(byteArrayOf(4, 5), encoded.body)
    }

    @Test
    fun `null element is recorded as skipped item`() {
        val encoded = encoder.encode(method("objectList"), listOf(byteArrayOf(1), null), false)

        assertEquals("bundle", encoded.payload.get("resultKind").asText())
        val items = encoded.payload.get("items")
        assertBinaryItem(items.get(0), index = 0, name = "[0]", size = 1, offset = 0, length = 1)
        val skipped = items.get(1)
        assertEquals("skipped", skipped.get("kind").asText())
        assertEquals("null element", skipped.get("reason").asText())
        assertEquals(-1L, skipped.get("size").asLong())
        assertEquals(1, encoded.payload.get("omittedCount").asInt())
    }

    @Test
    fun `object array of byte arrays is reflected into bundle`() {
        val encoded = encoder.encode(
            method("byteMatrix"),
            arrayOf(byteArrayOf(1), byteArrayOf(2, 3)),
            false
        )

        assertEquals("bundle", encoded.payload.get("resultKind").asText())
        assertArrayEquals(byteArrayOf(1, 2, 3), encoded.body)
    }

    @Test
    fun `plain collections empty collections and primitive arrays keep json encoding`() {
        val strings = encoder.encode(method("stringList"), listOf("a", "b"), false)
        assertEquals("json", strings.payload.get("resultKind").asText())
        assertEquals("""["a","b"]""", strings.payload.get("result").asText())

        val numbers = encoder.encode(method("longList"), listOf(1L, 2L), false)
        assertEquals("json", numbers.payload.get("resultKind").asText())
        assertEquals("[1,2]", numbers.payload.get("result").asText())

        val mixed = encoder.encode(method("objectList"), listOf(byteArrayOf(1), "text"), false)
        assertEquals("json", mixed.payload.get("resultKind").asText())

        val primitives = encoder.encode(method("intArray"), intArrayOf(1, 2), false)
        assertEquals("json", primitives.payload.get("resultKind").asText())
        assertEquals("[1,2]", primitives.payload.get("result").asText())

        val empty = encoder.encode(method("emptyBytes"), emptyList<ByteArray>(), false)
        assertEquals("json", empty.payload.get("resultKind").asText())
        assertEquals("[]", empty.payload.get("result").asText())
    }

    @Test
    fun `items beyond item limit are skipped`() {
        val values = ArrayList<ByteArray>(501)
        repeat(501) { values.add(byteArrayOf(1)) }

        val encoded = encoder.encode(method("bytesList"), values, false)

        assertEquals("bundle", encoded.payload.get("resultKind").asText())
        assertEquals(501, encoded.payload.get("count").asInt())
        assertEquals(1, encoded.payload.get("omittedCount").asInt())
        assertEquals(500L, encoded.payload.get("bodyBytes").asLong())
        assertEquals(500, encoded.body.size)
        val last = encoded.payload.get("items").get(500)
        assertEquals("skipped", last.get("kind").asText())
        assertEquals("item limit", last.get("reason").asText())
        assertEquals(1L, last.get("size").asLong())
    }

    @Test
    fun `streams after budget is exhausted are not read`() {
        val consumed = CountingInputStream(byteArrayOf(1, 2, 3, 4))
        val untouched = CountingInputStream(byteArrayOf(5))
        val limited = DebugResultEncoder(4L, 10)

        val encoded = limited.encode(method("objectList"), listOf(consumed, untouched), false)

        assertEquals("bundle", encoded.payload.get("resultKind").asText())
        val items = encoded.payload.get("items")
        assertBinaryItem(items.get(0), index = 0, name = "[0]", size = 4, offset = 0, length = 4)
        assertEquals("skipped", items.get(1).get("kind").asText())
        assertEquals("budget exhausted", items.get(1).get("reason").asText())
        assertEquals(1, encoded.payload.get("omittedCount").asInt())
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), encoded.body)
        assertTrue("fitted item should be read", consumed.readCalls > 0)
        assertEquals("exhausted budget must not touch later streams", 0, untouched.readCalls)
    }

    @Test
    fun `single item larger than remaining budget is not loaded`() {
        val limited = DebugResultEncoder(4L, 10)

        val encoded = limited.encode(
            method("objectList"),
            listOf(byteArrayOf(1, 2, 3), byteArrayOf(4, 5, 6)),
            false
        )

        val items = encoded.payload.get("items")
        assertBinaryItem(items.get(0), index = 0, name = "[0]", size = 3, offset = 0, length = 3)
        assertEquals("skipped", items.get(1).get("kind").asText())
        assertEquals("budget exhausted", items.get(1).get("reason").asText())
        assertEquals(1, encoded.payload.get("omittedCount").asInt())
        assertArrayEquals(byteArrayOf(1, 2, 3), encoded.body)
    }

    @Test
    fun `item limit follows encoder configuration`() {
        val limited = DebugResultEncoder(1024L, 2)

        val encoded = limited.encode(
            method("bytesList"),
            listOf(byteArrayOf(1), byteArrayOf(2), byteArrayOf(3)),
            false
        )

        assertEquals(1, encoded.payload.get("omittedCount").asInt())
        assertEquals(2L, encoded.payload.get("bodyBytes").asLong())
        val last = encoded.payload.get("items").get(2)
        assertEquals("skipped", last.get("kind").asText())
        assertEquals("item limit", last.get("reason").asText())
        assertTrue("item limit skipped item stays loadable", last.get("loadable").asBoolean())
    }

    @Test
    fun `stream over remaining budget keeps prefix and stays lazy loadable`() {
        val content = ByteArray(9000) { (it % 251).toByte() }
        val overflow = CountingInputStream(content)
        val untouched = CountingInputStream(byteArrayOf(6, 7))
        val limited = DebugResultEncoder(4L, 10)

        val encoded = limited.encode(
            method("objectList"),
            listOf(overflow, untouched),
            false
        )

        val items = encoded.payload.get("items")
        val skipped = items.get(0)
        assertEquals("skipped", skipped.get("kind").asText())
        assertEquals("budget exhausted", skipped.get("reason").asText())
        assertTrue("overflowed stream must stay lazy loadable", skipped.get("loadable").asBoolean())
        assertEquals("overflow probe stops at the first oversized chunk", 1, overflow.readCalls)
        assertEquals("later stream must not be probed", 0, untouched.readCalls)
        assertTrue("later untouched stream must be lazy loadable", items.get(1).get("loadable").asBoolean())
        assertEquals(2, encoded.payload.get("omittedCount").asInt())
        assertNull(encoded.body)

        val lazy = requireNotNull(encoded.lazyItems)
        assertEquals(2, lazy.size)
        val session = DebugResultSession(lazy)
        try {
            assertArrayEquals("prefix and remaining stream recombine", content, session.load(0, 10000L))
            assertArrayEquals(byteArrayOf(6, 7), session.load(1, 10000L))
            assertTrue("underlying overflow stream must be closed", overflow.closed)
            assertTrue("untouched stream must be closed after load", untouched.closed)
        } finally {
            session.close()
        }
    }

    @Test
    fun `budget exhausted streams stay open as lazy loadable items`() {
        val untouched = CountingInputStream(byteArrayOf(5, 6))
        val limited = DebugResultEncoder(4L, 10)

        val encoded = limited.encode(
            method("objectList"),
            listOf(byteArrayOf(1, 2, 3, 4), untouched),
            false
        )

        val skipped = encoded.payload.get("items").get(1)
        assertEquals("skipped", skipped.get("kind").asText())
        assertEquals("budget exhausted", skipped.get("reason").asText())
        assertTrue(skipped.get("loadable").asBoolean())
        assertEquals("lazy loadable stream must not be read upfront", 0, untouched.readCalls)

        val lazy = requireNotNull(encoded.lazyItems)
        assertEquals(1, lazy.size)
        assertEquals(1, lazy[0].index)
        assertEquals("[1]", lazy[0].name)
        assertTrue("stream must stay open for the result session", lazy[0].stream === untouched)
    }

    @Test
    fun `item limit skipped byte arrays are collected as lazy items`() {
        val limited = DebugResultEncoder(1024L, 2)

        val encoded = limited.encode(
            method("bytesList"),
            listOf(byteArrayOf(1), byteArrayOf(2), byteArrayOf(3)),
            false
        )

        val lazy = requireNotNull(encoded.lazyItems)
        assertEquals(1, lazy.size)
        assertEquals(2, lazy[0].index)
        assertArrayEquals(byteArrayOf(3), lazy[0].bytes)
    }

    @Test
    fun `byte array over remaining budget is lazy loadable`() {
        val limited = DebugResultEncoder(4L, 10)

        val encoded = limited.encode(
            method("objectList"),
            listOf(byteArrayOf(1, 2, 3), byteArrayOf(4, 5)),
            false
        )

        val skipped = encoded.payload.get("items").get(1)
        assertEquals("skipped", skipped.get("kind").asText())
        assertEquals("budget exhausted", skipped.get("reason").asText())
        assertTrue(skipped.get("loadable").asBoolean())
        assertEquals(2L, skipped.get("size").asLong())

        val lazy = requireNotNull(encoded.lazyItems)
        assertEquals(1, lazy.size)
        assertEquals(1, lazy[0].index)
        assertArrayEquals(byteArrayOf(4, 5), lazy[0].bytes)
    }

    @Test
    fun `failed and null skipped items are not lazy loadable`() {
        val encoded = encoder.encode(
            method("objectList"),
            listOf(FailingInputStream(), null),
            false
        )

        val items = encoded.payload.get("items")
        assertEquals("read failed: boom", items.get(0).get("reason").asText())
        assertFalse(items.get(0).has("loadable"))
        assertEquals("null element", items.get(1).get("reason").asText())
        assertFalse(items.get(1).has("loadable"))
        assertNull(encoded.lazyItems)
    }

    @Test
    fun `bundle budget property falls back and clamps`() {
        val key = DebugProtocol.BUNDLE_MAX_BYTES_PROPERTY
        val previous = System.getProperty(key)
        try {
            System.clearProperty(key)
            assertEquals(DebugProtocol.DEFAULT_BUNDLE_MAX_BYTES, DebugProtocol.bundleMaxBytes())
            System.setProperty(key, "not-a-number")
            assertEquals(DebugProtocol.DEFAULT_BUNDLE_MAX_BYTES, DebugProtocol.bundleMaxBytes())
            System.setProperty(key, "1")
            assertEquals(DebugProtocol.MIN_BUNDLE_MAX_BYTES, DebugProtocol.bundleMaxBytes())
            System.setProperty(key, "999999999999")
            assertEquals(DebugProtocol.MAX_BUNDLE_MAX_BYTES, DebugProtocol.bundleMaxBytes())
            System.setProperty(key, (64L * 1024L * 1024L).toString())
            assertEquals(64L * 1024L * 1024L, DebugProtocol.bundleMaxBytes())
        } finally {
            if (previous == null) {
                System.clearProperty(key)
            } else {
                System.setProperty(key, previous)
            }
        }
    }

    @Test
    fun `single byte array stays binary`() {
        val encoded = encoder.encode(method("byteArray"), byteArrayOf(1, 2), false)

        assertEquals("binary", encoded.payload.get("resultKind").asText())
        assertArrayEquals(byteArrayOf(1, 2), encoded.body)
    }

    private fun assertBinaryItem(
        node: JsonNode,
        index: Int,
        name: String,
        size: Long,
        offset: Long,
        length: Long
    ) {
        assertEquals("binary", node.get("kind").asText())
        assertEquals(index, node.get("index").asInt())
        assertEquals(name, node.get("name").asText())
        assertEquals(size, node.get("size").asLong())
        assertEquals(offset, node.get("offset").asLong())
        assertEquals(length, node.get("length").asLong())
    }

    private fun method(name: String): Method =
        SampleMethods::class.java.getDeclaredMethod(name)

    /** 只为提供 returnType 的占位方法；编码分支只看运行时结果对象。 */
    private class SampleMethods {
        fun bytesList(): List<ByteArray> = emptyList()
        fun fileList(): List<Any> = emptyList()
        fun stringList(): List<String> = emptyList()
        fun longList(): List<Long> = emptyList()
        fun objectList(): List<Any?> = emptyList()
        fun emptyBytes(): List<ByteArray> = emptyList()
        fun intArray(): IntArray = IntArray(0)
        fun byteMatrix(): Array<ByteArray> = emptyArray()
        fun byteArray(): ByteArray = ByteArray(0)
    }

    private class FailingInputStream : InputStream() {
        override fun read(): Int = throw IOException("boom")
    }

    /** 记录实际读取次数与关闭状态的流：预算耗尽后的流必须保持零读取。 */
    private class CountingInputStream(private val bytes: ByteArray) : InputStream() {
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
}
