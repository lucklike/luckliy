package com.luckyframework.idea.debug.ui

import java.nio.charset.StandardCharsets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 内容类型探测：魔数优先、文本格式兜底，未知内容返回 null 由界面回退 Binary。
 */
class DebugContentTypeDetectorTest {

    @Test
    fun `image magic numbers are recognized`() {
        assertType("png", "PNG", "image/png", pngHeader())
        assertType(
            "jpg", "JPG", "image/jpeg",
            byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
        )
        assertType("gif", "GIF", "image/gif", ascii("GIF89a\u0001\u0000"))
        assertType("bmp", "BMP", "image/bmp", bmpHeader())
        assertType("webp", "WEBP", "image/webp", riff("WEBP"))
        assertType("tiff", "TIFF", "image/tiff", byteArrayOf(0x49, 0x49, 0x2A, 0x00))
        assertType("ico", "ICO", "image/x-icon", byteArrayOf(0x00, 0x00, 0x01, 0x00, 0x05, 0x00))
        assertType("heic", "HEIC", "image/heic", ftyp("heic"))
        assertType("avif", "AVIF", "image/avif", ftyp("avif"))
    }

    @Test
    fun `document and archive magic numbers are recognized`() {
        assertType("pdf", "PDF", "application/pdf", ascii("%PDF-1.7\n"))
        assertType(
            "ole", "OLE", "application/x-ole-storage",
            byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte())
        )
        assertType(
            "zip", "ZIP", "application/zip",
            byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14, 0x00)
        )
        assertType(
            "gz", "GZ", "application/gzip",
            byteArrayOf(0x1F, 0x8B.toByte(), 0x08, 0x00)
        )
        assertType(
            "7z", "7Z", "application/x-7z-compressed",
            byteArrayOf(0x37, 0x7A, 0xBC.toByte(), 0xAF.toByte(), 0x27, 0x1C)
        )
        assertType(
            "rar", "RAR", "application/vnd.rar",
            byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07)
        )
        val tar = ByteArray(512).also { ascii("ustar").copyInto(it, 257) }
        assertType("tar", "TAR", "application/x-tar", tar)
    }

    @Test
    fun `media executable and data magic numbers are recognized`() {
        assertType("wav", "WAV", "audio/wav", riff("WAVE"))
        assertType("mp3", "MP3", "audio/mpeg", ascii("ID3\u0004\u0000"))
        assertType("mp4", "MP4", "video/mp4", ftyp("isom"))
        assertType("mov", "MOV", "video/quicktime", ftyp("qt  "))
        assertType(
            "elf", "ELF", "application/x-executable",
            byteArrayOf(0x7F, 0x45, 0x4C, 0x46, 0x02, 0x01)
        )
        assertType(
            "class", "CLASS", "application/java-vm",
            byteArrayOf(
                0xCA.toByte(), 0xFE.toByte(), 0xBA.toByte(), 0xBE.toByte(),
                0x00, 0x00, 0x00, 0x34
            )
        )
        assertType("exe", "EXE", "application/vnd.microsoft.portable-executable", peHeader())
        assertType(
            "sqlite", "SQLITE", "application/vnd.sqlite3",
            ascii("SQLite format 3\u0000")
        )
    }

    @Test
    fun `text formats are inferred from content`() {
        assertType("json", "Json", "application/json", ascii("""{"name":"lucky","ok":true}"""))
        assertType(
            "xml", "Xml", "application/xml",
            ascii("""<?xml version="1.0"?><root><a>1</a></root>""")
        )
        assertType("html", "Html", "text/html", ascii("<!DOCTYPE html><html><body>ok</body></html>"))
        assertType(
            "yaml", "Yaml", "application/yaml",
            ascii("server:\n  port: 8088\nspring:\n  name: demo")
        )
        assertType(
            "properties", "Properties", "text/x-java-properties",
            ascii("db.url=jdbc:mysql://localhost:3306/demo\ndb.user=root")
        )
        assertType(
            "java", "Java", "text/x-java-source",
            ascii("package demo;\n\npublic class Demo {}")
        )
        assertType("sql", "Sql", "application/sql", ascii("SELECT id, name FROM users WHERE id = 1"))
        assertType("txt", "Txt", "text/plain", ascii("hello"))
    }

    @Test
    fun `utf8 bom is ignored when detecting text`() {
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        assertType("json", "Json", "application/json", bom + ascii("""{"a":1}"""))
        // 只有 BOM 时仍是文本，避免预览显示空白正文而类型回退 Binary
        assertType("txt", "Txt", "text/plain", bom)
    }

    @Test
    fun `truncated multibyte text is still detected as text`() {
        val chinese = "中".repeat(2000).toByteArray(StandardCharsets.UTF_8)
        assertTrue(chinese.size > DebugContentTypeDetector.SNIFF_BYTES)
        assertType("txt", "Txt", "text/plain", chinese)

        // 4096 字节前缀末尾落在下一个「中」的首字节上，截断嗅探需裁掉不完整尾字节
        val prefix = chinese.copyOf(DebugContentTypeDetector.SNIFF_BYTES)
        assertEquals(
            "txt",
            DebugContentTypeDetector.detectPrefix(prefix, truncated = true)?.extension
        )
        // 未声明截断时，末尾不完整序列按非法 UTF-8 处理
        assertNull(DebugContentTypeDetector.detectPrefix(prefix, truncated = false))
    }

    @Test
    fun `large json prefix keeps json type`() {
        val json = "{\"items\":[\"" + "x".repeat(5000) + "\"]}"
        val bytes = json.toByteArray(StandardCharsets.UTF_8)
        assertTrue(bytes.size > DebugContentTypeDetector.SNIFF_BYTES)
        assertType("json", "Json", "application/json", bytes)
        val prefix = bytes.copyOf(DebugContentTypeDetector.SNIFF_BYTES)
        assertEquals(
            "json",
            DebugContentTypeDetector.detectPrefix(prefix, truncated = true)?.extension
        )
    }

    @Test
    fun `truncated json-looking text is not forced to json`() {
        val log = "[INFO] started\n".repeat(500)
        val logBytes = log.toByteArray(StandardCharsets.UTF_8)
        assertTrue(logBytes.size > DebugContentTypeDetector.SNIFF_BYTES)
        assertEquals(
            "txt",
            DebugContentTypeDetector.detectPrefix(
                logBytes.copyOf(DebugContentTypeDetector.SNIFF_BYTES),
                truncated = true
            )?.extension
        )

        val template = "{username}\n".repeat(500)
        val templateBytes = template.toByteArray(StandardCharsets.UTF_8)
        assertTrue(templateBytes.size > DebugContentTypeDetector.SNIFF_BYTES)
        assertEquals(
            "txt",
            DebugContentTypeDetector.detectPrefix(
                templateBytes.copyOf(DebugContentTypeDetector.SNIFF_BYTES),
                truncated = true
            )?.extension
        )
    }

    @Test
    fun `truncated xml without closing tag is still xml`() {
        val xml = "<root><payload>" + "x".repeat(5000) + "</payload></root>"
        val bytes = xml.toByteArray(StandardCharsets.UTF_8)
        assertTrue(bytes.size > DebugContentTypeDetector.SNIFF_BYTES)
        assertType("xml", "Xml", "application/xml", bytes)
        assertEquals(
            "xml",
            DebugContentTypeDetector.detectPrefix(
                bytes.copyOf(DebugContentTypeDetector.SNIFF_BYTES),
                truncated = true
            )?.extension
        )
    }

    @Test
    fun `text prefix decodes textual content only`() {
        assertEquals("a=1", DebugContentTypeDetector.textPrefixOf(ascii("a=1")))
        assertEquals(
            "a=1",
            DebugContentTypeDetector.textPrefixOf(
                byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + ascii("a=1")
            )
        )
        assertNull(DebugContentTypeDetector.textPrefixOf(ByteArray(0)))
        assertNull(DebugContentTypeDetector.textPrefixOf(byteArrayOf(0, 1, 2, 3)))
        assertNull(DebugContentTypeDetector.textPrefixOf(byteArrayOf(0xC3.toByte(), 0x28)))

        // 超长文本只取嗅探前缀，裁剪不完整尾字节后仍能解码
        val chinese = "中".repeat(2000).toByteArray(StandardCharsets.UTF_8)
        val prefix = DebugContentTypeDetector.textPrefixOf(chinese)
        assertTrue(prefix != null && prefix.length <= DebugContentTypeDetector.SNIFF_BYTES / 3)
    }

    @Test
    fun `unknown or invalid content returns null`() {
        assertNull(DebugContentTypeDetector.detect(ByteArray(0)))
        assertNull(DebugContentTypeDetector.detect(byteArrayOf(0, 1, 2, 3)))
        // 非法 UTF-8 序列
        assertNull(DebugContentTypeDetector.detect(byteArrayOf(0xC3.toByte(), 0x28)))
        assertNull(DebugContentTypeDetector.detectPrefix(ByteArray(0), truncated = true))
    }

    @Test
    fun `text starting with bm is not mistaken for bmp`() {
        // "BM" 开头但保留字段非 0 的文本按普通文本识别，不误判为 BMP
        assertType("txt", "Txt", "text/plain", ascii("BMW is a great car"))
    }

    @Test
    fun `weak ascii magic in plain text stays text`() {
        assertType("txt", "Txt", "text/plain", ascii("GIF89a is a text header"))
        assertType("txt", "Txt", "text/plain", ascii("ID3 is a metadata field"))
        assertType("txt", "Txt", "text/plain", ascii("BZh is a compressor prefix"))
        assertType("txt", "Txt", "text/plain", ascii("abcdftypisom is plain text"))

        val tarLikeText = ByteArray(512) { 'x'.code.toByte() }
        ascii("ustar").copyInto(tarLikeText, 257)
        assertType("txt", "Txt", "text/plain", tarLikeText)
    }

    @Test
    fun `strict json rejects yaml flow sequences and lenient forms`() {
        assertTrue(DebugContentTypeDetector.isStrictJson("""{"a":1}"""))
        assertTrue(DebugContentTypeDetector.isStrictJson("[1, 2]"))
        assertFalse(DebugContentTypeDetector.isStrictJson("[a, b]"))
        assertFalse(DebugContentTypeDetector.isStrictJson("{'a':1}"))
        assertFalse(DebugContentTypeDetector.isStrictJson("""{"a":1} tail"""))
        assertFalse(DebugContentTypeDetector.isStrictJson("""{"a":1"""))
    }

    private fun assertType(
        extension: String,
        label: String,
        mime: String,
        bytes: ByteArray
    ) {
        val type = DebugContentTypeDetector.detect(bytes)
        assertEquals("extension for ${bytes.size} bytes", extension, type?.extension)
        assertEquals(label, type?.label)
        assertEquals(mime, type?.mime)
    }

    private fun ascii(text: String): ByteArray = text.toByteArray(StandardCharsets.UTF_8)

    private fun pngHeader(): ByteArray = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00
    )

    private fun bmpHeader(): ByteArray = ByteArray(54).also {
        it[0] = 0x42
        it[1] = 0x4D
    }

    private fun riff(kind: String): ByteArray = ByteArray(12).also {
        ascii("RIFF").copyInto(it, 0)
        ascii(kind).copyInto(it, 8)
    }

    private fun ftyp(brand: String): ByteArray = ByteArray(12).also {
        it[3] = 0x18
        ascii("ftyp").copyInto(it, 4)
        ascii(brand).copyInto(it, 8)
    }

    private fun peHeader(): ByteArray = ByteArray(128).also {
        it[0] = 0x4D
        it[1] = 0x5A
        it[0x3C] = 64
        ascii("PE\u0000\u0000").copyInto(it, 64)
    }
}
