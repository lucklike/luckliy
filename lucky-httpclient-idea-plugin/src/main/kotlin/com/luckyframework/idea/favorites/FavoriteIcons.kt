package com.luckyframework.idea.favorites

import com.intellij.ui.JBColor
import com.intellij.ui.scale.JBUIScale
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Component
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.awt.geom.Ellipse2D
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D
import java.util.concurrent.ConcurrentHashMap
import javax.swing.Icon
import kotlin.math.cos
import kotlin.math.sin

/**
 * 收藏夹的颜色标记调色板。
 *
 * 只使用一组在明暗主题下都保持可读性的中高饱和度颜色；名称用于右键
 * 菜单，十六进制值持久化到 `lucky-favorites.xml`。
 */
internal object FavoriteColors {

    val palette: List<Pair<String, String>> = listOf(
        "Red" to "#D1453B",
        "Orange" to "#D9822B",
        "Amber" to "#C9A227",
        "Green" to "#3E9C55",
        "Teal" to "#2A9D8F",
        "Blue" to "#3B82C4",
        "Violet" to "#7C5CBF",
        "Pink" to "#C75B9B"
    )

    /** 解析持久化的颜色；非法值返回 null，按默认色绘制。 */
    fun parse(hex: String?): Color? {
        val value = hex?.trim()?.removePrefix("#") ?: return null
        if (value.length != 6) {
            return null
        }
        return runCatching { Color(value.toInt(16)) }.getOrNull()
    }
}

/** 收藏夹可选图标；id 持久化到 XML，名称用于图标选择弹窗。 */
internal object FavoriteFolderIcons {

    const val DEFAULT: String = "folder"

    val options: List<Pair<String, String>> = listOf(
        DEFAULT to "Folder",
        "star" to "Star",
        "bookmark" to "Bookmark",
        "heart" to "Heart",
        "flag" to "Flag",
        "diamond" to "Diamond",
        "bolt" to "Bolt",
        "crown" to "Crown",
        "shield" to "Shield",
        "target" to "Target",
        "globe" to "Globe",
        "cloud" to "Cloud",
        "bulb" to "Bulb",
        "gear" to "Gear",
        "database" to "Database",
        "cube" to "Cube",
        "code" to "Code",
        "rocket" to "Rocket",
        "fire" to "Fire",
        "key" to "Key",
        "lock" to "Lock",
        "pin" to "Pin",
        "check" to "Check",
        "plus" to "Plus",
        "hash" to "Hash",
        "signal" to "Signal",
        "book" to "Book",
        "terminal" to "Terminal",
        "mail" to "Mail",
        "clock" to "Clock",
        "sparkle" to "Sparkle",
        "sun" to "Sun",
        "moon" to "Moon",
        "umbrella" to "Umbrella",
        "anchor" to "Anchor",
        "compass" to "Compass",
        "map" to "Map",
        "camera" to "Camera",
        "music" to "Music",
        "mic" to "Mic",
        "chat" to "Chat",
        "bell" to "Bell",
        "trophy" to "Trophy",
        "gift" to "Gift",
        "calendar" to "Calendar",
        "browser" to "Browser",
        "home" to "Home",
        "leaf" to "Leaf",
        // 增删改查
        "add" to "Add",
        "trash" to "Delete",
        "edit" to "Edit",
        "search" to "Search",
        // 上传下载、预览与导入导出
        "upload" to "Upload",
        "download" to "Download",
        "eye" to "Preview",
        "export" to "Export",
        "import" to "Import",
        // 常用操作
        "copy" to "Copy",
        "save" to "Save",
        "refresh" to "Refresh",
        "share" to "Share",
        "link" to "Link",
        "filter" to "Filter",
        "sort" to "Sort",
        "list" to "List",
        "grid" to "Grid",
        "play" to "Play",
        "printer" to "Printer",
        "archive" to "Archive",
        "tag" to "Tag",
        "chart" to "Chart",
        "user" to "User",
        "bug" to "Bug",
        "layers" to "Layers"
    )

    /** 把持久化的旧值/非法值归一化为默认文件夹。 */
    fun normalize(icon: String?): String =
        icon?.trim()?.takeIf { id -> options.any { it.first == id } } ?: DEFAULT
}

/**
 * 收藏夹相关图标。
 *
 * 收藏夹图标按“形状 + 颜色”缓存：每个收藏夹的颜色/图标在列表中很显眼，
 * 而 16px 的图标每次重建都重新分配没有意义。默认色跟随主题的标签前景色。
 */
internal object FavoriteIcons {

    private val folderCache = ConcurrentHashMap<String, Icon>()

    /** 收藏夹图标；[colorHex] 为空时使用主题默认灰色，[iconId] 为空时为文件夹。 */
    fun folder(colorHex: String?, iconId: String? = null): Icon {
        val shape = FavoriteFolderIcons.normalize(iconId)
        return folderCache.getOrPut("$shape|${colorHex.orEmpty()}") {
            FolderGlyphIcon(shape, FavoriteColors.parse(colorHex))
        }
    }

    /**
     * 颜色选择菜单里的色块。
     *
     * [selected] 为 true 时在色块上叠加对勾：平台菜单不会为 ToggleAction
     * 同时显示图标与勾选列，只能把选中态画进色块本身。
     */
    fun swatch(colorHex: String?, selected: Boolean = false): Icon =
        SwatchIcon(FavoriteColors.parse(colorHex), selected)
}

/** 16px 收藏夹图标：同一套颜色阈值绘制不同形状。 */
private class FolderGlyphIcon(
    private val shape: String,
    private val color: Color?
) : Icon {

    private val size: Int get() = JBUIScale.scale(16)

    override fun getIconWidth(): Int = size

    override fun getIconHeight(): Int = size

    override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val base = color ?: JBColor(Color(0x8A8F98), Color(0xA4A9B3))
            val s = size.toFloat()
            when (shape) {
                "star" -> paintStar(g2, x.toFloat(), y.toFloat(), s, base)
                "bookmark" -> paintBookmark(g2, x.toFloat(), y.toFloat(), s, base)
                "heart" -> paintHeart(g2, x.toFloat(), y.toFloat(), s, base)
                "flag" -> paintFlag(g2, x.toFloat(), y.toFloat(), s, base)
                "diamond" -> paintDiamond(g2, x.toFloat(), y.toFloat(), s, base)
                "bolt" -> paintBolt(g2, x.toFloat(), y.toFloat(), s, base)
                "crown" -> paintCrown(g2, x.toFloat(), y.toFloat(), s, base)
                "shield" -> paintShield(g2, x.toFloat(), y.toFloat(), s, base)
                "target" -> paintTarget(g2, x.toFloat(), y.toFloat(), s, base)
                "globe" -> paintGlobe(g2, x.toFloat(), y.toFloat(), s, base)
                "cloud" -> paintCloud(g2, x.toFloat(), y.toFloat(), s, base)
                "bulb" -> paintBulb(g2, x.toFloat(), y.toFloat(), s, base)
                "gear" -> paintGear(g2, x.toFloat(), y.toFloat(), s, base)
                "database" -> paintDatabase(g2, x.toFloat(), y.toFloat(), s, base)
                "cube" -> paintCube(g2, x.toFloat(), y.toFloat(), s, base)
                "code" -> paintCode(g2, x.toFloat(), y.toFloat(), s, base)
                "rocket" -> paintRocket(g2, x.toFloat(), y.toFloat(), s, base)
                "fire" -> paintFire(g2, x.toFloat(), y.toFloat(), s, base)
                "key" -> paintKey(g2, x.toFloat(), y.toFloat(), s, base)
                "lock" -> paintLock(g2, x.toFloat(), y.toFloat(), s, base)
                "pin" -> paintPin(g2, x.toFloat(), y.toFloat(), s, base)
                "check" -> paintCheckBadge(g2, x.toFloat(), y.toFloat(), s, base)
                "plus" -> paintPlus(g2, x.toFloat(), y.toFloat(), s, base)
                "hash" -> paintHash(g2, x.toFloat(), y.toFloat(), s, base)
                "signal" -> paintSignal(g2, x.toFloat(), y.toFloat(), s, base)
                "book" -> paintBook(g2, x.toFloat(), y.toFloat(), s, base)
                "terminal" -> paintTerminal(g2, x.toFloat(), y.toFloat(), s, base)
                "mail" -> paintMail(g2, x.toFloat(), y.toFloat(), s, base)
                "clock" -> paintClock(g2, x.toFloat(), y.toFloat(), s, base)
                "sparkle" -> paintSparkle(g2, x.toFloat(), y.toFloat(), s, base)
                "sun" -> paintSun(g2, x.toFloat(), y.toFloat(), s, base)
                "moon" -> paintMoon(g2, x.toFloat(), y.toFloat(), s, base)
                "umbrella" -> paintUmbrella(g2, x.toFloat(), y.toFloat(), s, base)
                "anchor" -> paintAnchor(g2, x.toFloat(), y.toFloat(), s, base)
                "compass" -> paintCompass(g2, x.toFloat(), y.toFloat(), s, base)
                "map" -> paintMap(g2, x.toFloat(), y.toFloat(), s, base)
                "camera" -> paintCamera(g2, x.toFloat(), y.toFloat(), s, base)
                "music" -> paintMusic(g2, x.toFloat(), y.toFloat(), s, base)
                "mic" -> paintMic(g2, x.toFloat(), y.toFloat(), s, base)
                "chat" -> paintChat(g2, x.toFloat(), y.toFloat(), s, base)
                "bell" -> paintBell(g2, x.toFloat(), y.toFloat(), s, base)
                "trophy" -> paintTrophy(g2, x.toFloat(), y.toFloat(), s, base)
                "gift" -> paintGift(g2, x.toFloat(), y.toFloat(), s, base)
                "calendar" -> paintCalendar(g2, x.toFloat(), y.toFloat(), s, base)
                "browser" -> paintBrowser(g2, x.toFloat(), y.toFloat(), s, base)
                "home" -> paintHome(g2, x.toFloat(), y.toFloat(), s, base)
                "leaf" -> paintLeaf(g2, x.toFloat(), y.toFloat(), s, base)
                "add" -> paintAdd(g2, x.toFloat(), y.toFloat(), s, base)
                "trash" -> paintTrash(g2, x.toFloat(), y.toFloat(), s, base)
                "edit" -> paintEdit(g2, x.toFloat(), y.toFloat(), s, base)
                "search" -> paintSearch(g2, x.toFloat(), y.toFloat(), s, base)
                "upload" -> paintUpload(g2, x.toFloat(), y.toFloat(), s, base)
                "download" -> paintDownload(g2, x.toFloat(), y.toFloat(), s, base)
                "eye" -> paintEye(g2, x.toFloat(), y.toFloat(), s, base)
                "export" -> paintExport(g2, x.toFloat(), y.toFloat(), s, base)
                "import" -> paintImport(g2, x.toFloat(), y.toFloat(), s, base)
                "copy" -> paintCopy(g2, x.toFloat(), y.toFloat(), s, base)
                "save" -> paintSave(g2, x.toFloat(), y.toFloat(), s, base)
                "refresh" -> paintRefresh(g2, x.toFloat(), y.toFloat(), s, base)
                "share" -> paintShare(g2, x.toFloat(), y.toFloat(), s, base)
                "link" -> paintLink(g2, x.toFloat(), y.toFloat(), s, base)
                "filter" -> paintFilter(g2, x.toFloat(), y.toFloat(), s, base)
                "sort" -> paintSort(g2, x.toFloat(), y.toFloat(), s, base)
                "list" -> paintList(g2, x.toFloat(), y.toFloat(), s, base)
                "grid" -> paintGrid(g2, x.toFloat(), y.toFloat(), s, base)
                "play" -> paintPlay(g2, x.toFloat(), y.toFloat(), s, base)
                "printer" -> paintPrinter(g2, x.toFloat(), y.toFloat(), s, base)
                "archive" -> paintArchive(g2, x.toFloat(), y.toFloat(), s, base)
                "tag" -> paintTag(g2, x.toFloat(), y.toFloat(), s, base)
                "chart" -> paintChart(g2, x.toFloat(), y.toFloat(), s, base)
                "user" -> paintUser(g2, x.toFloat(), y.toFloat(), s, base)
                "bug" -> paintBug(g2, x.toFloat(), y.toFloat(), s, base)
                "layers" -> paintLayers(g2, x.toFloat(), y.toFloat(), s, base)
                else -> paintFolder(g2, x.toFloat(), y.toFloat(), s, base)
            }
        } finally {
            g2.dispose()
        }
    }

    private fun paintFolder(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        val tab = if (color == null) base else darken(base, 0.82f)
        g.color = tab
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.06f,
                y + s * 0.06f,
                s * 0.46f,
                s * 0.34f,
                s * 0.12f,
                s * 0.12f
            )
        )
        g.color = base
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.06f,
                y + s * 0.21f,
                s * 0.88f,
                s * 0.70f,
                s * 0.18f,
                s * 0.18f
            )
        )
        g.color = Color(255, 255, 255, 38)
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.12f,
                y + s * 0.31f,
                s * 0.76f,
                s * 0.12f,
                s * 0.06f,
                s * 0.06f
            )
        )
    }

    private fun paintStar(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        val cx = x + s / 2f
        val cy = y + s / 2f
        val outer = s * 0.42f
        val inner = s * 0.18f
        val path = Path2D.Float()
        for (index in 0 until 10) {
            val radius = if (index % 2 == 0) outer else inner
            val angle = Math.toRadians(-90.0 + index * 36.0)
            val px = cx + radius * cos(angle).toFloat()
            val py = cy + radius * sin(angle).toFloat()
            if (index == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        path.closePath()
        g.color = base
        g.fill(path)
    }

    private fun paintBookmark(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        val path = Path2D.Float()
        path.moveTo(x + s * 0.28f, y + s * 0.12f)
        path.lineTo(x + s * 0.72f, y + s * 0.12f)
        path.lineTo(x + s * 0.72f, y + s * 0.88f)
        path.lineTo(x + s * 0.50f, y + s * 0.72f)
        path.lineTo(x + s * 0.28f, y + s * 0.88f)
        path.closePath()
        g.color = base
        g.fill(path)
    }

    private fun paintHeart(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        val path = Path2D.Float()
        path.moveTo(x + s * 0.5f, y + s * 0.84f)
        path.curveTo(
            x + s * 0.04f, y + s * 0.56f,
            x + s * 0.08f, y + s * 0.18f,
            x + s * 0.30f, y + s * 0.18f
        )
        path.curveTo(
            x + s * 0.40f, y + s * 0.18f,
            x + s * 0.47f, y + s * 0.26f,
            x + s * 0.5f, y + s * 0.34f
        )
        path.curveTo(
            x + s * 0.53f, y + s * 0.26f,
            x + s * 0.60f, y + s * 0.18f,
            x + s * 0.70f, y + s * 0.18f
        )
        path.curveTo(
            x + s * 0.92f, y + s * 0.18f,
            x + s * 0.96f, y + s * 0.56f,
            x + s * 0.5f, y + s * 0.84f
        )
        path.closePath()
        g.color = base
        g.fill(path)
    }

    private fun paintFlag(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        g.stroke = BasicStroke(s * 0.09f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.draw(java.awt.geom.Line2D.Float(x + s * 0.26f, y + s * 0.12f, x + s * 0.26f, y + s * 0.9f))
        val path = Path2D.Float()
        path.moveTo(x + s * 0.28f, y + s * 0.16f)
        path.lineTo(x + s * 0.84f, y + s * 0.3f)
        path.lineTo(x + s * 0.28f, y + s * 0.46f)
        path.closePath()
        g.fill(path)
    }

    private fun paintCrown(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        val path = Path2D.Float()
        path.moveTo(x + s * 0.1f, y + s * 0.74f)
        path.lineTo(x + s * 0.18f, y + s * 0.28f)
        path.lineTo(x + s * 0.36f, y + s * 0.5f)
        path.lineTo(x + s * 0.5f, y + s * 0.2f)
        path.lineTo(x + s * 0.64f, y + s * 0.5f)
        path.lineTo(x + s * 0.82f, y + s * 0.28f)
        path.lineTo(x + s * 0.9f, y + s * 0.74f)
        path.closePath()
        g.color = base
        g.fill(path)
    }

    private fun paintShield(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        val path = Path2D.Float()
        path.moveTo(x + s * 0.5f, y + s * 0.08f)
        path.lineTo(x + s * 0.84f, y + s * 0.22f)
        path.lineTo(x + s * 0.8f, y + s * 0.56f)
        path.quadTo(x + s * 0.74f, y + s * 0.8f, x + s * 0.5f, y + s * 0.92f)
        path.quadTo(x + s * 0.26f, y + s * 0.8f, x + s * 0.2f, y + s * 0.56f)
        path.lineTo(x + s * 0.16f, y + s * 0.22f)
        path.closePath()
        g.color = base
        g.fill(path)
    }

    private fun paintTarget(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        g.fillOval(
            (x + s * 0.12f).toInt(),
            (y + s * 0.12f).toInt(),
            (s * 0.76f).toInt(),
            (s * 0.76f).toInt()
        )
        val overlay = overlayOn(base)
        g.color = overlay
        g.stroke = BasicStroke(s * 0.08f)
        g.drawOval(
            (x + s * 0.28f).toInt(),
            (y + s * 0.28f).toInt(),
            (s * 0.44f).toInt(),
            (s * 0.44f).toInt()
        )
        g.drawOval(
            (x + s * 0.4f).toInt(),
            (y + s * 0.4f).toInt(),
            (s * 0.2f).toInt(),
            (s * 0.2f).toInt()
        )
    }

    private fun paintGlobe(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        g.fillOval(
            (x + s * 0.1f).toInt(),
            (y + s * 0.1f).toInt(),
            (s * 0.8f).toInt(),
            (s * 0.8f).toInt()
        )
        val overlay = overlayOn(base)
        g.color = overlay
        g.stroke = BasicStroke(s * 0.055f)
        val cx = x + s / 2f
        val cy = y + s / 2f
        g.drawOval(
            (cx - s * 0.18f).toInt(),
            (cy - s * 0.34f).toInt(),
            (s * 0.36f).toInt(),
            (s * 0.68f).toInt()
        )
        g.draw(java.awt.geom.Line2D.Float(x + s * 0.14f, cy, x + s * 0.86f, cy))
    }

    private fun paintCloud(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        g.fillOval(
            (x + s * 0.12f).toInt(),
            (y + s * 0.38f).toInt(),
            (s * 0.42f).toInt(),
            (s * 0.34f).toInt()
        )
        g.fillOval(
            (x + s * 0.3f).toInt(),
            (y + s * 0.22f).toInt(),
            (s * 0.5f).toInt(),
            (s * 0.5f).toInt()
        )
        g.fillOval(
            (x + s * 0.52f).toInt(),
            (y + s * 0.38f).toInt(),
            (s * 0.36f).toInt(),
            (s * 0.32f).toInt()
        )
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.14f,
                y + s * 0.5f,
                s * 0.72f,
                s * 0.28f,
                s * 0.14f,
                s * 0.14f
            )
        )
    }

    private fun paintBulb(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        g.fillOval(
            (x + s * 0.22f).toInt(),
            (y + s * 0.08f).toInt(),
            (s * 0.56f).toInt(),
            (s * 0.56f).toInt()
        )
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.36f,
                y + s * 0.62f,
                s * 0.28f,
                s * 0.12f,
                s * 0.05f,
                s * 0.05f
            )
        )
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.4f,
                y + s * 0.78f,
                s * 0.2f,
                s * 0.1f,
                s * 0.04f,
                s * 0.04f
            )
        )
    }

    private fun paintGear(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        val cx = x + s / 2f
        val cy = y + s / 2f
        g.color = base
        val toothWidth = s * 0.18f
        val toothHeight = s * 0.28f
        for (index in 0 until 8) {
            val transform = AffineTransform.getTranslateInstance(cx.toDouble(), cy.toDouble())
            transform.rotate(Math.toRadians(index * 45.0))
            val tooth = RoundRectangle2D.Float(
                -toothWidth / 2f,
                -s * 0.48f,
                toothWidth,
                toothHeight,
                toothWidth * 0.55f,
                toothWidth * 0.55f
            )
            g.fill(transform.createTransformedShape(tooth))
        }
        val ring = Path2D.Float(Path2D.WIND_EVEN_ODD)
        ring.append(Ellipse2D.Float(cx - s * 0.3f, cy - s * 0.3f, s * 0.6f, s * 0.6f), false)
        ring.append(Ellipse2D.Float(cx - s * 0.13f, cy - s * 0.13f, s * 0.26f, s * 0.26f), false)
        g.fill(ring)
    }

    private fun paintCube(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        val path = Path2D.Float()
        path.moveTo(x + s * 0.5f, y + s * 0.08f)
        path.lineTo(x + s * 0.86f, y + s * 0.28f)
        path.lineTo(x + s * 0.86f, y + s * 0.7f)
        path.lineTo(x + s * 0.5f, y + s * 0.92f)
        path.lineTo(x + s * 0.14f, y + s * 0.7f)
        path.lineTo(x + s * 0.14f, y + s * 0.28f)
        path.closePath()
        g.color = base
        g.fill(path)
        val overlay = overlayOn(base)
        g.color = overlay
        g.stroke = BasicStroke(s * 0.05f)
        val cx = x + s * 0.5f
        val cy = y + s * 0.5f
        g.draw(java.awt.geom.Line2D.Float(cx, y + s * 0.1f, cx, cy))
        g.draw(java.awt.geom.Line2D.Float(cx, cy, x + s * 0.16f, y + s * 0.68f))
        g.draw(java.awt.geom.Line2D.Float(cx, cy, x + s * 0.84f, y + s * 0.68f))
    }

    private fun paintCode(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        g.stroke = BasicStroke(s * 0.1f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.draw(java.awt.geom.Line2D.Float(x + s * 0.36f, y + s * 0.3f, x + s * 0.18f, y + s * 0.5f))
        g.draw(java.awt.geom.Line2D.Float(x + s * 0.18f, y + s * 0.5f, x + s * 0.36f, y + s * 0.7f))
        g.draw(java.awt.geom.Line2D.Float(x + s * 0.64f, y + s * 0.3f, x + s * 0.82f, y + s * 0.5f))
        g.draw(java.awt.geom.Line2D.Float(x + s * 0.82f, y + s * 0.5f, x + s * 0.64f, y + s * 0.7f))
        g.draw(java.awt.geom.Line2D.Float(x + s * 0.56f, y + s * 0.22f, x + s * 0.44f, y + s * 0.78f))
    }

    private fun paintRocket(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        val body = Path2D.Float()
        body.moveTo(x + s * 0.5f, y + s * 0.06f)
        body.quadTo(x + s * 0.7f, y + s * 0.32f, x + s * 0.68f, y + s * 0.62f)
        body.lineTo(x + s * 0.32f, y + s * 0.62f)
        body.quadTo(x + s * 0.3f, y + s * 0.32f, x + s * 0.5f, y + s * 0.06f)
        body.closePath()
        g.fill(body)
        val fins = Path2D.Float()
        fins.moveTo(x + s * 0.32f, y + s * 0.44f)
        fins.lineTo(x + s * 0.16f, y + s * 0.64f)
        fins.lineTo(x + s * 0.32f, y + s * 0.68f)
        fins.closePath()
        fins.moveTo(x + s * 0.68f, y + s * 0.44f)
        fins.lineTo(x + s * 0.84f, y + s * 0.64f)
        fins.lineTo(x + s * 0.68f, y + s * 0.68f)
        fins.closePath()
        g.fill(fins)
        val flame = Path2D.Float()
        flame.moveTo(x + s * 0.42f, y + s * 0.66f)
        flame.lineTo(x + s * 0.58f, y + s * 0.66f)
        flame.lineTo(x + s * 0.5f, y + s * 0.92f)
        flame.closePath()
        g.fill(flame)
        // 舷窗：用叠色挖出透明感
        g.color = overlayOn(base)
        g.fillOval(
            (x + s * 0.41f).toInt(),
            (y + s * 0.22f).toInt(),
            (s * 0.18f).toInt(),
            (s * 0.18f).toInt()
        )
    }

    private fun paintFire(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        val path = Path2D.Float()
        path.moveTo(x + s * 0.5f, y + s * 0.06f)
        path.curveTo(
            x + s * 0.34f, y + s * 0.26f,
            x + s * 0.24f, y + s * 0.4f,
            x + s * 0.24f, y + s * 0.56f
        )
        path.curveTo(
            x + s * 0.24f, y + s * 0.78f,
            x + s * 0.36f, y + s * 0.92f,
            x + s * 0.5f, y + s * 0.92f
        )
        path.curveTo(
            x + s * 0.64f, y + s * 0.92f,
            x + s * 0.76f, y + s * 0.78f,
            x + s * 0.76f, y + s * 0.56f
        )
        path.curveTo(
            x + s * 0.76f, y + s * 0.36f,
            x + s * 0.6f, y + s * 0.28f,
            x + s * 0.56f, y + s * 0.1f
        )
        path.curveTo(
            x + s * 0.52f, y + s * 0.24f,
            x + s * 0.46f, y + s * 0.3f,
            x + s * 0.46f, y + s * 0.42f
        )
        path.curveTo(
            x + s * 0.4f, y + s * 0.34f,
            x + s * 0.4f, y + s * 0.2f,
            x + s * 0.5f, y + s * 0.06f
        )
        path.closePath()
        g.color = base
        g.fill(path)
    }

    private fun paintKey(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        val cx = x + s * 0.34f
        val cy = y + s * 0.5f
        val radius = s * 0.22f
        val ring = Path2D.Float(Path2D.WIND_EVEN_ODD)
        ring.append(
            Ellipse2D.Float(cx - radius, cy - radius, radius * 2f, radius * 2f),
            false
        )
        ring.append(
            Ellipse2D.Float(
                cx - radius * 0.42f,
                cy - radius * 0.42f,
                radius * 0.84f,
                radius * 0.84f
            ),
            false
        )
        g.fill(ring)
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.52f,
                y + s * 0.44f,
                s * 0.36f,
                s * 0.12f,
                s * 0.04f,
                s * 0.04f
            )
        )
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.64f,
                y + s * 0.56f,
                s * 0.08f,
                s * 0.2f,
                s * 0.03f,
                s * 0.03f
            )
        )
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.77f,
                y + s * 0.56f,
                s * 0.08f,
                s * 0.26f,
                s * 0.03f,
                s * 0.03f
            )
        )
    }

    private fun paintLock(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        g.stroke = BasicStroke(s * 0.1f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.drawArc(
            (x + s * 0.3f).toInt(),
            (y + s * 0.12f).toInt(),
            (s * 0.4f).toInt(),
            (s * 0.44f).toInt(),
            0,
            180
        )
        g.draw(
            java.awt.geom.Line2D.Float(x + s * 0.3f, y + s * 0.34f, x + s * 0.3f, y + s * 0.44f)
        )
        g.draw(
            java.awt.geom.Line2D.Float(x + s * 0.7f, y + s * 0.34f, x + s * 0.7f, y + s * 0.44f)
        )
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.22f,
                y + s * 0.42f,
                s * 0.56f,
                s * 0.46f,
                s * 0.1f,
                s * 0.1f
            )
        )
        g.color = overlayOn(base)
        g.fillOval(
            (x + s * 0.45f).toInt(),
            (y + s * 0.55f).toInt(),
            (s * 0.1f).toInt(),
            (s * 0.16f).toInt()
        )
    }

    private fun paintPin(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        g.fillOval(
            (x + s * 0.2f).toInt(),
            (y + s * 0.08f).toInt(),
            (s * 0.6f).toInt(),
            (s * 0.6f).toInt()
        )
        val tail = Path2D.Float()
        tail.moveTo(x + s * 0.28f, y + s * 0.5f)
        tail.lineTo(x + s * 0.5f, y + s * 0.94f)
        tail.lineTo(x + s * 0.72f, y + s * 0.5f)
        tail.closePath()
        g.fill(tail)
        g.color = overlayOn(base)
        g.fillOval(
            (x + s * 0.4f).toInt(),
            (y + s * 0.28f).toInt(),
            (s * 0.2f).toInt(),
            (s * 0.2f).toInt()
        )
    }

    private fun paintCheckBadge(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        g.fillOval(
            (x + s * 0.08f).toInt(),
            (y + s * 0.08f).toInt(),
            (s * 0.84f).toInt(),
            (s * 0.84f).toInt()
        )
        g.color = overlayOn(base)
        g.stroke = BasicStroke(s * 0.1f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.drawPolyline(
            intArrayOf(
                (x + s * 0.3f).toInt(),
                (x + s * 0.44f).toInt(),
                (x + s * 0.72f).toInt()
            ),
            intArrayOf(
                (y + s * 0.52f).toInt(),
                (y + s * 0.66f).toInt(),
                (y + s * 0.36f).toInt()
            ),
            3
        )
    }

    private fun paintPlus(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.42f,
                y + s * 0.14f,
                s * 0.16f,
                s * 0.72f,
                s * 0.06f,
                s * 0.06f
            )
        )
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.14f,
                y + s * 0.42f,
                s * 0.72f,
                s * 0.16f,
                s * 0.06f,
                s * 0.06f
            )
        )
    }

    private fun paintHash(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        g.stroke = BasicStroke(s * 0.09f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        for (fraction in listOf(0.36f, 0.64f)) {
            val fx = x + s * fraction
            g.draw(java.awt.geom.Line2D.Float(fx, y + s * 0.14f, fx, y + s * 0.86f))
            val fy = y + s * fraction
            g.draw(java.awt.geom.Line2D.Float(x + s * 0.14f, fy, x + s * 0.86f, fy))
        }
    }

    private fun paintSignal(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        val bars = listOf(
            0.18f to 0.28f,
            0.42f to 0.46f,
            0.66f to 0.64f
        )
        for ((left, height) in bars) {
            g.fill(
                RoundRectangle2D.Float(
                    x + s * left,
                    y + s * (0.86f - height),
                    s * 0.16f,
                    s * height,
                    s * 0.06f,
                    s * 0.06f
                )
            )
        }
    }

    private fun paintBook(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        val path = Path2D.Float()
        path.moveTo(x + s * 0.12f, y + s * 0.18f)
        path.quadTo(x + s * 0.3f, y + s * 0.11f, x + s * 0.5f, y + s * 0.26f)
        path.quadTo(x + s * 0.7f, y + s * 0.11f, x + s * 0.88f, y + s * 0.18f)
        path.lineTo(x + s * 0.88f, y + s * 0.8f)
        path.quadTo(x + s * 0.7f, y + s * 0.74f, x + s * 0.5f, y + s * 0.88f)
        path.quadTo(x + s * 0.3f, y + s * 0.74f, x + s * 0.12f, y + s * 0.8f)
        path.closePath()
        g.color = base
        g.fill(path)
        g.color = overlayOn(base)
        g.stroke = BasicStroke(s * 0.05f)
        g.draw(
            java.awt.geom.Line2D.Float(
                x + s * 0.5f,
                y + s * 0.28f,
                x + s * 0.5f,
                y + s * 0.86f
            )
        )
    }

    private fun paintTerminal(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.08f,
                y + s * 0.16f,
                s * 0.84f,
                s * 0.68f,
                s * 0.12f,
                s * 0.12f
            )
        )
        g.color = overlayOn(base)
        g.stroke = BasicStroke(s * 0.08f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.draw(
            java.awt.geom.Line2D.Float(x + s * 0.28f, y + s * 0.38f, x + s * 0.42f, y + s * 0.5f)
        )
        g.draw(
            java.awt.geom.Line2D.Float(x + s * 0.42f, y + s * 0.5f, x + s * 0.28f, y + s * 0.62f)
        )
        g.draw(
            java.awt.geom.Line2D.Float(x + s * 0.52f, y + s * 0.64f, x + s * 0.72f, y + s * 0.64f)
        )
    }

    private fun paintMail(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.08f,
                y + s * 0.22f,
                s * 0.84f,
                s * 0.56f,
                s * 0.08f,
                s * 0.08f
            )
        )
        g.color = overlayOn(base)
        g.stroke = BasicStroke(s * 0.06f)
        g.drawPolyline(
            intArrayOf(
                (x + s * 0.14f).toInt(),
                (x + s * 0.5f).toInt(),
                (x + s * 0.86f).toInt()
            ),
            intArrayOf(
                (y + s * 0.28f).toInt(),
                (y + s * 0.56f).toInt(),
                (y + s * 0.28f).toInt()
            ),
            3
        )
    }

    private fun paintClock(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        g.fillOval(
            (x + s * 0.08f).toInt(),
            (y + s * 0.08f).toInt(),
            (s * 0.84f).toInt(),
            (s * 0.84f).toInt()
        )
        g.color = overlayOn(base)
        g.stroke = BasicStroke(s * 0.07f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        val cx = x + s * 0.5f
        val cy = y + s * 0.5f
        g.draw(java.awt.geom.Line2D.Float(cx, cy, cx, y + s * 0.28f))
        g.draw(java.awt.geom.Line2D.Float(cx, cy, x + s * 0.68f, y + s * 0.58f))
    }

    private fun paintSparkle(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        val path = Path2D.Float()
        path.moveTo(x + s * 0.5f, y + s * 0.06f)
        path.quadTo(x + s * 0.56f, y + s * 0.4f, x + s * 0.94f, y + s * 0.5f)
        path.quadTo(x + s * 0.56f, y + s * 0.6f, x + s * 0.5f, y + s * 0.94f)
        path.quadTo(x + s * 0.44f, y + s * 0.6f, x + s * 0.06f, y + s * 0.5f)
        path.quadTo(x + s * 0.44f, y + s * 0.4f, x + s * 0.5f, y + s * 0.06f)
        path.closePath()
        g.color = base
        g.fill(path)
    }

    private fun paintSun(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        val cx = x + s * 0.5f
        val cy = y + s * 0.5f
        g.fillOval(
            (cx - s * 0.18f).toInt(),
            (cy - s * 0.18f).toInt(),
            (s * 0.36f).toInt(),
            (s * 0.36f).toInt()
        )
        g.stroke = BasicStroke(s * 0.07f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        for (index in 0 until 8) {
            val angle = Math.toRadians(index * 45.0)
            val inner = s * 0.28f
            val outer = s * 0.44f
            g.draw(
                java.awt.geom.Line2D.Float(
                    cx + inner * cos(angle).toFloat(),
                    cy + inner * sin(angle).toFloat(),
                    cx + outer * cos(angle).toFloat(),
                    cy + outer * sin(angle).toFloat()
                )
            )
        }
    }

    private fun paintMoon(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        val path = Path2D.Float(Path2D.WIND_EVEN_ODD)
        path.append(Ellipse2D.Float(x + s * 0.1f, y + s * 0.1f, s * 0.8f, s * 0.8f), false)
        path.append(Ellipse2D.Float(x + s * 0.34f, y + s * 0.03f, s * 0.72f, s * 0.72f), false)
        g.color = base
        g.fill(path)
    }

    private fun paintUmbrella(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        val canopy = Path2D.Float()
        canopy.moveTo(x + s * 0.08f, y + s * 0.52f)
        canopy.quadTo(x + s * 0.5f, y + s * 0.02f, x + s * 0.92f, y + s * 0.52f)
        canopy.closePath()
        g.fill(canopy)
        g.stroke = BasicStroke(s * 0.075f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        val handle = Path2D.Float()
        handle.moveTo(x + s * 0.5f, y + s * 0.5f)
        handle.lineTo(x + s * 0.5f, y + s * 0.76f)
        handle.quadTo(x + s * 0.5f, y + s * 0.88f, x + s * 0.64f, y + s * 0.88f)
        g.draw(handle)
    }

    private fun paintAnchor(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        val cx = x + s * 0.5f
        val cy = y + s * 0.2f
        val radius = s * 0.1f
        val ring = Path2D.Float(Path2D.WIND_EVEN_ODD)
        ring.append(
            Ellipse2D.Float(cx - radius, cy - radius, radius * 2f, radius * 2f),
            false
        )
        ring.append(
            Ellipse2D.Float(
                cx - radius * 0.45f,
                cy - radius * 0.45f,
                radius * 0.9f,
                radius * 0.9f
            ),
            false
        )
        g.fill(ring)
        g.stroke = BasicStroke(s * 0.075f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.draw(java.awt.geom.Line2D.Float(cx, y + s * 0.3f, cx, y + s * 0.82f))
        g.draw(java.awt.geom.Line2D.Float(x + s * 0.32f, y + s * 0.44f, x + s * 0.68f, y + s * 0.44f))
        val arms = Path2D.Float()
        arms.moveTo(x + s * 0.18f, y + s * 0.58f)
        arms.quadTo(x + s * 0.2f, y + s * 0.86f, cx, y + s * 0.86f)
        arms.quadTo(x + s * 0.8f, y + s * 0.86f, x + s * 0.82f, y + s * 0.58f)
        g.draw(arms)
    }

    private fun paintCompass(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        g.fillOval(
            (x + s * 0.08f).toInt(),
            (y + s * 0.08f).toInt(),
            (s * 0.84f).toInt(),
            (s * 0.84f).toInt()
        )
        g.color = overlayOn(base)
        g.stroke = BasicStroke(s * 0.05f)
        g.drawOval(
            (x + s * 0.16f).toInt(),
            (y + s * 0.16f).toInt(),
            (s * 0.68f).toInt(),
            (s * 0.68f).toInt()
        )
        val needle = Path2D.Float()
        needle.moveTo(x + s * 0.5f, y + s * 0.24f)
        needle.lineTo(x + s * 0.62f, y + s * 0.5f)
        needle.lineTo(x + s * 0.5f, y + s * 0.76f)
        needle.lineTo(x + s * 0.38f, y + s * 0.5f)
        needle.closePath()
        g.fill(needle)
    }

    private fun paintMap(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        val path = Path2D.Float()
        path.moveTo(x + s * 0.08f, y + s * 0.24f)
        path.lineTo(x + s * 0.36f, y + s * 0.16f)
        path.lineTo(x + s * 0.64f, y + s * 0.28f)
        path.lineTo(x + s * 0.92f, y + s * 0.2f)
        path.lineTo(x + s * 0.92f, y + s * 0.76f)
        path.lineTo(x + s * 0.64f, y + s * 0.84f)
        path.lineTo(x + s * 0.36f, y + s * 0.72f)
        path.lineTo(x + s * 0.08f, y + s * 0.8f)
        path.closePath()
        g.color = base
        g.fill(path)
        g.color = overlayOn(base)
        g.stroke = BasicStroke(s * 0.05f)
        g.draw(java.awt.geom.Line2D.Float(x + s * 0.36f, y + s * 0.18f, x + s * 0.36f, y + s * 0.7f))
        g.draw(java.awt.geom.Line2D.Float(x + s * 0.64f, y + s * 0.28f, x + s * 0.64f, y + s * 0.8f))
    }

    private fun paintCamera(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.32f,
                y + s * 0.2f,
                s * 0.2f,
                s * 0.14f,
                s * 0.04f,
                s * 0.04f
            )
        )
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.08f,
                y + s * 0.3f,
                s * 0.84f,
                s * 0.5f,
                s * 0.1f,
                s * 0.1f
            )
        )
        g.color = overlayOn(base)
        g.stroke = BasicStroke(s * 0.07f)
        g.drawOval(
            (x + s * 0.34f).toInt(),
            (y + s * 0.38f).toInt(),
            (s * 0.32f).toInt(),
            (s * 0.32f).toInt()
        )
        g.fillOval(
            (x + s * 0.65f).toInt(),
            (y + s * 0.38f).toInt(),
            (s * 0.1f).toInt(),
            (s * 0.1f).toInt()
        )
    }

    private fun paintMusic(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        g.fillOval(
            (x + s * 0.2f).toInt(),
            (y + s * 0.62f).toInt(),
            (s * 0.26f).toInt(),
            (s * 0.18f).toInt()
        )
        g.stroke = BasicStroke(s * 0.075f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.draw(java.awt.geom.Line2D.Float(x + s * 0.46f, y + s * 0.68f, x + s * 0.46f, y + s * 0.16f))
        val flag = Path2D.Float()
        flag.moveTo(x + s * 0.46f, y + s * 0.16f)
        flag.quadTo(x + s * 0.72f, y + s * 0.22f, x + s * 0.66f, y + s * 0.42f)
        flag.quadTo(x + s * 0.58f, y + s * 0.28f, x + s * 0.46f, y + s * 0.3f)
        flag.closePath()
        g.fill(flag)
    }

    private fun paintMic(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.36f,
                y + s * 0.08f,
                s * 0.28f,
                s * 0.48f,
                s * 0.14f,
                s * 0.14f
            )
        )
        g.stroke = BasicStroke(s * 0.07f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        val bracket = Path2D.Float()
        bracket.moveTo(x + s * 0.24f, y + s * 0.42f)
        bracket.quadTo(x + s * 0.26f, y + s * 0.72f, x + s * 0.5f, y + s * 0.72f)
        bracket.quadTo(x + s * 0.74f, y + s * 0.72f, x + s * 0.76f, y + s * 0.42f)
        g.draw(bracket)
        g.draw(java.awt.geom.Line2D.Float(x + s * 0.5f, y + s * 0.72f, x + s * 0.5f, y + s * 0.86f))
        g.draw(java.awt.geom.Line2D.Float(x + s * 0.36f, y + s * 0.86f, x + s * 0.64f, y + s * 0.86f))
    }

    private fun paintChat(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.08f,
                y + s * 0.12f,
                s * 0.84f,
                s * 0.56f,
                s * 0.14f,
                s * 0.14f
            )
        )
        val tail = Path2D.Float()
        tail.moveTo(x + s * 0.26f, y + s * 0.62f)
        tail.lineTo(x + s * 0.2f, y + s * 0.9f)
        tail.lineTo(x + s * 0.46f, y + s * 0.68f)
        tail.closePath()
        g.fill(tail)
        g.color = overlayOn(base)
        val dot = s * 0.1f
        for (fraction in listOf(0.32f, 0.5f, 0.68f)) {
            g.fillOval(
                (x + s * fraction - dot / 2).toInt(),
                (y + s * 0.36f).toInt(),
                dot.toInt(),
                dot.toInt()
            )
        }
    }

    private fun paintBell(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        val body = Path2D.Float()
        body.moveTo(x + s * 0.24f, y + s * 0.7f)
        body.quadTo(x + s * 0.3f, y + s * 0.64f, x + s * 0.32f, y + s * 0.4f)
        body.quadTo(x + s * 0.34f, y + s * 0.12f, x + s * 0.5f, y + s * 0.12f)
        body.quadTo(x + s * 0.66f, y + s * 0.12f, x + s * 0.68f, y + s * 0.4f)
        body.quadTo(x + s * 0.7f, y + s * 0.64f, x + s * 0.76f, y + s * 0.7f)
        body.closePath()
        g.fill(body)
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.2f,
                y + s * 0.7f,
                s * 0.6f,
                s * 0.08f,
                s * 0.04f,
                s * 0.04f
            )
        )
        g.fillOval(
            (x + s * 0.44f).toInt(),
            (y + s * 0.78f).toInt(),
            (s * 0.12f).toInt(),
            (s * 0.12f).toInt()
        )
    }

    private fun paintTrophy(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        val cup = Path2D.Float()
        cup.moveTo(x + s * 0.28f, y + s * 0.12f)
        cup.lineTo(x + s * 0.72f, y + s * 0.12f)
        cup.lineTo(x + s * 0.72f, y + s * 0.34f)
        cup.quadTo(x + s * 0.72f, y + s * 0.56f, x + s * 0.5f, y + s * 0.56f)
        cup.quadTo(x + s * 0.28f, y + s * 0.56f, x + s * 0.28f, y + s * 0.34f)
        cup.closePath()
        g.fill(cup)
        g.stroke = BasicStroke(s * 0.07f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.drawArc(
            (x + s * 0.1f).toInt(),
            (y + s * 0.16f).toInt(),
            (s * 0.24f).toInt(),
            (s * 0.3f).toInt(),
            90,
            180
        )
        g.drawArc(
            (x + s * 0.66f).toInt(),
            (y + s * 0.16f).toInt(),
            (s * 0.24f).toInt(),
            (s * 0.3f).toInt(),
            -90,
            180
        )
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.44f,
                y + s * 0.56f,
                s * 0.12f,
                s * 0.14f,
                s * 0.03f,
                s * 0.03f
            )
        )
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.3f,
                y + s * 0.76f,
                s * 0.4f,
                s * 0.1f,
                s * 0.04f,
                s * 0.04f
            )
        )
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.24f,
                y + s * 0.86f,
                s * 0.52f,
                s * 0.06f,
                s * 0.03f,
                s * 0.03f
            )
        )
    }

    private fun paintGift(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.14f,
                y + s * 0.36f,
                s * 0.72f,
                s * 0.48f,
                s * 0.06f,
                s * 0.06f
            )
        )
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.1f,
                y + s * 0.24f,
                s * 0.8f,
                s * 0.16f,
                s * 0.05f,
                s * 0.05f
            )
        )
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.45f,
                y + s * 0.24f,
                s * 0.1f,
                s * 0.6f,
                s * 0.03f,
                s * 0.03f
            )
        )
        val bow = Path2D.Float()
        bow.moveTo(x + s * 0.5f, y + s * 0.22f)
        bow.quadTo(x + s * 0.24f, y + s * 0.2f, x + s * 0.34f, y + s * 0.08f)
        bow.quadTo(x + s * 0.44f, y + s * 0.02f, x + s * 0.5f, y + s * 0.22f)
        bow.quadTo(x + s * 0.56f, y + s * 0.02f, x + s * 0.66f, y + s * 0.08f)
        bow.quadTo(x + s * 0.76f, y + s * 0.2f, x + s * 0.5f, y + s * 0.22f)
        bow.closePath()
        g.fill(bow)
    }

    private fun paintCalendar(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.1f,
                y + s * 0.18f,
                s * 0.8f,
                s * 0.72f,
                s * 0.08f,
                s * 0.08f
            )
        )
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.28f,
                y + s * 0.08f,
                s * 0.08f,
                s * 0.18f,
                s * 0.04f,
                s * 0.04f
            )
        )
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.64f,
                y + s * 0.08f,
                s * 0.08f,
                s * 0.18f,
                s * 0.04f,
                s * 0.04f
            )
        )
        g.color = overlayOn(base)
        g.stroke = BasicStroke(s * 0.05f)
        g.draw(java.awt.geom.Line2D.Float(x + s * 0.12f, y + s * 0.38f, x + s * 0.88f, y + s * 0.38f))
        val dot = s * 0.08f
        for (row in 0 until 2) {
            for (column in 0 until 3) {
                g.fillOval(
                    (x + s * (0.3f + column * 0.2f) - dot / 2).toInt(),
                    (y + s * (0.52f + row * 0.18f) - dot / 2).toInt(),
                    dot.toInt(),
                    dot.toInt()
                )
            }
        }
    }

    private fun paintBrowser(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.08f,
                y + s * 0.16f,
                s * 0.84f,
                s * 0.68f,
                s * 0.1f,
                s * 0.1f
            )
        )
        g.color = overlayOn(base)
        g.stroke = BasicStroke(s * 0.045f)
        g.draw(java.awt.geom.Line2D.Float(x + s * 0.1f, y + s * 0.34f, x + s * 0.9f, y + s * 0.34f))
        val dot = s * 0.065f
        for (column in 0 until 3) {
            g.fillOval(
                (x + s * (0.18f + column * 0.1f)).toInt(),
                (y + s * 0.23f).toInt(),
                dot.toInt(),
                dot.toInt()
            )
        }
        g.draw(
            RoundRectangle2D.Float(
                x + s * 0.18f,
                y + s * 0.44f,
                s * 0.36f,
                s * 0.28f,
                s * 0.04f,
                s * 0.04f
            )
        )
        g.draw(java.awt.geom.Line2D.Float(x + s * 0.6f, y + s * 0.5f, x + s * 0.82f, y + s * 0.5f))
        g.draw(java.awt.geom.Line2D.Float(x + s * 0.6f, y + s * 0.62f, x + s * 0.76f, y + s * 0.62f))
    }

    private fun paintHome(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        val roof = Path2D.Float()
        roof.moveTo(x + s * 0.5f, y + s * 0.08f)
        roof.lineTo(x + s * 0.92f, y + s * 0.46f)
        roof.lineTo(x + s * 0.08f, y + s * 0.46f)
        roof.closePath()
        g.fill(roof)
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.18f,
                y + s * 0.42f,
                s * 0.64f,
                s * 0.48f,
                s * 0.04f,
                s * 0.04f
            )
        )
        g.color = overlayOn(base)
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.42f,
                y + s * 0.6f,
                s * 0.16f,
                s * 0.3f,
                s * 0.02f,
                s * 0.02f
            )
        )
    }

    private fun paintDiamond(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        val path = Path2D.Float()
        path.moveTo(x + s * 0.5f, y + s * 0.1f)
        path.lineTo(x + s * 0.9f, y + s * 0.5f)
        path.lineTo(x + s * 0.5f, y + s * 0.9f)
        path.lineTo(x + s * 0.1f, y + s * 0.5f)
        path.closePath()
        g.color = base
        g.fill(path)
    }

    private fun paintBolt(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        val path = Path2D.Float()
        path.moveTo(x + s * 0.58f, y + s * 0.08f)
        path.lineTo(x + s * 0.24f, y + s * 0.55f)
        path.lineTo(x + s * 0.46f, y + s * 0.55f)
        path.lineTo(x + s * 0.36f, y + s * 0.92f)
        path.lineTo(x + s * 0.76f, y + s * 0.42f)
        path.lineTo(x + s * 0.52f, y + s * 0.42f)
        path.closePath()
        g.color = base
        g.fill(path)
    }

    private fun paintDatabase(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        val left = x + s * 0.18f
        val top = y + s * 0.14f
        val width = s * 0.64f
        val height = s * 0.72f
        val cap = s * 0.24f
        g.color = base
        g.fillOval(left.toInt(), top.toInt(), width.toInt(), cap.toInt())
        g.fillRect(left.toInt(), (top + cap / 2).toInt(), width.toInt(), (height - cap).toInt())
        g.fillOval(
            left.toInt(),
            (top + height - cap / 2).toInt(),
            width.toInt(),
            cap.toInt()
        )
        // 两道浅色分档线：让数据库和文件夹的剪影区分开
        g.color = Color(255, 255, 255, 90)
        g.stroke = BasicStroke(s * 0.055f)
        val bandLeft = left + s * 0.08f
        val bandRight = left + width - s * 0.08f
        for (fraction in listOf(0.42f, 0.62f)) {
            val bandY = top + height * fraction
            g.draw(
                java.awt.geom.Line2D.Float(bandLeft, bandY, bandRight, bandY)
            )
        }
    }

    private fun paintLeaf(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        val radius = s * 0.19f
        val centers = listOf(
            0.5f to 0.26f,
            0.74f to 0.5f,
            0.5f to 0.74f,
            0.26f to 0.5f
        )
        g.color = base
        for ((fx, fy) in centers) {
            val cx = x + s * fx
            val cy = y + s * fy
            g.fillOval(
                (cx - radius).toInt(),
                (cy - radius).toInt(),
                (radius * 2).toInt(),
                (radius * 2).toInt()
            )
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 增删改查
    // ---------------------------------------------------------------------------------------------

    private fun paintAdd(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        g.fillOval(
            (x + s * 0.08f).toInt(),
            (y + s * 0.08f).toInt(),
            (s * 0.84f).toInt(),
            (s * 0.84f).toInt()
        )
        g.color = overlayOn(base)
        g.stroke = BasicStroke(s * 0.1f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        val cx = x + s * 0.5f
        val cy = y + s * 0.5f
        val r = s * 0.2f
        g.draw(java.awt.geom.Line2D.Float(cx, cy - r, cx, cy + r))
        g.draw(java.awt.geom.Line2D.Float(cx - r, cy, cx + r, cy))
    }

    private fun paintTrash(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        // 提手与桶盖
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.38f,
                y + s * 0.08f,
                s * 0.24f,
                s * 0.1f,
                s * 0.04f,
                s * 0.04f
            )
        )
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.14f,
                y + s * 0.18f,
                s * 0.72f,
                s * 0.12f,
                s * 0.06f,
                s * 0.06f
            )
        )
        // 桶身
        val body = Path2D.Float()
        body.moveTo(x + s * 0.22f, y + s * 0.34f)
        body.lineTo(x + s * 0.78f, y + s * 0.34f)
        body.lineTo(x + s * 0.72f, y + s * 0.9f)
        body.lineTo(x + s * 0.28f, y + s * 0.9f)
        body.closePath()
        g.fill(body)
        g.color = overlayOn(base)
        g.stroke = BasicStroke(s * 0.05f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        for (fraction in listOf(0.38f, 0.5f, 0.62f)) {
            g.draw(
                java.awt.geom.Line2D.Float(
                    x + s * fraction,
                    y + s * 0.44f,
                    x + s * fraction,
                    y + s * 0.78f
                )
            )
        }
    }

    private fun paintEdit(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        // 笔杆
        g.stroke = BasicStroke(s * 0.24f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.draw(java.awt.geom.Line2D.Float(x + s * 0.34f, y + s * 0.66f, x + s * 0.7f, y + s * 0.3f))
        // 笔尖
        val tip = Path2D.Float()
        tip.moveTo(x + s * 0.12f, y + s * 0.88f)
        tip.lineTo(x + s * 0.2f, y + s * 0.6f)
        tip.lineTo(x + s * 0.4f, y + s * 0.8f)
        tip.closePath()
        g.fill(tip)
        // 笔杆高光
        g.color = overlayOn(base)
        g.stroke = BasicStroke(s * 0.06f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.draw(java.awt.geom.Line2D.Float(x + s * 0.38f, y + s * 0.58f, x + s * 0.64f, y + s * 0.32f))
    }

    private fun paintSearch(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        g.stroke = BasicStroke(s * 0.12f)
        g.drawOval(
            (x + s * 0.12f).toInt(),
            (y + s * 0.12f).toInt(),
            (s * 0.48f).toInt(),
            (s * 0.48f).toInt()
        )
        g.stroke = BasicStroke(s * 0.15f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.draw(java.awt.geom.Line2D.Float(x + s * 0.56f, y + s * 0.56f, x + s * 0.86f, y + s * 0.86f))
    }

    // ---------------------------------------------------------------------------------------------
    // 上传下载、预览与导入导出
    // ---------------------------------------------------------------------------------------------

    private fun paintUpload(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        drawTray(g, x, y, s)
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.44f,
                y + s * 0.28f,
                s * 0.12f,
                s * 0.3f,
                s * 0.05f,
                s * 0.05f
            )
        )
        triangle(
            g,
            x + s * 0.5f,
            y + s * 0.08f,
            x + s * 0.3f,
            y + s * 0.36f,
            x + s * 0.7f,
            y + s * 0.36f
        )
    }

    private fun paintDownload(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        drawTray(g, x, y, s)
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.44f,
                y + s * 0.1f,
                s * 0.12f,
                s * 0.3f,
                s * 0.05f,
                s * 0.05f
            )
        )
        triangle(
            g,
            x + s * 0.5f,
            y + s * 0.62f,
            x + s * 0.3f,
            y + s * 0.34f,
            x + s * 0.7f,
            y + s * 0.34f
        )
    }

    /** 上传/下载共用的 U 形托盘。 */
    private fun drawTray(g: Graphics2D, x: Float, y: Float, s: Float) {
        g.stroke = BasicStroke(s * 0.09f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        val tray = Path2D.Float()
        tray.moveTo(x + s * 0.16f, y + s * 0.56f)
        tray.lineTo(x + s * 0.16f, y + s * 0.8f)
        tray.lineTo(x + s * 0.84f, y + s * 0.8f)
        tray.lineTo(x + s * 0.84f, y + s * 0.56f)
        g.draw(tray)
    }

    private fun paintEye(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        val eye = Path2D.Float()
        eye.moveTo(x + s * 0.06f, y + s * 0.5f)
        eye.quadTo(x + s * 0.5f, y + s * 0.08f, x + s * 0.94f, y + s * 0.5f)
        eye.quadTo(x + s * 0.5f, y + s * 0.92f, x + s * 0.06f, y + s * 0.5f)
        eye.closePath()
        g.color = base
        g.fill(eye)
        g.color = overlayOn(base)
        g.fillOval(
            (x + s * 0.34f).toInt(),
            (y + s * 0.34f).toInt(),
            (s * 0.32f).toInt(),
            (s * 0.32f).toInt()
        )
    }

    private fun paintExport(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.08f,
                y + s * 0.2f,
                s * 0.46f,
                s * 0.6f,
                s * 0.08f,
                s * 0.08f
            )
        )
        g.stroke = BasicStroke(s * 0.1f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.draw(java.awt.geom.Line2D.Float(x + s * 0.56f, y + s * 0.5f, x + s * 0.76f, y + s * 0.5f))
        triangle(
            g,
            x + s * 0.94f,
            y + s * 0.5f,
            x + s * 0.72f,
            y + s * 0.32f,
            x + s * 0.72f,
            y + s * 0.68f
        )
    }

    private fun paintImport(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.08f,
                y + s * 0.2f,
                s * 0.46f,
                s * 0.6f,
                s * 0.08f,
                s * 0.08f
            )
        )
        g.stroke = BasicStroke(s * 0.1f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.draw(java.awt.geom.Line2D.Float(x + s * 0.6f, y + s * 0.5f, x + s * 0.88f, y + s * 0.5f))
        triangle(
            g,
            x + s * 0.5f,
            y + s * 0.5f,
            x + s * 0.72f,
            y + s * 0.32f,
            x + s * 0.72f,
            y + s * 0.68f
        )
    }

    // ---------------------------------------------------------------------------------------------
    // 常用操作
    // ---------------------------------------------------------------------------------------------

    private fun paintCopy(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.34f,
                y + s * 0.08f,
                s * 0.54f,
                s * 0.54f,
                s * 0.1f,
                s * 0.1f
            )
        )
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.12f,
                y + s * 0.3f,
                s * 0.54f,
                s * 0.54f,
                s * 0.1f,
                s * 0.1f
            )
        )
        g.color = overlayOn(base)
        g.stroke = BasicStroke(s * 0.05f)
        g.draw(
            RoundRectangle2D.Float(
                x + s * 0.2f,
                y + s * 0.38f,
                s * 0.38f,
                s * 0.38f,
                s * 0.08f,
                s * 0.08f
            )
        )
    }

    private fun paintSave(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        val body = Path2D.Float()
        body.moveTo(x + s * 0.12f, y + s * 0.14f)
        body.lineTo(x + s * 0.68f, y + s * 0.14f)
        body.lineTo(x + s * 0.88f, y + s * 0.34f)
        body.lineTo(x + s * 0.88f, y + s * 0.88f)
        body.lineTo(x + s * 0.12f, y + s * 0.88f)
        body.closePath()
        g.color = base
        g.fill(body)
        g.color = overlayOn(base)
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.3f,
                y + s * 0.16f,
                s * 0.34f,
                s * 0.2f,
                s * 0.04f,
                s * 0.04f
            )
        )
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.28f,
                y + s * 0.56f,
                s * 0.44f,
                s * 0.28f,
                s * 0.05f,
                s * 0.05f
            )
        )
    }

    private fun paintRefresh(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        g.stroke = BasicStroke(s * 0.11f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.draw(
            java.awt.geom.Arc2D.Float(
                x + s * 0.16f,
                y + s * 0.16f,
                s * 0.68f,
                s * 0.68f,
                35f,
                300f,
                java.awt.geom.Arc2D.OPEN
            )
        )
        triangle(
            g,
            x + s * 0.8f,
            y + s * 0.18f,
            x + s * 0.58f,
            y + s * 0.16f,
            x + s * 0.72f,
            y + s * 0.42f
        )
    }

    private fun paintShare(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        g.stroke = BasicStroke(s * 0.08f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.draw(java.awt.geom.Line2D.Float(x + s * 0.3f, y + s * 0.5f, x + s * 0.7f, y + s * 0.26f))
        g.draw(java.awt.geom.Line2D.Float(x + s * 0.3f, y + s * 0.5f, x + s * 0.7f, y + s * 0.74f))
        val radius = s * 0.14f
        g.fillOval(
            (x + s * 0.7f - radius).toInt(),
            (y + s * 0.26f - radius).toInt(),
            (radius * 2).toInt(),
            (radius * 2).toInt()
        )
        g.fillOval(
            (x + s * 0.7f - radius).toInt(),
            (y + s * 0.74f - radius).toInt(),
            (radius * 2).toInt(),
            (radius * 2).toInt()
        )
        g.fillOval(
            (x + s * 0.24f - radius).toInt(),
            (y + s * 0.5f - radius).toInt(),
            (radius * 2).toInt(),
            (radius * 2).toInt()
        )
    }

    private fun paintLink(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        val transform = AffineTransform.getTranslateInstance(
            (x + s * 0.5f).toDouble(),
            (y + s * 0.5f).toDouble()
        )
        transform.rotate(Math.toRadians(45.0))
        g.color = base
        g.stroke = BasicStroke(s * 0.09f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.draw(
            transform.createTransformedShape(
                RoundRectangle2D.Float(
                    -s * 0.46f,
                    -s * 0.14f,
                    s * 0.46f,
                    s * 0.28f,
                    s * 0.14f,
                    s * 0.14f
                )
            )
        )
        g.draw(
            transform.createTransformedShape(
                RoundRectangle2D.Float(
                    0f,
                    -s * 0.14f,
                    s * 0.46f,
                    s * 0.28f,
                    s * 0.14f,
                    s * 0.14f
                )
            )
        )
    }

    private fun paintFilter(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        val funnel = Path2D.Float()
        funnel.moveTo(x + s * 0.08f, y + s * 0.14f)
        funnel.lineTo(x + s * 0.92f, y + s * 0.14f)
        funnel.lineTo(x + s * 0.58f, y + s * 0.52f)
        funnel.lineTo(x + s * 0.58f, y + s * 0.82f)
        funnel.lineTo(x + s * 0.42f, y + s * 0.9f)
        funnel.lineTo(x + s * 0.42f, y + s * 0.52f)
        funnel.closePath()
        g.color = base
        g.fill(funnel)
    }

    private fun paintSort(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        g.stroke = BasicStroke(s * 0.09f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.draw(java.awt.geom.Line2D.Float(x + s * 0.32f, y + s * 0.84f, x + s * 0.32f, y + s * 0.26f))
        triangle(
            g,
            x + s * 0.32f,
            y + s * 0.1f,
            x + s * 0.19f,
            y + s * 0.32f,
            x + s * 0.45f,
            y + s * 0.32f
        )
        g.draw(java.awt.geom.Line2D.Float(x + s * 0.68f, y + s * 0.16f, x + s * 0.68f, y + s * 0.74f))
        triangle(
            g,
            x + s * 0.68f,
            y + s * 0.9f,
            x + s * 0.55f,
            y + s * 0.68f,
            x + s * 0.81f,
            y + s * 0.68f
        )
    }

    private fun paintList(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        for (fraction in listOf(0.24f, 0.5f, 0.76f)) {
            g.fillOval(
                (x + s * 0.1f).toInt(),
                (y + s * fraction - s * 0.055f).toInt(),
                (s * 0.11f).toInt(),
                (s * 0.11f).toInt()
            )
            g.fill(
                RoundRectangle2D.Float(
                    x + s * 0.32f,
                    y + s * fraction - s * 0.05f,
                    s * 0.56f,
                    s * 0.1f,
                    s * 0.05f,
                    s * 0.05f
                )
            )
        }
    }

    private fun paintGrid(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        val cell = s * 0.32f
        val gap = s * 0.08f
        val left = x + s * 0.12f
        val top = y + s * 0.12f
        for (column in 0..1) {
            for (row in 0..1) {
                g.fill(
                    RoundRectangle2D.Float(
                        left + column * (cell + gap),
                        top + row * (cell + gap),
                        cell,
                        cell,
                        s * 0.08f,
                        s * 0.08f
                    )
                )
            }
        }
    }

    private fun paintPlay(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        triangle(
            g,
            x + s * 0.3f,
            y + s * 0.12f,
            x + s * 0.88f,
            y + s * 0.5f,
            x + s * 0.3f,
            y + s * 0.88f
        )
    }

    private fun paintPrinter(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        // 顶部进纸
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.28f,
                y + s * 0.06f,
                s * 0.44f,
                s * 0.2f,
                s * 0.04f,
                s * 0.04f
            )
        )
        // 机身
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.08f,
                y + s * 0.28f,
                s * 0.84f,
                s * 0.4f,
                s * 0.1f,
                s * 0.1f
            )
        )
        // 出纸
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.26f,
                y + s * 0.6f,
                s * 0.48f,
                s * 0.3f,
                s * 0.04f,
                s * 0.04f
            )
        )
        g.color = overlayOn(base)
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.18f,
                y + s * 0.36f,
                s * 0.64f,
                s * 0.08f,
                s * 0.04f,
                s * 0.04f
            )
        )
    }

    private fun paintArchive(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.08f,
                y + s * 0.14f,
                s * 0.84f,
                s * 0.2f,
                s * 0.06f,
                s * 0.06f
            )
        )
        val body = Path2D.Float()
        body.moveTo(x + s * 0.16f, y + s * 0.4f)
        body.lineTo(x + s * 0.84f, y + s * 0.4f)
        body.lineTo(x + s * 0.8f, y + s * 0.88f)
        body.lineTo(x + s * 0.2f, y + s * 0.88f)
        body.closePath()
        g.fill(body)
        g.color = overlayOn(base)
        g.fill(
            RoundRectangle2D.Float(
                x + s * 0.38f,
                y + s * 0.5f,
                s * 0.24f,
                s * 0.08f,
                s * 0.04f,
                s * 0.04f
            )
        )
    }

    private fun paintTag(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        val tag = Path2D.Float()
        tag.moveTo(x + s * 0.12f, y + s * 0.16f)
        tag.lineTo(x + s * 0.58f, y + s * 0.16f)
        tag.lineTo(x + s * 0.9f, y + s * 0.5f)
        tag.lineTo(x + s * 0.58f, y + s * 0.84f)
        tag.lineTo(x + s * 0.12f, y + s * 0.84f)
        tag.closePath()
        g.color = base
        g.fill(tag)
        g.color = overlayOn(base)
        g.fillOval(
            (x + s * 0.24f).toInt(),
            (y + s * 0.42f).toInt(),
            (s * 0.16f).toInt(),
            (s * 0.16f).toInt()
        )
    }

    private fun paintChart(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        val bars = listOf(
            0.16f to 0.32f,
            0.42f to 0.5f,
            0.68f to 0.68f
        )
        for ((left, height) in bars) {
            g.fill(
                RoundRectangle2D.Float(
                    x + s * left,
                    y + s * (0.88f - height),
                    s * 0.16f,
                    s * height,
                    s * 0.04f,
                    s * 0.04f
                )
            )
        }
        g.color = overlayOn(base)
        g.stroke = BasicStroke(s * 0.05f)
        g.draw(java.awt.geom.Line2D.Float(x + s * 0.1f, y + s * 0.9f, x + s * 0.9f, y + s * 0.9f))
    }

    private fun paintUser(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        g.fillOval(
            (x + s * 0.32f).toInt(),
            (y + s * 0.1f).toInt(),
            (s * 0.36f).toInt(),
            (s * 0.36f).toInt()
        )
        val body = Path2D.Float()
        body.moveTo(x + s * 0.14f, y + s * 0.9f)
        body.quadTo(x + s * 0.18f, y + s * 0.52f, x + s * 0.5f, y + s * 0.52f)
        body.quadTo(x + s * 0.82f, y + s * 0.52f, x + s * 0.86f, y + s * 0.9f)
        body.closePath()
        g.fill(body)
    }

    private fun paintBug(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        g.stroke = BasicStroke(s * 0.07f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        val legs = listOf(
            0.4f to 0.3f,
            0.56f to 0.56f,
            0.72f to 0.82f
        )
        for ((fromY, toY) in legs) {
            g.draw(java.awt.geom.Line2D.Float(x + s * 0.26f, y + s * fromY, x + s * 0.06f, y + s * toY))
            g.draw(java.awt.geom.Line2D.Float(x + s * 0.74f, y + s * fromY, x + s * 0.94f, y + s * toY))
        }
        g.draw(java.awt.geom.Line2D.Float(x + s * 0.42f, y + s * 0.2f, x + s * 0.32f, y + s * 0.06f))
        g.draw(java.awt.geom.Line2D.Float(x + s * 0.58f, y + s * 0.2f, x + s * 0.68f, y + s * 0.06f))
        g.fillOval(
            (x + s * 0.26f).toInt(),
            (y + s * 0.2f).toInt(),
            (s * 0.48f).toInt(),
            (s * 0.58f).toInt()
        )
        g.color = overlayOn(base)
        g.stroke = BasicStroke(s * 0.05f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.draw(java.awt.geom.Line2D.Float(x + s * 0.5f, y + s * 0.28f, x + s * 0.5f, y + s * 0.7f))
    }

    private fun paintLayers(g: Graphics2D, x: Float, y: Float, s: Float, base: Color) {
        g.color = base
        g.stroke = BasicStroke(s * 0.09f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        for (fraction in listOf(0.24f, 0.48f, 0.72f)) {
            val chevron = Path2D.Float()
            chevron.moveTo(x + s * 0.12f, y + s * fraction)
            chevron.lineTo(x + s * 0.5f, y + s * (fraction + 0.16f))
            chevron.lineTo(x + s * 0.88f, y + s * fraction)
            g.draw(chevron)
        }
    }

    private fun triangle(
        g: Graphics2D,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        x3: Float,
        y3: Float
    ) {
        val path = Path2D.Float()
        path.moveTo(x1, y1)
        path.lineTo(x2, y2)
        path.lineTo(x3, y3)
        path.closePath()
        g.fill(path)
    }
}

/** 菜单里的圆形色块；空颜色画一个空心圆表示“默认”。 */
private class SwatchIcon(private val color: Color?, private val selected: Boolean) : Icon {

    private val size: Int get() = JBUIScale.scale(14)

    override fun getIconWidth(): Int = size

    override fun getIconHeight(): Int = size

    override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val d = size - JBUI.scale(3)
            val left = x + JBUIScale.scale(1.5f)
            val top = y + JBUIScale.scale(1.5f)
            if (color == null) {
                g2.color = UIUtil.getLabelDisabledForeground()
                g2.stroke = BasicStroke(JBUIScale.scale(1.2f))
                g2.drawOval(left.toInt(), top.toInt(), d, d)
            } else {
                g2.color = color
                g2.fillOval(left.toInt(), top.toInt(), d, d)
                g2.color = Color(255, 255, 255, 60)
                g2.fillOval(left.toInt() + 1, top.toInt() + 1, d / 2, d / 2)
            }
            if (selected) {
                paintCheck(g2, left, top, d.toFloat(), color)
            }
        } finally {
            g2.dispose()
        }
    }

    /** 对勾颜色按色块亮度取黑/白，浅色（琥珀、粉）上也能看清。 */
    private fun paintCheck(g: Graphics2D, left: Float, top: Float, d: Float, fill: Color?) {
        val checkColor = if (fill == null) {
            UIUtil.getLabelForeground()
        } else {
            val luminance = 0.299 * fill.red + 0.587 * fill.green + 0.114 * fill.blue
            if (luminance > 160) Color(0x1F2328) else Color.WHITE
        }
        g.color = checkColor
        g.stroke = BasicStroke(JBUIScale.scale(1.5f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        val cx = left + d / 2
        val cy = top + d / 2
        val one = d * 0.18f
        g.drawPolyline(
            intArrayOf(
                (cx - one * 1.6f).toInt(),
                (cx - one * 0.2f).toInt(),
                (cx + one * 1.5f).toInt()
            ),
            intArrayOf(
                (cy + one * 0.1f).toInt(),
                (cy + one * 1.1f).toInt(),
                (cy - one * 1.0f).toInt()
            ),
            3
        )
    }
}

/** 同色剪影内部的线条/镂空叠色：浅色上用深色线，深色上用浅色线。 */
private fun overlayOn(color: Color): Color {
    val luminance = 0.299 * color.red + 0.587 * color.green + 0.114 * color.blue
    return if (luminance > 150) Color(0, 0, 0, 80) else Color(255, 255, 255, 100)
}

private fun darken(color: Color, factor: Float): Color = Color(
    (color.red * factor).toInt().coerceIn(0, 255),
    (color.green * factor).toInt().coerceIn(0, 255),
    (color.blue * factor).toInt().coerceIn(0, 255),
    color.alpha
)
