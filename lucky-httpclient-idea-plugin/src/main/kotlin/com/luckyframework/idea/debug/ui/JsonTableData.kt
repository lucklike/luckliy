package com.luckyframework.idea.debug.ui

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * JSON 结果的表格投影。
 *
 * 只负责「JSON 值 → 行/列文本」，不依赖 IDE 平台：
 * 表格面板拿到的就是纯字符串，单元格里的嵌套结构显示为紧凑 JSON。
 */
internal data class JsonTableData(
    /** 表头；对象取其字段，标量数组只有一列 `Value`。 */
    val columns: List<String>,
    /** 行数据；每行与 [columns] 对齐，缺失字段为空串。 */
    val rows: List<List<String>>
)

/**
 * JSON 转表格的规则（与 JSON 的结构层级一一对应）：
 *
 * - 根是对象（Map）：对象本身作为一行，字段即列，不再展开 `records` 之类的数组字段；
 * - 根是对象数组（List）：每个元素一行，列是所有元素字段的并集；
 * - 数组元素是对象时同样展开为多行，标量/混合数组则单列 `Value` 每元素一行；
 * - 某一列的值是对象或数组时，该单元格直接显示对应值的紧凑 JSON 字符串。
 *
 * 字符串值去掉 JSON 引号直接展示；null 显示为空串。
 * 解析失败返回 null，调用方保持原视图。
 */
internal object JsonTableBuilder {

    /** 标量数组/混合数组的列名。 */
    const val VALUE_COLUMN = "Value"

    /** 列数上限：与表达式补全模型的字段上限一致，避免超宽对象把表格撑爆。 */
    private const val MAX_COLUMNS = 200

    fun build(body: String): JsonTableData? {
        val root = runCatching { JsonParser.parseString(body) }.getOrNull() ?: return null
        return when {
            root.isJsonArray -> arrayTable(root.asJsonArray)
            root.isJsonObject -> objectTable(root.asJsonObject)
            // 根是 null：没有可展示的结构
            root.isJsonNull -> null
            else -> JsonTableData(listOf(VALUE_COLUMN), listOf(listOf(cellText(root))))
        }
    }

    /**
     * 根对象：对象自身当成一行，字段即列。
     *
     * 不识别 `records`/`rows` 等字段做行集展开，保证表格行数与 JSON 的最外层结构一致。
     */
    private fun objectTable(obj: JsonObject): JsonTableData {
        val columns = obj.keySet().take(MAX_COLUMNS)
        // 空对象没有列可展示：不给行数据，交给表格的空文本提示
        val dataRows = if (columns.isEmpty()) emptyList() else listOf(columns.map { cellText(obj.get(it)) })
        return JsonTableData(columns, dataRows)
    }

    /** 根数组：对象元素按列展开，其余（标量/混合）退化为单列值列表。 */
    private fun arrayTable(array: JsonArray): JsonTableData {
        if (array.size() > 0 && array.all { it.isJsonObject || it.isJsonNull }) {
            return objectRowsTable(array)
        }
        return JsonTableData(listOf(VALUE_COLUMN), array.map { listOf(cellText(it)) })
    }

    /** 对象行集合：列取所有对象字段的并集，null 元素占一行空值。 */
    private fun objectRowsTable(array: JsonArray): JsonTableData {
        val objects = array.mapNotNull { if (it.isJsonObject) it.asJsonObject else null }
        val columns = LinkedHashSet<String>()
        for (obj in objects) {
            for (key in obj.keySet()) {
                if (columns.size >= MAX_COLUMNS) {
                    break
                }
                columns.add(key)
            }
            if (columns.size >= MAX_COLUMNS) {
                break
            }
        }
        val header = columns.toList()
        val rows = array.map { element ->
            val obj = element as? JsonObject
            header.map { key -> cellText(obj?.get(key)) }
        }
        return JsonTableData(header, rows)
    }

    /** 单元格文本：字符串去掉引号，嵌套结构用紧凑 JSON，null 为空串。 */
    private fun cellText(element: JsonElement?): String = when {
        element == null || element.isJsonNull -> ""
        element.isJsonPrimitive -> element.asJsonPrimitive.asString
        else -> element.toString()
    }
}
