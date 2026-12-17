package com.luckyframework.idea.debug.ui

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/**
 * 由内容前缀推断出的文件类型。
 *
 * 仅用于结果展示与保存命名，不改变原始字节，也不保证等同于真实文件名后缀。
 */
internal data class DebugContentType(
    val extension: String,
    val label: String,
    val mime: String
)

/**
 * 二进制结果内容类型探测。
 *
 * 先按常见文件魔数判断图片、文档、压缩包与可执行文件，未命中时按严格 UTF-8 文本
 * 解码并复用 [DebugTextFormatDetector] 识别文本格式；无法识别时返回 null，由调用方
 * 回退为 Binary / .bin。只检查前 [SNIFF_BYTES] 字节，避免大结果整块解码。
 */
internal object DebugContentTypeDetector {

    /** 内容嗅探读取的最大前缀字节数。 */
    const val SNIFF_BYTES = 4096

    /** 探测完整字节数组；内部只检查前 [SNIFF_BYTES] 字节。 */
    fun detect(bytes: ByteArray): DebugContentType? {
        if (bytes.isEmpty()) {
            return null
        }
        val length = minOf(bytes.size, SNIFF_BYTES)
        return detectPrefixBytes(bytes, length, truncated = bytes.size > length)
    }

    /** 探测调用方已经截取好的前缀；[truncated] 表示原内容比该前缀更长。 */
    fun detectPrefix(prefix: ByteArray, truncated: Boolean = false): DebugContentType? {
        if (prefix.isEmpty()) {
            return null
        }
        return detectPrefixBytes(prefix, prefix.size, truncated)
    }

    /**
     * 严格 JSON 校验：不接受宽松解析器允许的未加引号字符串、单引号或尾随内容。
     * 用于区分 `[a, b]` 这类 YAML 流式序列与真正的 JSON 数组。
     */
    fun isStrictJson(text: String): Boolean =
        when (val parsed = parseJsonValue(text, 0, 0)) {
            is JsonPrefixParse.Complete -> onlyJsonWhitespace(text, parsed.next)
            JsonPrefixParse.Incomplete -> false
            JsonPrefixParse.Invalid -> false
        }

    /**
     * 严格解码文本内容前缀，复用文本探测的 UTF-8 与控制字节规则；
     * 内容不是合法文本时返回 null。
     */
    fun textPrefixOf(bytes: ByteArray): String? {
        if (bytes.isEmpty()) {
            return null
        }
        val length = minOf(bytes.size, SNIFF_BYTES)
        return decodeTextPrefix(bytes, length, truncated = bytes.size > length)
    }

    private fun detectPrefixBytes(
        source: ByteArray,
        length: Int,
        truncated: Boolean
    ): DebugContentType? {
        val prefix = BytePrefix(source, length)
        strongBinaryTypeOf(prefix)?.let { return it }
        val text = decodeTextPrefix(source, length, truncated)
        if (text != null) {
            return textTypeOf(text, truncated)
        }
        // GIF / BZh / ID3 / MP4 / TAR 的 ASCII 头也可能是普通文本的前缀，
        // 只有严格文本解码失败后才按这些弱魔数判定。
        return weakAsciiBinaryTypeOf(prefix)
    }

    /**
     * 强魔数：有二进制控制字节或明确结构/版本的头部，优先于文本判定。
     * 文本型文档（PDF/PS/RTF）也放在这里，避免真实文档被当成普通文本。
     */
    private fun strongBinaryTypeOf(p: BytePrefix): DebugContentType? {
        fun type(extension: String, label: String, mime: String): DebugContentType =
            DebugContentType(extension, label, mime)

        // 图片：PNG / JPEG / BMP / WebP / TIFF / ICO / HEIC / AVIF
        if (p.startsWith(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)) {
            return type("png", "PNG", "image/png")
        }
        if (p.startsWith(0xFF, 0xD8, 0xFF)) {
            return type("jpg", "JPG", "image/jpeg")
        }
        // BMP 头部至少 14 字节，且保留字段（6..9）为 0，避免把 "BMW..." 之类的文本误认成图片
        if (p.length >= 14 && p.startsWith(0x42, 0x4D) &&
            (6..9).all { p.byteAt(it) == 0 }
        ) {
            return type("bmp", "BMP", "image/bmp")
        }
        if (p.length >= 12 && p.asciiAt(0, "RIFF") && p.asciiAt(8, "WEBP")) {
            return type("webp", "WEBP", "image/webp")
        }
        if (p.startsWith(0x49, 0x49, 0x2A, 0x00) || p.startsWith(0x4D, 0x4D, 0x00, 0x2A)) {
            return type("tiff", "TIFF", "image/tiff")
        }
        if (p.startsWith(0x00, 0x00, 0x01, 0x00)) {
            return type("ico", "ICO", "image/x-icon")
        }
        if (p.length >= 12 && p.asciiAt(4, "ftyp")) {
            if (p.asciiAt(8, "heic") || p.asciiAt(8, "heix") || p.asciiAt(8, "hevc") ||
                p.asciiAt(8, "mif1") || p.asciiAt(8, "msf1")
            ) {
                return type("heic", "HEIC", "image/heic")
            }
            if (p.asciiAt(8, "avif") || p.asciiAt(8, "avis")) {
                return type("avif", "AVIF", "image/avif")
            }
        }

        // Office 复合文档（doc/xls/ppt）
        if (p.startsWith(0xD0, 0xCF, 0x11, 0xE0)) {
            return type("ole", "OLE", "application/x-ole-storage")
        }

        // 文档：PDF / PostScript / RTF
        if (p.startsWith(0x25, 0x50, 0x44, 0x46, 0x2D)) {
            return type("pdf", "PDF", "application/pdf")
        }
        if (p.startsWith(0x25, 0x21, 0x50, 0x53)) {
            return type("ps", "PS", "application/postscript")
        }
        if (p.asciiAt(0, "{\\rtf")) {
            return type("rtf", "RTF", "application/rtf")
        }

        // 压缩与归档：ZIP / GZIP / XZ / 7z / RAR（BZIP2/TAR 的 ASCII 头较弱，放到文本之后）
        if (p.startsWith(0x50, 0x4B, 0x03, 0x04) ||
            p.startsWith(0x50, 0x4B, 0x05, 0x06) ||
            p.startsWith(0x50, 0x4B, 0x07, 0x08)
        ) {
            return type("zip", "ZIP", "application/zip")
        }
        if (p.startsWith(0x1F, 0x8B)) {
            return type("gz", "GZ", "application/gzip")
        }
        if (p.startsWith(0xFD, 0x37, 0x7A, 0x58, 0x5A, 0x00)) {
            return type("xz", "XZ", "application/x-xz")
        }
        if (p.startsWith(0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C)) {
            return type("7z", "7Z", "application/x-7z-compressed")
        }
        if (p.startsWith(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07)) {
            return type("rar", "RAR", "application/vnd.rar")
        }

        // 音视频：WAV / AVI / MP3 帧头（ID3 与 MP4/MOV 的 ASCII 头较弱，放到文本之后）
        if (p.length >= 12 && p.asciiAt(0, "RIFF") && p.asciiAt(8, "WAVE")) {
            return type("wav", "WAV", "audio/wav")
        }
        if (p.length >= 12 && p.asciiAt(0, "RIFF") && p.asciiAt(8, "AVI ")) {
            return type("avi", "AVI", "video/x-msvideo")
        }
        if (p.startsWith(0xFF, 0xFB)) {
            return type("mp3", "MP3", "audio/mpeg")
        }

        // 可执行文件与数据文件：ELF / PE / Java Class / SQLite
        if (p.startsWith(0x7F, 0x45, 0x4C, 0x46)) {
            return type("elf", "ELF", "application/x-executable")
        }
        if (p.asciiAt(0, "MZ") && p.length >= 64) {
            val peOffset = p.int32Le(0x3C)
            if (peOffset >= 0 && peOffset <= p.length - 4 && p.asciiAt(peOffset, "PE\u0000\u0000")) {
                return type("exe", "EXE", "application/vnd.microsoft.portable-executable")
            }
        }
        if (p.startsWith(0xCA, 0xFE, 0xBA, 0xBE)) {
            return type("class", "CLASS", "application/java-vm")
        }
        if (p.asciiAt(0, "SQLite format 3\u0000")) {
            return type("sqlite", "SQLITE", "application/vnd.sqlite3")
        }
        return null
    }

    /**
     * 弱 ASCII 魔数：普通文本也可能以这些字符开头，必须等严格文本解码失败后再判定。
     */
    private fun weakAsciiBinaryTypeOf(p: BytePrefix): DebugContentType? {
        fun type(extension: String, label: String, mime: String): DebugContentType =
            DebugContentType(extension, label, mime)

        if (p.asciiAt(0, "GIF87a") || p.asciiAt(0, "GIF89a")) {
            return type("gif", "GIF", "image/gif")
        }
        if (p.length >= 4 && p.asciiAt(0, "BZh")) {
            val level = p.byteAt(3)
            if (level in '1'.code..'9'.code) {
                return type("bz2", "BZ2", "application/x-bzip2")
            }
        }
        if (p.length >= 5 && p.asciiAt(0, "ID3")) {
            val version = p.byteAt(3)
            val revision = p.byteAt(4)
            if (version in 2..4 && revision == 0) {
                return type("mp3", "MP3", "audio/mpeg")
            }
        }
        if (p.length >= 12 && p.asciiAt(4, "ftyp")) {
            if (p.asciiAt(8, "qt  ")) {
                return type("mov", "MOV", "video/quicktime")
            }
            return type("mp4", "MP4", "video/mp4")
        }
        if (p.length >= 262 && p.asciiAt(257, "ustar")) {
            return type("tar", "TAR", "application/x-tar")
        }
        return null
    }

    /** 前缀字节的只读视图，避免每个魔数判断都重复写边界检查。 */
    private class BytePrefix(private val bytes: ByteArray, val length: Int) {
        fun startsWith(vararg prefix: Int): Boolean {
            if (length < prefix.size) {
                return false
            }
            return prefix.indices.all { byteAt(it) == prefix[it] }
        }

        fun asciiAt(offset: Int, text: String): Boolean {
            if (offset < 0 || offset > length || text.length > length - offset) {
                return false
            }
            for (i in text.indices) {
                if (byteAt(offset + i) != text[i].code) {
                    return false
                }
            }
            return true
        }

        fun byteAt(index: Int): Int = bytes[index].toInt() and 0xFF

        fun int32Le(offset: Int): Int =
            byteAt(offset) or
                (byteAt(offset + 1) shl 8) or
                (byteAt(offset + 2) shl 16) or
                (byteAt(offset + 3) shl 24)
    }

    /**
     * 严格 UTF-8 解码文本前缀；截断前缀末尾落在多字节字符中间时先裁掉不完整尾字节，
     * 避免大文本因嗅探截断被误判成二进制。
     */
    private fun decodeTextPrefix(source: ByteArray, length: Int, truncated: Boolean): String? {
        var start = 0
        // UTF-8 BOM 只影响文本格式识别，不参与魔数判断
        if (length >= 3 &&
            (source[0].toInt() and 0xFF) == 0xEF &&
            (source[1].toInt() and 0xFF) == 0xBB &&
            (source[2].toInt() and 0xFF) == 0xBF
        ) {
            start = 3
        }
        var end = length
        if (truncated) {
            end = trimIncompleteUtf8Tail(source, start, end)
        }
        if (end <= start) {
            // 只有 UTF-8 BOM 也是合法文本（显示层会得到空白正文），不能回退成 Binary。
            return if (start == 3 && length == 3) "" else null
        }
        val decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val text = runCatching {
            decoder.decode(ByteBuffer.wrap(source, start, end - start)).toString()
        }.getOrNull() ?: return null
        return text.takeIf { value ->
            value.all { it == '\n' || it == '\r' || it == '\t' || it >= ' ' }
        }
    }

    /** 前缀被截断时，裁掉末尾不完整的 UTF-8 多字节序列。 */
    private fun trimIncompleteUtf8Tail(bytes: ByteArray, start: Int, end: Int): Int {
        var index = end - 1
        var continuation = 0
        while (index >= start && continuation < 3 && (bytes[index].toInt() and 0xC0) == 0x80) {
            index--
            continuation++
        }
        if (index < start) {
            return end
        }
        val lead = bytes[index].toInt() and 0xFF
        val expected = when {
            lead and 0x80 == 0 -> 1
            lead and 0xE0 == 0xC0 -> 2
            lead and 0xF0 == 0xE0 -> 3
            lead and 0xF8 == 0xF0 -> 4
            else -> return end
        }
        return if (end - index < expected) index else end
    }

    private fun textTypeOf(text: String, truncated: Boolean): DebugContentType {
        val trimmed = text.trimStart()
        val startsJson = trimmed.startsWith("{") || trimmed.startsWith("[")
        val detected = DebugTextFormatDetector.detect("binary", text)
        val format = when {
            truncated && startsJson -> {
                if (looksLikeTruncatedJson(text)) {
                    DebugTextFormat.JSON
                } else {
                    // 普通日志常以 "[" 开头；不能因为前缀截断就无条件当 JSON。
                    detected.takeUnless { it == DebugTextFormat.JSON } ?: DebugTextFormat.TEXT
                }
            }

            // 截断的 XML 前缀通常还没有闭合标签，补一个只检查开头标签的判定。
            truncated && detected == DebugTextFormat.TEXT && looksLikeXmlPrefix(trimmed) ->
                DebugTextFormat.XML

            else -> detected
        }
        return when (format) {
            DebugTextFormat.JSON -> DebugContentType("json", "Json", "application/json")
            DebugTextFormat.XML -> DebugContentType("xml", "Xml", "application/xml")
            DebugTextFormat.HTML -> DebugContentType("html", "Html", "text/html")
            DebugTextFormat.MARKDOWN -> DebugContentType("md", "Markdown", "text/markdown")
            DebugTextFormat.YAML -> DebugContentType("yaml", "Yaml", "application/yaml")
            DebugTextFormat.PROPERTIES ->
                DebugContentType("properties", "Properties", "text/x-java-properties")
            DebugTextFormat.JAVA -> DebugContentType("java", "Java", "text/x-java-source")
            DebugTextFormat.SQL -> DebugContentType("sql", "Sql", "application/sql")
            DebugTextFormat.TEXT -> DebugContentType("txt", "Txt", "text/plain")
        }
    }

    /**
     * 判断文本是否是“尚未结束但结构合法”的 JSON 前缀。
     *
     * 不使用宽松解析器：`[INFO]`、`[2026-12-14 ...]`、`{username}` 都必须被拒绝，
     * 否则截断的大日志会被误标成 JSON。
     */
    private fun looksLikeTruncatedJson(text: String): Boolean =
        when (val parsed = parseJsonValue(text, 0, 0)) {
            is JsonPrefixParse.Complete -> onlyJsonWhitespace(text, parsed.next)
            JsonPrefixParse.Incomplete -> true
            JsonPrefixParse.Invalid -> false
        }

    private fun parseJsonValue(text: String, start: Int, depth: Int): JsonPrefixParse {
        val pos = skipJsonWhitespace(text, start)
        if (pos >= text.length) {
            return JsonPrefixParse.Incomplete
        }
        if (depth > MAX_JSON_DEPTH) {
            return JsonPrefixParse.Invalid
        }
        return when (val ch = text[pos]) {
            '{' -> parseJsonObject(text, pos + 1, depth + 1)
            '[' -> parseJsonArray(text, pos + 1, depth + 1)
            '"' -> parseJsonString(text, pos + 1)
            't' -> parseJsonLiteral(text, pos, "true")
            'f' -> parseJsonLiteral(text, pos, "false")
            'n' -> parseJsonLiteral(text, pos, "null")
            else -> if (ch == '-' || ch.isDigit()) parseJsonNumber(text, pos) else JsonPrefixParse.Invalid
        }
    }

    private fun parseJsonObject(text: String, start: Int, depth: Int): JsonPrefixParse {
        var pos = skipJsonWhitespace(text, start)
        if (pos >= text.length) {
            return JsonPrefixParse.Incomplete
        }
        if (text[pos] == '}') {
            return JsonPrefixParse.Complete(pos + 1)
        }
        while (true) {
            pos = skipJsonWhitespace(text, pos)
            if (pos >= text.length) {
                return JsonPrefixParse.Incomplete
            }
            if (text[pos] != '"') {
                return JsonPrefixParse.Invalid
            }
            when (val key = parseJsonString(text, pos + 1)) {
                is JsonPrefixParse.Complete -> pos = key.next
                JsonPrefixParse.Incomplete -> return JsonPrefixParse.Incomplete
                JsonPrefixParse.Invalid -> return JsonPrefixParse.Invalid
            }
            pos = skipJsonWhitespace(text, pos)
            if (pos >= text.length) {
                return JsonPrefixParse.Incomplete
            }
            if (text[pos] != ':') {
                return JsonPrefixParse.Invalid
            }
            when (val value = parseJsonValue(text, pos + 1, depth)) {
                is JsonPrefixParse.Complete -> pos = value.next
                JsonPrefixParse.Incomplete -> return JsonPrefixParse.Incomplete
                JsonPrefixParse.Invalid -> return JsonPrefixParse.Invalid
            }
            pos = skipJsonWhitespace(text, pos)
            if (pos >= text.length) {
                return JsonPrefixParse.Incomplete
            }
            when (text[pos]) {
                '}' -> return JsonPrefixParse.Complete(pos + 1)
                ',' -> pos++
                else -> return JsonPrefixParse.Invalid
            }
        }
    }

    private fun parseJsonArray(text: String, start: Int, depth: Int): JsonPrefixParse {
        var pos = skipJsonWhitespace(text, start)
        if (pos >= text.length) {
            return JsonPrefixParse.Incomplete
        }
        if (text[pos] == ']') {
            return JsonPrefixParse.Complete(pos + 1)
        }
        while (true) {
            when (val value = parseJsonValue(text, pos, depth)) {
                is JsonPrefixParse.Complete -> pos = value.next
                JsonPrefixParse.Incomplete -> return JsonPrefixParse.Incomplete
                JsonPrefixParse.Invalid -> return JsonPrefixParse.Invalid
            }
            pos = skipJsonWhitespace(text, pos)
            if (pos >= text.length) {
                return JsonPrefixParse.Incomplete
            }
            when (text[pos]) {
                ']' -> return JsonPrefixParse.Complete(pos + 1)
                ',' -> pos++
                else -> return JsonPrefixParse.Invalid
            }
        }
    }

    private fun parseJsonString(text: String, start: Int): JsonPrefixParse {
        var pos = start
        while (pos < text.length) {
            when (val ch = text[pos]) {
                '"' -> return JsonPrefixParse.Complete(pos + 1)
                '\\' -> {
                    pos++
                    if (pos >= text.length) {
                        return JsonPrefixParse.Incomplete
                    }
                    when (text[pos]) {
                        '"', '\\', '/', 'b', 'f', 'n', 'r', 't' -> pos++
                        'u' -> {
                            pos++
                            repeat(4) {
                                if (pos >= text.length) {
                                    return JsonPrefixParse.Incomplete
                                }
                                if (!isJsonHexDigit(text[pos])) {
                                    return JsonPrefixParse.Invalid
                                }
                                pos++
                            }
                        }

                        else -> return JsonPrefixParse.Invalid
                    }
                }

                else -> {
                    if (ch.code < 0x20) {
                        return JsonPrefixParse.Invalid
                    }
                    pos++
                }
            }
        }
        return JsonPrefixParse.Incomplete
    }

    private fun parseJsonLiteral(text: String, start: Int, literal: String): JsonPrefixParse {
        for (i in literal.indices) {
            val pos = start + i
            if (pos >= text.length) {
                return JsonPrefixParse.Incomplete
            }
            if (text[pos] != literal[i]) {
                return JsonPrefixParse.Invalid
            }
        }
        return JsonPrefixParse.Complete(start + literal.length)
    }

    private fun parseJsonNumber(text: String, start: Int): JsonPrefixParse {
        var pos = start
        if (text[pos] == '-') {
            pos++
            if (pos >= text.length) {
                return JsonPrefixParse.Incomplete
            }
        }
        when {
            text[pos] == '0' -> {
                pos++
                if (pos < text.length && text[pos].isDigit()) {
                    return JsonPrefixParse.Invalid
                }
            }

            text[pos] in '1'..'9' -> {
                pos++
                while (pos < text.length && text[pos].isDigit()) {
                    pos++
                }
            }

            else -> return JsonPrefixParse.Invalid
        }
        if (pos < text.length && text[pos] == '.') {
            pos++
            if (pos >= text.length) {
                return JsonPrefixParse.Incomplete
            }
            if (!text[pos].isDigit()) {
                return JsonPrefixParse.Invalid
            }
            while (pos < text.length && text[pos].isDigit()) {
                pos++
            }
        }
        if (pos < text.length && (text[pos] == 'e' || text[pos] == 'E')) {
            pos++
            if (pos < text.length && (text[pos] == '+' || text[pos] == '-')) {
                pos++
            }
            if (pos >= text.length) {
                return JsonPrefixParse.Incomplete
            }
            if (!text[pos].isDigit()) {
                return JsonPrefixParse.Invalid
            }
            while (pos < text.length && text[pos].isDigit()) {
                pos++
            }
        }
        return JsonPrefixParse.Complete(pos)
    }

    private fun skipJsonWhitespace(text: String, start: Int): Int {
        var pos = start
        while (pos < text.length && text[pos] in JSON_WHITESPACE) {
            pos++
        }
        return pos
    }

    private fun onlyJsonWhitespace(text: String, start: Int): Boolean =
        skipJsonWhitespace(text, start) == text.length

    private fun isJsonHexDigit(ch: Char): Boolean =
        ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F'

    /** 截断 XML 的开头标签判定：跳过前导注释，要求能读到完整的开始标签。 */
    private fun looksLikeXmlPrefix(text: String): Boolean {
        var head = text.trimStart()
        while (head.startsWith("<!--")) {
            val end = head.indexOf("-->")
            if (end < 0) {
                return false
            }
            head = head.substring(end + 3).trimStart()
        }
        if (!head.startsWith("<") || head.startsWith("</") ||
            head.startsWith("<!") || head.startsWith("<?")
        ) {
            return false
        }
        val match = XML_TAG.find(head) ?: return false
        val tagName = match.groupValues[1]
        val tagEnd = head.indexOf('>', match.range.last + 1)
        if (tagEnd < 0) {
            return false
        }
        // 单字母标签更像 Java 泛型文本（如 "<T> ..."），要求后面还有标签才认。
        return tagName.length >= 2 || head.indexOf('<', tagEnd + 1) >= 0
    }

    private const val MAX_JSON_DEPTH = 64

    private val JSON_WHITESPACE = setOf(' ', '\t', '\n', '\r')

    private val XML_TAG = Regex("""<([A-Za-z_][A-Za-z0-9_.:-]*)""")

    private sealed interface JsonPrefixParse {
        data class Complete(val next: Int) : JsonPrefixParse
        object Incomplete : JsonPrefixParse
        object Invalid : JsonPrefixParse
    }
}
