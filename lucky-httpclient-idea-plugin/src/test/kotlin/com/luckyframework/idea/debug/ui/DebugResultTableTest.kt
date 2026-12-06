package com.luckyframework.idea.debug.ui

import com.intellij.icons.AllIcons
import com.intellij.json.highlighting.JsonSyntaxHighlighterFactory
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.EditorFontType
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.ui.JBColor
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.luckyframework.idea.debug.expr.ResultExpressionEvaluator
import com.luckyframework.idea.debug.expr.ResultExpressionOutcome
import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import java.awt.event.ActionEvent
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import javax.swing.JLabel
import javax.swing.JMenuItem
import javax.swing.JPopupMenu
import javax.swing.JTable
import javax.swing.SwingUtilities

/**
 * Result 页的表格视图：入口只在 JSON 结果出现，
 * 左侧行号吸边、展示行/列，再次点击回到源码。
 */
class DebugResultTableTest : BasePlatformTestCase() {

    private val json = """
        [
          {
            "id": 5,
            "projectName": "a"
          },
          {
            "id": 15,
            "projectName": "b"
          }
        ]
    """.trimIndent()

    fun `test json result switches to table and back`() {
        val view = createView()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                view.showSuccess("demo.PageResult", "json", json, 3)
                assertTrue("JSON 结果应提供表格入口", view.tableAvailableForTest())
                assertFalse(view.tableModeForTest())

                view.toggleTableForTest()
                assertTrue("点击后应停在表格视图", view.tableModeForTest())
                assertEquals(
                    listOf("id", "projectName"),
                    view.tablePanelForTest().headersForTest()
                )
                assertEquals(
                    listOf(listOf("5", "a"), listOf("15", "b")),
                    view.tablePanelForTest().rowsForTest()
                )
                // 行号固定在滚动面板的 row header 中，横向滚动不跟随
                assertEquals(listOf("1", "2"), view.tablePanelForTest().rowNumbersForTest())
                val panel = view.tablePanelForTest()
                assertSame(
                    "行号应作为 row header 吸在左侧",
                    panel.rowHeaderTableForTest(),
                    panel.scrollPaneForTest().rowHeader?.view
                )
                // 表格只读；表格视图下复制仍拿 JSON 正文
                val table = panel.tableForTest()
                assertFalse(table.model.isCellEditable(0, 0))
                assertTrue(view.textForTest().contains("\"id\": 5"))

                // 数据行用正常前景色，只有行号列用灰色
                val dataCell = table.getCellRenderer(0, 0).getTableCellRendererComponent(
                    table, table.getValueAt(0, 0), false, false, 0, 0
                ) as JLabel
                assertEquals(JBColor.foreground(), dataCell.foreground)
                // 表格字体与 JSON 源码编辑器一致：切换视图不跳字体
                // （实际渲染字体是带回退的组合字体，比较族名/字号/字形）
                val editorFont = EditorColorsManager.getInstance().globalScheme
                    .getFont(EditorFontType.PLAIN)
                assertEquals("表格字体族应与编辑器一致", editorFont.family, table.font.family)
                assertEquals("表格字号应与编辑器一致", editorFont.size, table.font.size)
                assertEquals("表格字形应与编辑器一致", editorFont.style, table.font.style)
                assertEquals(table.font, dataCell.font)
                val rowTable = panel.rowHeaderTableForTest()
                val rowNumberCell = rowTable.getCellRenderer(0, 0).getTableCellRendererComponent(
                    rowTable, rowTable.getValueAt(0, 0), false, false, 0, 0
                ) as JLabel
                assertEquals(UIUtil.getLabelDisabledForeground(), rowNumberCell.foreground)
                // 表头：整条纯色背景（无逐单元格底色/边框），行号表头留空
                val headerCell = table.tableHeader.defaultRenderer.getTableCellRendererComponent(
                    table, "id", false, false, 0, 0
                ) as JLabel
                assertEquals(UIUtil.getPanelBackground(), headerCell.background)
                assertEquals(UIUtil.getPanelBackground(), table.tableHeader.background)
                // 数据区与行号区也用动态主题色：亮色主题下不能残留编辑器深色背景
                assertTrue("表格数据区背景应为动态主题色", table.background is JBColor)
                assertTrue(
                    "行号区背景应为动态主题色",
                    panel.rowHeaderTableForTest().background is JBColor
                )

                view.toggleTableForTest()
                assertTrue("再次点击回到 JSON 编辑器", view.jsonModeForTest())
                assertFalse(view.tableModeForTest())
            }
        } finally {
            disposeView(view)
        }
    }

    fun `test chinese cells keep the whole table on one font`() {
        val view = createView()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                view.showSuccess("demo.Row", "json", """[{"name":"中文数据","id":1}]""", 2)
                view.toggleTableForTest()

                val panel = view.tablePanelForTest()
                val table = panel.tableForTest()
                fun cellFont(row: Int, column: Int): java.awt.Font = (
                    table.getCellRenderer(row, column).getTableCellRendererComponent(
                        table, table.getValueAt(row, column), false, false, row, column
                    ) as JLabel
                    ).font
                val chineseFont = cellFont(0, 0)
                assertTrue("中文单元格不能显示成方框", chineseFont.canDisplay('中'))
                // 数据区、行号统一使用编辑器字体；表头改用平台表头字体（DataGrip 风格）
                assertEquals("ASCII 单元格与中文单元格字体一致", chineseFont, cellFont(0, 1))
                assertEquals(panel.headerFontForTest(), table.tableHeader.font)
                assertTrue("表头中文不能显示成方框", table.tableHeader.font.canDisplay('中'))
                assertEquals(chineseFont, panel.rowHeaderTableForTest().font)
                assertEquals(chineseFont, table.font)
            }
        } finally {
            disposeView(view)
        }
    }

    fun `test header uses datagrip style icons and platform font`() {
        val view = createView()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                view.showSuccess("demo.PageResult", "json", json, 3)
                view.toggleTableForTest()
                val panel = view.tablePanelForTest()
                val table = panel.tableForTest()

                // id 列用主键图标，其余列用通用数据列图标
                assertSame(AllIcons.Nodes.FieldPK, headerCell(table, 0).icon)
                assertSame(AllIcons.Nodes.DataColumn, headerCell(table, 1).icon)
                // 表头不再跟随数据区编辑器字体，使用平台表头 UI 字体
                assertEquals(panel.headerFontForTest(), table.tableHeader.font)
            }
        } finally {
            disposeView(view)
        }
    }

    fun `test long cell shows full text on hover`() {
        val long = "x".repeat(80)
        val view = createView()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                view.showSuccess("demo.Row", "json", """[{"description":"$long"}]""", 2)
                view.toggleTableForTest()

                val table = view.tablePanelForTest().tableForTest()
                val renderer = table.getCellRenderer(0, 0)
                val rendered = renderer.getTableCellRendererComponent(
                    table, table.getValueAt(0, 0), false, false, 0, 0
                ) as JLabel
                assertEquals("超长单元格应提供完整文本的悬停提示", long, rendered.toolTipText)
            }
        } finally {
            disposeView(view)
        }
    }

    fun `test meta row follows the ide theme`() {
        val view = createView()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                view.showSuccess("demo.PageResult", "json", json, 3)
                // 亮色主题下元信息行不能沿用编辑器配色方案里的深色背景
                assertTrue("元信息行背景应为动态主题色", view.metaBackgroundForTest() is JBColor)
                // 数据类型下拉与当前类型文字同样跟随主题，不能是编辑器背景
                assertTrue("类型下拉背景应为动态主题色", view.kindComboBackgroundForTest() is JBColor)
                assertTrue("类型文字底色应为动态主题色", view.kindFoldedBackgroundForTest() is JBColor)
            }
        } finally {
            disposeView(view)
        }
    }

    fun `test table entry hidden for non json results`() {
        val view = createView()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                view.showSuccess("java.lang.String", "text", "hello", 1)
                assertFalse(view.tableAvailableForTest())

                view.showFailure("ERROR demo", "boom", 2)
                assertFalse(view.tableAvailableForTest())

                view.showLoading("Invoking method…")
                assertFalse(view.tableAvailableForTest())
            }
        } finally {
            disposeView(view)
        }
    }

    fun `test new json result keeps table view`() {
        val view = createView()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                view.showSuccess("demo.PageResult", "json", json, 3)
                view.toggleTableForTest()
                assertTrue(view.tableModeForTest())

                view.showSuccess("demo.PageResult", "json", """[{"id": 7}]""", 2)
                assertTrue("新 JSON 结果沿用表格展示", view.tableModeForTest())
                assertEquals(listOf("id"), view.tablePanelForTest().headersForTest())
                assertEquals(listOf(listOf("7")), view.tablePanelForTest().rowsForTest())
            }
        } finally {
            disposeView(view)
        }
    }

    fun `test table view survives expression evaluation and rollback`() {
        val filtered = """[{"id": 15, "projectName": "b"}]"""
        val evaluator = ResultExpressionEvaluator { _, _, _ ->
            ResultExpressionOutcome.success(filtered)
        }
        val view = createView(evaluator)
        try {
            ApplicationManager.getApplication().invokeAndWait {
                view.showSuccess("demo.PageResult", "json", json, 3)
                view.toggleTableForTest()
                assertTrue(view.tableModeForTest())
            }

            // 执行 SpEL 表达式：表格按表达式结果重建
            ApplicationManager.getApplication().invokeAndWait {
                view.setExpressionInputForTest("#root.records.?[#this.id > 10]")
                view.submitExpressionForTest()
            }
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            ApplicationManager.getApplication().invokeAndWait {
                assertTrue("执行表达式后仍停在表格视图", view.tableModeForTest())
                assertEquals(listOf("id", "projectName"), view.tablePanelForTest().headersForTest())
                assertEquals(listOf(listOf("15", "b")), view.tablePanelForTest().rowsForTest())
            }

            // 双击最后一条胶囊：结果回退到原始 JSON，表格继续展示
            ApplicationManager.getApplication().invokeAndWait {
                view.doubleClickExpressionPillForTest(0)
                assertTrue("编辑胶囊回退结果后仍是表格", view.tableModeForTest())
                assertEquals(2, view.tablePanelForTest().rowsForTest().size)
                assertEquals(
                    "取回的表达式回填输入框等待修改",
                    "#root.records.?[#this.id > 10]",
                    view.expressionInputForTest()
                )
            }

            // 重新提交并移除最后一条：两个方向都保持表格
            ApplicationManager.getApplication().invokeAndWait { view.submitExpressionForTest() }
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            ApplicationManager.getApplication().invokeAndWait {
                assertTrue(view.tableModeForTest())
                assertEquals(listOf(listOf("15", "b")), view.tablePanelForTest().rowsForTest())

                view.removeLastExpressionForTest()
                assertTrue("移除最后一条表达式后仍是表格", view.tableModeForTest())
                assertEquals("回退后重新展示原始结果的两行", 2, view.tablePanelForTest().rowsForTest().size)
            }
        } finally {
            disposeView(view)
        }
    }

    fun `test manual table toggle off returns to json source`() {
        val view = createView()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                view.showSuccess("demo.PageResult", "json", json, 3)
                view.toggleTableForTest()
                assertTrue(view.tableModeForTest())

                view.toggleTableForTest()
                assertTrue("手动关闭表格回到 JSON 源码", view.jsonModeForTest())
                assertFalse(view.tableModeForTest())
            }
        } finally {
            disposeView(view)
        }
    }

    fun `test context menus copy cell row and column`() {
        val view = createView()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                view.showSuccess("demo.PageResult", "json", json, 3)
                view.toggleTableForTest()
                val panel = view.tablePanelForTest()

                val cellMenu = panel.cellPopupForTest(1, 1)
                assertEquals(listOf("Copy Cell"), menuTexts(cellMenu))
                clickMenuItem(cellMenu, "Copy Cell")
                assertEquals("b", panel.lastCopiedTextForTest())

                val rowMenu = panel.rowPopupForTest(0)
                assertEquals(listOf("Copy Row"), menuTexts(rowMenu))
                clickMenuItem(rowMenu, "Copy Row")
                assertEquals("5\ta", panel.lastCopiedTextForTest())

                val headerMenu = panel.headerPopupForTest(1)
                assertEquals(listOf("Copy Column", "Copy Column Name"), menuTexts(headerMenu))
                clickMenuItem(headerMenu, "Copy Column Name")
                assertEquals("projectName", panel.lastCopiedTextForTest())
                clickMenuItem(headerMenu, "Copy Column")
                assertEquals("a\nb", panel.lastCopiedTextForTest())

                // 菜单项悬浮效果：移入高亮（armed），移出恢复
                val copyItem = headerMenu.components.filterIsInstance<JMenuItem>().first()
                copyItem.dispatchEvent(
                    MouseEvent(
                        copyItem, MouseEvent.MOUSE_ENTERED, System.currentTimeMillis(),
                        0, 1, 1, 0, false
                    )
                )
                assertTrue("鼠标悬停菜单项应高亮", copyItem.isArmed)
                copyItem.dispatchEvent(
                    MouseEvent(
                        copyItem, MouseEvent.MOUSE_EXITED, System.currentTimeMillis(),
                        0, -1, -1, 0, false
                    )
                )
                assertFalse("鼠标移出后应恢复普通状态", copyItem.isArmed)
            }
        } finally {
            disposeView(view)
        }
    }

    fun `test header icons support multi column sorting`() {
        val view = createView()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                view.showSuccess(
                    "demo.PageResult",
                    "json",
                    """[{"id":2,"name":"b"},{"id":1,"name":"b"},{"id":1,"name":"a"}]""",
                    3
                )
                view.toggleTableForTest()
                val panel = view.tablePanelForTest()

                // 点击 id 列上三角：按数值升序（数字列不按字符串比较）
                panel.sortByForTest(0, true)
                assertEquals(
                    listOf(listOf("1", "b"), listOf("1", "a"), listOf("2", "b")),
                    panel.rowsForTest()
                )
                assertEquals(listOf(0 to true), panel.sortKeysForTest())

                // 再点 name 列上三角：追加为次级排序键
                panel.sortByForTest(1, true)
                assertEquals(
                    listOf(listOf("1", "a"), listOf("1", "b"), listOf("2", "b")),
                    panel.rowsForTest()
                )
                assertEquals(listOf(0 to true, 1 to true), panel.sortKeysForTest())

                // 已排序列改点下三角：更新为降序，其余键保持
                panel.sortByForTest(0, false)
                assertEquals(
                    listOf(listOf("2", "b"), listOf("1", "a"), listOf("1", "b")),
                    panel.rowsForTest()
                )
                assertEquals(listOf(0 to false, 1 to true), panel.sortKeysForTest())

                // 以相同方向再次点击：移除该列，只保留 id 降序
                panel.sortByForTest(1, true)
                assertEquals(
                    listOf(listOf("2", "b"), listOf("1", "b"), listOf("1", "a")),
                    panel.rowsForTest()
                )
                assertEquals(listOf(0 to false), panel.sortKeysForTest())

                // 移除最后一个键：恢复原始行序
                panel.sortByForTest(0, false)
                assertEquals(
                    listOf(listOf("2", "b"), listOf("1", "b"), listOf("1", "a")),
                    panel.rowsForTest()
                )
                assertEquals(emptyList<Pair<Int, Boolean>>(), panel.sortKeysForTest())

                // 行号仍与行数对齐；排序后旧的选中状态已清空
                assertEquals(listOf("1", "2", "3"), panel.rowNumbersForTest())
                assertEquals(0, panel.tableForTest().selectedRowCount)
            }
        } finally {
            disposeView(view)
        }
    }

    fun `test header drag reorders columns and keeps filters and sorting`() {
        val view = createView()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                view.showSuccess(
                    "demo.PageResult",
                    "json",
                    """[{"id":2,"name":"b"},{"id":1,"name":"a"},{"id":1,"name":"b"}]""",
                    3
                )
                view.toggleTableForTest()
                val panel = view.tablePanelForTest()

                // 先按 id=1 筛选、再按 name 升序，构造带筛选与排序的视图
                panel.applyColumnFilterForTest(0, setOf("1"))
                panel.sortByForTest(1, true)
                assertEquals(listOf(listOf("1", "a"), listOf("1", "b")), panel.rowsForTest())

                // 把 id 列拖到 name 后面：列、行、筛选键与排序键一起移动
                panel.moveColumnForTest(0, 2)

                assertEquals(listOf("name", "id"), panel.headersForTest())
                assertEquals(listOf(listOf("a", "1"), listOf("b", "1")), panel.rowsForTest())
                assertEquals(listOf(0 to true), panel.sortKeysForTest())

                // 筛选仍然绑定在 id 列（新下标 1）：取消后其余行按 name 升序恢复
                panel.applyColumnFilterForTest(1, null)
                assertEquals(
                    listOf(listOf("a", "1"), listOf("b", "2"), listOf("b", "1")),
                    panel.rowsForTest()
                )
            }
        } finally {
            disposeView(view)
        }
    }

    fun `test dragging header reorders columns`() {
        val view = createView()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                view.showSuccess("demo.PageResult", "json", json, 3)
                view.toggleTableForTest()
                val panel = view.tablePanelForTest()
                val table = panel.tableForTest()
                val header = table.tableHeader
                header.size = Dimension(table.columnModel.totalColumnWidth, JBUI.scale(30))
                val first = table.columnModel.getColumn(0).width
                val second = table.columnModel.getColumn(1).width
                val pressX = JBUI.scale(10)
                val pressY = JBUI.scale(6)
                // 越过第二列中线：第二列应实时移入缺口，被拖列落到位置 1
                val dragX = first + second / 2 + JBUI.scale(10)
                // 同时向下拖动，验证整列浮层支持二维移动
                val dragY = pressY + JBUI.scale(12)
                val now = System.currentTimeMillis()
                header.dispatchEvent(
                    MouseEvent(
                        header, MouseEvent.MOUSE_PRESSED, now, 0,
                        pressX, pressY, 1, false, MouseEvent.BUTTON1
                    )
                )
                // 单击只选中列，还没超过拖动阈值
                assertEquals("按下时还不应进入拖动", -1, panel.draggedColumnPositionForTest())
                header.dispatchEvent(
                    MouseEvent(
                        header, MouseEvent.MOUSE_DRAGGED, now + 1,
                        MouseEvent.BUTTON1_DOWN_MASK, dragX, dragY, 1, false,
                        MouseEvent.BUTTON1
                    )
                )
                // 浮层二维偏移：水平越过中线、垂直保持鼠标位移
                assertEquals(dragX - pressX to dragY - pressY, panel.dragOffsetForTest())
                assertEquals("被拖列应实时落到位置 1", 1, panel.draggedColumnPositionForTest())
                // 相邻列已经实时移入缺口，不需要等到松开
                assertEquals(listOf("projectName", "id"), panel.headersForTest())
                assertEquals(listOf(listOf("a", "5"), listOf("b", "15")), panel.rowsForTest())
                header.dispatchEvent(
                    MouseEvent(
                        header, MouseEvent.MOUSE_RELEASED, now + 2,
                        MouseEvent.BUTTON1_DOWN_MASK, dragX, dragY, 1, false,
                        MouseEvent.BUTTON1
                    )
                )
                assertEquals("松开后整列浮层状态应清理", -1, panel.draggedColumnPositionForTest())
                assertEquals(listOf("projectName", "id"), panel.headersForTest())
                assertEquals(listOf(listOf("a", "5"), listOf("b", "15")), panel.rowsForTest())
            }
        } finally {
            disposeView(view)
        }
    }

    fun `test dragging near viewport edge auto scrolls horizontally`() {
        val view = createView()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                view.showSuccess(
                    "demo.Row",
                    "json",
                    """[{"c1":"1","c2":"2","c3":"3","c4":"4","c5":"5"}]""",
                    1
                )
                view.toggleTableForTest()
                val panel = view.tablePanelForTest()
                panel.setSize(JBUI.scale(320), JBUI.scale(300))
                val table = panel.tableForTest()
                val header = table.tableHeader
                panel.scrollPaneForTest().setColumnHeaderView(header)
                layoutDeep(panel)
                header.size = Dimension(table.columnModel.totalColumnWidth, JBUI.scale(24))
                val viewport = panel.scrollPaneForTest().viewport
                assertTrue(
                    "测试场景必须存在横向滚动条",
                    table.columnModel.totalColumnWidth > viewport.width
                )

                val now = System.currentTimeMillis()
                header.dispatchEvent(
                    MouseEvent(
                        header, MouseEvent.MOUSE_PRESSED, now, 0,
                        JBUI.scale(10), JBUI.scale(6), 1, false, MouseEvent.BUTTON1
                    )
                )
                // 指针停在视口右边缘附近（内容坐标）
                val edgeContentX = viewport.viewRect.x + viewport.width - JBUI.scale(4)
                header.dispatchEvent(
                    MouseEvent(
                        header, MouseEvent.MOUSE_DRAGGED, now + 1,
                        MouseEvent.BUTTON1_DOWN_MASK, edgeContentX, JBUI.scale(6), 1, false,
                        MouseEvent.BUTTON1
                    )
                )
                assertEquals(0, viewport.viewPosition.x)
                repeat(5) { panel.autoScrollForTest() }
                assertTrue(
                    "拖到右边缘应自动向右滚动",
                    viewport.viewPosition.x > 0
                )

                header.dispatchEvent(
                    MouseEvent(
                        header, MouseEvent.MOUSE_RELEASED, now + 2,
                        MouseEvent.BUTTON1_DOWN_MASK, edgeContentX, JBUI.scale(6), 1, false,
                        MouseEvent.BUTTON1
                    )
                )
            }
        } finally {
            disposeView(view)
        }
    }

    fun `test dragging column ghost paints header and cells`() {
        val view = createView()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                view.showSuccess("demo.PageResult", "json", json, 3)
                view.toggleTableForTest()
                val panel = view.tablePanelForTest()
                panel.setSize(JBUI.scale(800), JBUI.scale(500))
                val table = panel.tableForTest()
                val header = table.tableHeader
                // 无头测试不会触发 JTable.addNotify 的表头装配，手动把表头交给滚动面板
                panel.scrollPaneForTest().setColumnHeaderView(header)
                layoutDeep(panel)
                header.size = Dimension(table.columnModel.totalColumnWidth, JBUI.scale(24))
                val first = table.columnModel.getColumn(0).width
                val second = table.columnModel.getColumn(1).width
                val pressX = JBUI.scale(10)
                val dragX = first + second / 2 + JBUI.scale(10)
                val now = System.currentTimeMillis()
                header.dispatchEvent(
                    MouseEvent(
                        header, MouseEvent.MOUSE_PRESSED, now, 0,
                        pressX, JBUI.scale(6), 1, false, MouseEvent.BUTTON1
                    )
                )
                header.dispatchEvent(
                    MouseEvent(
                        header, MouseEvent.MOUSE_DRAGGED, now + 1,
                        MouseEvent.BUTTON1_DOWN_MASK, dragX, JBUI.scale(6), 1, false,
                        MouseEvent.BUTTON1
                    )
                )

                val image = BufferedImage(panel.width, panel.height, BufferedImage.TYPE_INT_ARGB)
                val graphics = image.createGraphics()
                try {
                    panel.paint(graphics)
                } finally {
                    graphics.dispose()
                }

                // 浮层表头内必须有列图标/文字等非背景像素，不能只有边框
                val headerTop = SwingUtilities.convertPoint(header, 0, 0, panel).y
                val ghostX = panel.dragGhostXForTest()
                val background = UIUtil.getPanelBackground().rgb
                var hasContent = false
                for (x in ghostX + JBUI.scale(4) until ghostX + JBUI.scale(40)) {
                    for (y in headerTop + JBUI.scale(2) until headerTop + header.height - JBUI.scale(2)) {
                        if (image.getRGB(x, y) != background) {
                            hasContent = true
                            break
                        }
                    }
                    if (hasContent) {
                        break
                    }
                }
                assertTrue("浮层表头应绘制列图标与文字，而不是只有边框", hasContent)

                // 浮层数据区也必须画出单元格内容，而不是只有空框
                val firstCellRect = table.getCellRect(0, 0, true)
                val rowY = SwingUtilities.convertPoint(table, 0, firstCellRect.y, panel).y
                var hasCellContent = false
                for (x in ghostX + JBUI.scale(2) until ghostX + first - JBUI.scale(2)) {
                    for (y in rowY + JBUI.scale(2) until rowY + firstCellRect.height - JBUI.scale(2)) {
                        if (image.getRGB(x, y) != background) {
                            hasCellContent = true
                            break
                        }
                    }
                    if (hasCellContent) {
                        break
                    }
                }
                assertTrue("浮层应绘制整列的数据单元格", hasCellContent)

                header.dispatchEvent(
                    MouseEvent(
                        header, MouseEvent.MOUSE_RELEASED, now + 2,
                        MouseEvent.BUTTON1_DOWN_MASK, dragX, JBUI.scale(6), 1, false,
                        MouseEvent.BUTTON1
                    )
                )
            }
        } finally {
            disposeView(view)
        }
    }

    fun `test copy selection follows the selected cell row or column`() {
        val view = createView()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                view.showSuccess("demo.PageResult", "json", json, 3)
                view.toggleTableForTest()
                val panel = view.tablePanelForTest()

                panel.selectCellForTest(1, 0)
                panel.copySelectionForTest()
                assertEquals("15", panel.lastCopiedTextForTest())

                panel.selectRowForTest(0)
                panel.copySelectionForTest()
                assertEquals("5\ta", panel.lastCopiedTextForTest())

                panel.selectColumnForTest(1)
                panel.copySelectionForTest()
                assertEquals("a\nb", panel.lastCopiedTextForTest())
            }
        } finally {
            disposeView(view)
        }
    }

    fun `test cell selection keeps header and row number unhighlighted`() {
        val view = createView()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                view.showSuccess("demo.PageResult", "json", json, 3)
                view.toggleTableForTest()
                val panel = view.tablePanelForTest()
                val table = panel.tableForTest()
                val rowTable = panel.rowHeaderTableForTest()

                // 单元格选择同样会设置行/列选择模型，但不能带亮表头与行号
                panel.selectCellForTest(1, 1)
                assertTrue(table.isCellSelected(1, 1))
                assertEquals(
                    "单元格选中时表头保持普通背景",
                    UIUtil.getPanelBackground(),
                    headerCell(table, 1).background
                )
                assertEquals(JBColor.foreground(), headerCell(table, 1).foreground)
                val plainRowNumber = rowTable.getCellRenderer(1, 0).getTableCellRendererComponent(
                    rowTable, rowTable.getValueAt(1, 0), true, false, 1, 0
                ) as JLabel
                assertEquals("单元格选中时行号保持普通背景", UIUtil.getPanelBackground(), plainRowNumber.background)
                assertEquals(UIUtil.getLabelDisabledForeground(), plainRowNumber.foreground)

                // 点击行号：只高亮行号，表头仍然普通
                panel.selectRowForTest(0)
                val selectedRowNumber = rowTable.getCellRenderer(0, 0).getTableCellRendererComponent(
                    rowTable, rowTable.getValueAt(0, 0), true, false, 0, 0
                ) as JLabel
                assertEquals(rowTable.selectionBackground, selectedRowNumber.background)
                assertEquals(table.selectionForeground, selectedRowNumber.foreground)
                assertEquals("整行选中时表头不高亮", UIUtil.getPanelBackground(), headerCell(table, 1).background)

                // 点击表头：只高亮表头，行号不再高亮
                panel.selectColumnForTest(1)
                assertEquals(table.selectionBackground, headerCell(table, 1).background)
                assertEquals(table.selectionForeground, headerCell(table, 1).foreground)
            }
        } finally {
            disposeView(view)
        }
    }

    fun `test rows and columns support multi selection and cancel`() {
        val view = createView()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                view.showSuccess("demo.PageResult", "json", json, 3)
                view.toggleTableForTest()
                val panel = view.tablePanelForTest()
                val table = panel.tableForTest()
                val rowTable = panel.rowHeaderTableForTest()

                panel.selectRowForTest(0)
                assertEquals("整行选中覆盖全部列", table.columnCount, table.selectedColumnCount)
                panel.toggleRowForTest(1)
                assertEquals("Ctrl 追加第二行", 2, table.selectedRowCount)
                assertEquals("行号同步多选", 2, rowTable.selectedRowCount)
                val rowMenu = panel.rowPopupForTest(1)
                assertEquals(listOf("Copy Rows"), menuTexts(rowMenu))
                clickMenuItem(rowMenu, "Copy Rows")
                assertEquals("5\ta\n15\tb", panel.lastCopiedTextForTest())
                // 整行选中时在数据区右键同样只复制整行
                assertEquals(listOf("Copy Rows"), menuTexts(panel.dataPopupForTest(1, 1)))

                // Ctrl 再点取消第二行；再次点击唯一选中的行也取消
                panel.toggleRowForTest(1)
                assertEquals(1, table.selectedRowCount)
                panel.selectRowForTest(0)
                assertEquals(0, table.selectedRowCount)
                assertEquals(0, rowTable.selectedRowCount)

                // 列多选、右键复制整列数据、再次点击取消
                panel.selectColumnForTest(0)
                assertEquals("选中整列时清空行选择", 0, table.selectedRowCount)
                panel.toggleColumnForTest(1)
                assertEquals(2, table.selectedColumnCount)
                val columnMenu = panel.headerPopupForTest(1)
                assertEquals(listOf("Copy Columns", "Copy Column Names"), menuTexts(columnMenu))
                clickMenuItem(columnMenu, "Copy Columns")
                assertEquals("5\ta\n15\tb", panel.lastCopiedTextForTest())
                clickMenuItem(columnMenu, "Copy Column Names")
                assertEquals("id\nprojectName", panel.lastCopiedTextForTest())
                // 整列选中时在数据区右键同样只复制整列
                assertEquals(
                    listOf("Copy Columns", "Copy Column Names"),
                    menuTexts(panel.dataPopupForTest(1, 1))
                )
                panel.toggleColumnForTest(1)
                assertEquals(1, table.selectedColumnCount)
                assertEquals(
                    listOf("Copy Column", "Copy Column Name"),
                    menuTexts(panel.dataPopupForTest(0, 0))
                )
                panel.selectColumnForTest(0)
                assertEquals("再次点击唯一选中的列取消选择", 0, table.selectedColumnCount)
            }
        } finally {
            disposeView(view)
        }
    }

    fun `test result json keys use the property key color`() {
        val view = createView()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                view.showSuccess("demo.PageResult", "json", json, 3)
                val editor = view.ensureEditorForTest()
                PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
                assertNotNull(editor)
                // json 里两个对象各有 id/projectName 两个属性名
                assertEquals("属性名各有一条语义高亮", 4, view.jsonKeyHighlighterCountForTest())
                val expected = editor!!.colorsScheme
                    .getAttributes(JsonSyntaxHighlighterFactory.JSON_PROPERTY_KEY)
                    ?.foregroundColor
                assertNotNull("scheme 应定义 JSON 属性名颜色", expected)
                assertEquals("应使用与 Args 相同的 JSON key 颜色", expected, view.jsonKeyForegroundForTest())
            }
        } finally {
            disposeView(view)
        }
    }

    fun `test table header shows field comments on hover`() {
        val view = createView()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                view.showSuccess(
                    "demo.PageResult",
                    "json",
                    json,
                    3,
                    comments = mapOf("id" to "主键", "projectName" to "项目名")
                )
                view.toggleTableForTest()
                val panel = view.tablePanelForTest()
                assertEquals("主键", panel.headerTooltipForTest(0))
                assertEquals("项目名", panel.headerTooltipForTest(1))
            }
        } finally {
            disposeView(view)
        }
    }

    fun `test table paginates large results`() {
        val view = createView()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                val body = (0 until 1201).joinToString(",", "[", "]") { """{"id":$it}""" }
                view.showSuccess("demo.PageResult", "json", body, 3)
                view.toggleTableForTest()
                val panel = view.tablePanelForTest()
                assertEquals(1201, panel.totalRowsForTest())
                assertEquals(500, panel.rowsForTest().size)
                assertEquals("1", panel.rowNumbersForTest().first())
                assertEquals("500", panel.rowNumbersForTest().last())
                assertEquals("1-500 of 1201", panel.pageLabelForTest())
                assertTrue(panel.pagerVisibleForTest())

                // 翻到第 3 页：只剩 201 行，行号继续使用绝对序号
                panel.goToPageForTest(3)
                assertEquals(3, panel.currentPageForTest())
                assertEquals(201, panel.rowsForTest().size)
                assertEquals("1001", panel.rowNumbersForTest().first())
                assertEquals("1201", panel.rowNumbersForTest().last())
                assertEquals("1001-1201 of 1201", panel.pageLabelForTest())

                // 切换每页行数：回到第 1 页
                panel.setPageSizeForTest(1000)
                assertEquals(1, panel.currentPageForTest())
                assertEquals(1000, panel.rowsForTest().size)
                assertEquals("1-1000 of 1201", panel.pageLabelForTest())

                // 筛选后总页数收缩，自动回到第 1 页
                panel.goToPageForTest(2)
                panel.applyColumnFilterForTest(0, setOf("5"))
                assertEquals(1, panel.currentPageForTest())
                assertEquals(listOf(listOf("5")), panel.rowsForTest())
                assertEquals("1-1 of 1", panel.pageLabelForTest())
            }
        } finally {
            disposeView(view)
        }
    }

    fun `test toolbar copy follows table mode`() {
        val view = createView()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                view.showSuccess("demo.PageResult", "json", json, 3)
                assertEquals("JSON 模式复制正文", json, view.copyTextForTest())

                view.toggleTableForTest()
                assertEquals(
                    "表格模式复制表头与当前可见行",
                    "id\tprojectName\n5\ta\n15\tb",
                    view.copyTextForTest()
                )

                // 过滤只影响表格视图：复制内容跟随表格里还剩的行
                view.tablePanelForTest().applyColumnFilterForTest(0, setOf("15"))
                assertEquals("id\tprojectName\n15\tb", view.copyTextForTest())

                view.toggleTableForTest()
                assertEquals("回到 JSON 模式继续复制正文", json, view.copyTextForTest())
            }
        } finally {
            disposeView(view)
        }
    }

    fun `test dragging row numbers selects a row range`() {
        val view = createView()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                view.showSuccess(
                    "demo.PageResult",
                    "json",
                    """[{"id":1},{"id":2},{"id":3},{"id":4}]""",
                    3
                )
                view.toggleTableForTest()
                val panel = view.tablePanelForTest()
                val table = panel.tableForTest()
                val rowTable = panel.rowHeaderTableForTest()
                val x = JBUI.scale(6)
                fun y(row: Int) = row * rowTable.rowHeight + rowTable.rowHeight / 2
                fun fire(id: Int, modifiers: Int, row: Int) = rowTable.dispatchEvent(
                    MouseEvent(
                        rowTable, id, System.currentTimeMillis(), modifiers,
                        x, y(row), 1, false, MouseEvent.BUTTON1
                    )
                )

                // 按下第 1 行后拖到第 3 行：主表应连续选中 1~3 行
                fire(MouseEvent.MOUSE_PRESSED, 0, 0)
                fire(MouseEvent.MOUSE_DRAGGED, MouseEvent.BUTTON1_DOWN_MASK, 2)
                assertEquals(
                    "拖到第 3 行应选中 1~3 行",
                    listOf(0, 1, 2),
                    table.selectedRows.toList()
                )
                assertEquals(
                    "行号高亮跟随主表多选",
                    listOf(0, 1, 2),
                    (0 until rowTable.rowCount).filter { rowTable.selectionModel.isSelectedIndex(it) }
                )
                panel.copySelectionForTest()
                assertEquals("拖动选中的多行应整体复制", "1\n2\n3", panel.lastCopiedTextForTest())

                // 拖回第 2 行：区间按当前落点收窄
                fire(MouseEvent.MOUSE_DRAGGED, MouseEvent.BUTTON1_DOWN_MASK, 1)
                assertEquals(listOf(0, 1), table.selectedRows.toList())

                fire(MouseEvent.MOUSE_RELEASED, 0, 1)
                assertEquals("松开后选择保持", listOf(0, 1), table.selectedRows.toList())
            }
        } finally {
            disposeView(view)
        }
    }

    fun `test cell block supports multi selection and copy`() {
        val view = createView()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                view.showSuccess("demo.PageResult", "json", json, 3)
                view.toggleTableForTest()
                val panel = view.tablePanelForTest()
                val table = panel.tableForTest()

                panel.selectCellForTest(0, 0)
                // Ctrl+点击第二个单元格：行列选择同时扩展成块
                table.changeSelection(1, 1, true, false)
                assertEquals(2, table.selectedRowCount)
                assertEquals(2, table.selectedColumnCount)
                val menu = panel.cellPopupForTest(1, 1)
                assertEquals(listOf("Copy Cells"), menuTexts(menu))
                clickMenuItem(menu, "Copy Cells")
                assertEquals("5\ta\n15\tb", panel.lastCopiedTextForTest())
            }
        } finally {
            disposeView(view)
        }
    }

    fun `test column filters narrow rows and combine with sorting`() {
        val view = createView()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                view.showSuccess(
                    "demo.PageResult",
                    "json",
                    """[{"id":1,"name":"b"},{"id":2,"name":"a"},{"id":1,"name":"a"}]""",
                    3
                )
                view.toggleTableForTest()
                val panel = view.tablePanelForTest()

                // 模拟勾选 id=1：只保留两行，行号跟着重建
                panel.applyColumnFilterForTest(0, setOf("1"))
                assertEquals(
                    listOf(listOf("1", "b"), listOf("1", "a")),
                    panel.rowsForTest()
                )
                assertEquals(listOf("1", "2"), panel.rowNumbersForTest())

                // 在筛选结果内按 name 升序排序
                panel.sortByForTest(1, true)
                assertEquals(
                    listOf(listOf("1", "a"), listOf("1", "b")),
                    panel.rowsForTest()
                )

                // 两列筛选叠加：id=1 且 name=a
                panel.applyColumnFilterForTest(1, setOf("a"))
                assertEquals(listOf(listOf("1", "a")), panel.rowsForTest())

                // 取消筛选：全部行恢复，排序仍保留
                panel.applyColumnFilterForTest(0, null)
                panel.applyColumnFilterForTest(1, null)
                assertEquals(
                    listOf(listOf("2", "a"), listOf("1", "a"), listOf("1", "b")),
                    panel.rowsForTest()
                )
                assertEquals(listOf("1", "2", "3"), panel.rowNumbersForTest())
            }
        } finally {
            disposeView(view)
        }
    }

    fun `test empty column filter hides all rows`() {
        val view = createView()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                view.showSuccess("demo.PageResult", "json", """[{"id":1},{"id":2}]""", 1)
                view.toggleTableForTest()
                val panel = view.tablePanelForTest()

                // 主动切回全不选后应用空筛选：没有值被允许，表格显示 0 行
                panel.applyColumnFilterForTest(0, emptySet())
                assertEquals(emptyList<List<String>>(), panel.rowsForTest())

                // 清除筛选后恢复全部行
                panel.applyColumnFilterForTest(0, null)
                assertEquals(listOf(listOf("1"), listOf("2")), panel.rowsForTest())
            }
        } finally {
            disposeView(view)
        }
    }

    fun `test single header click keeps sort direction`() {
        val view = createView()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                view.showSuccess("demo.PageResult", "json", """[{"id":2},{"id":1}]""", 2)
                view.toggleTableForTest()
                val panel = view.tablePanelForTest()
                val table = panel.tableForTest()
                val header = table.tableHeader
                header.size = Dimension(table.columnModel.totalColumnWidth, JBUI.scale(30))
                val x = table.columnModel.getColumn(0).width - JBUI.scale(10)
                val y = JBUI.scale(6)
                val now = System.currentTimeMillis()
                // 真实单击会依次派发 pressed 与 released：排序只能在按下时生效一次
                header.dispatchEvent(
                    MouseEvent(header, MouseEvent.MOUSE_PRESSED, now, 0, x, y, 1, false, MouseEvent.BUTTON1)
                )
                header.dispatchEvent(
                    MouseEvent(header, MouseEvent.MOUSE_RELEASED, now, 0, x, y, 1, false, MouseEvent.BUTTON1)
                )
                assertEquals("单击后排序键必须保留", listOf(0 to true), panel.sortKeysForTest())
                assertEquals(listOf(listOf("1"), listOf("2")), panel.rowsForTest())
            }
        } finally {
            disposeView(view)
        }
    }

    fun `test header sort triangles are equally sized`() {
        val view = createView()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                view.showSuccess("demo.PageResult", "json", """[{"id":1}]""", 1)
                view.toggleTableForTest()
                val table = view.tablePanelForTest().tableForTest()
                val width = JBUI.scale(160)
                val height = JBUI.scale(30)
                val renderer = table.tableHeader.defaultRenderer
                val component = renderer.getTableCellRendererComponent(
                    table, table.getColumnName(0), false, false, 0, 0
                )
                component.setBounds(0, 0, width, height)
                val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
                val g = image.createGraphics()
                try {
                    component.paint(g)
                } finally {
                    g.dispose()
                }
                val background = image.getRGB(1, 1)
                val iconLeft = width - JBUI.scale(20)
                val iconRight = width - JBUI.scale(6)
                var upper = 0
                var lower = 0
                for (y in 0 until height / 2) {
                    for (x in iconLeft until iconRight) {
                        if (image.getRGB(x, y) != background) upper++
                    }
                }
                for (y in height / 2 until height) {
                    for (x in iconLeft until iconRight) {
                        if (image.getRGB(x, y) != background) lower++
                    }
                }
                assertTrue("上三角应有可见像素", upper > 0)
                assertEquals("上下三角面积必须一致", upper, lower)
            }
        } finally {
            disposeView(view)
        }
    }

    private fun headerCell(table: JTable, column: Int): JLabel =
        table.tableHeader.defaultRenderer.getTableCellRendererComponent(
            table, table.getColumnName(column), false, false, 0, column
        ) as JLabel

    private fun createView(): DebugResultView {
        lateinit var view: DebugResultView
        ApplicationManager.getApplication().invokeAndWait {
            view = DebugResultView(project)
        }
        return view
    }

    /** 同步求值器：表达式结果固定为 [filtered]，表格重建可直接断言。 */
    private fun createView(evaluator: ResultExpressionEvaluator): DebugResultView {
        lateinit var view: DebugResultView
        ApplicationManager.getApplication().invokeAndWait {
            view = DebugResultView(
                project,
                expressionEvaluator = evaluator,
                expressionExecutor = { it.run() },
                expressionErrorReporter = { }
            )
        }
        return view
    }

    private fun disposeView(view: DebugResultView) {
        ApplicationManager.getApplication().invokeAndWait { Disposer.dispose(view) }
    }

    /** 递归布局：无头测试里面板没有真实窗口，手动让滚动面板/表头/表格拿到尺寸。 */
    private fun layoutDeep(component: Component) {
        component.doLayout()
        if (component is Container) {
            component.components.forEach { layoutDeep(it) }
        }
        component.validate()
    }

    private fun menuTexts(menu: JPopupMenu): List<String> =
        menu.components.filterIsInstance<JMenuItem>().map { it.text }

    /** 直接触发菜单项的监听器：无头环境不展示弹窗也能验证复制行为。 */
    private fun clickMenuItem(menu: JPopupMenu, text: String) {
        val item = menu.components.filterIsInstance<JMenuItem>().first { it.text == text }
        item.actionListeners.forEach { it.actionPerformed(ActionEvent(item, ActionEvent.ACTION_PERFORMED, "")) }
    }
}
