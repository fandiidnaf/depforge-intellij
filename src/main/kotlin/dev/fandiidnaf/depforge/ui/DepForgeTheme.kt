package dev.fandiidnaf.depforge.ui

import com.intellij.ui.JBColor
import com.intellij.util.ui.JBUI
import dev.fandiidnaf.depforge.model.ModuleInfo
import dev.fandiidnaf.depforge.writer.PlannedDependencyInsert
import dev.fandiidnaf.depforge.writer.PlannedPluginInsert
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Cursor
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JLabel
import javax.swing.JPanel

object DepForgeColors {
    val recipeBg = JBColor(Color(0xDBEAFE), Color(0x1E3A5F))
    val recipeFg = JBColor(Color(0x1D4ED8), Color(0x93C5FD))

    val googleBg = JBColor(Color(0xDCFCE7), Color(0x1B3B2B))
    val googleFg = JBColor(Color(0x15803D), Color(0x86EFAC))

    val mavenBg = JBColor(Color(0xE0E7FF), Color(0x2A2D4F))
    val mavenFg = JBColor(Color(0x4338CA), Color(0xA5B4FC))

    val portalBg = JBColor(Color(0xF3E8FF), Color(0x3B2354))
    val portalFg = JBColor(Color(0x7E22CE), Color(0xD8B4FE))

    val bomBg = JBColor(Color(0xFEF3C7), Color(0x453212))
    val bomFg = JBColor(Color(0xB45309), Color(0xFCD34D))

    val jitpackBg = JBColor(Color(0xCCFBF1), Color(0x143D38))
    val jitpackFg = JBColor(Color(0x0F766E), Color(0x5EEAD4))

    val warningBg = JBColor(Color(0xFEE2E2), Color(0x4A1D24))
    val warningFg = JBColor(Color(0xB91C1C), Color(0xFCA5A5))

    val neutralBg = JBColor(Color(0xF1F5F9), Color(0x2B303B))
    val neutralFg = JBColor(Color(0x475569), Color(0xCBD5E1))

    val chipSelectedBg = JBColor(Color(0x2563EB), Color(0x3B82F6))
    val chipSelectedFg = Color.WHITE
    val cardBorder = JBColor(Color(0xCBD5E1), Color(0x3E4451))
    val cardSelectedBg = JBColor(Color(0xEFF6FF), Color(0x253248))
}

class PillBadge(
    text: String,
    private var pillBg: Color = DepForgeColors.neutralBg,
    private var pillFg: Color = DepForgeColors.neutralFg,
    private val arc: Int = 10,
    fontSizeOffset: Float = -1.5f
) : JLabel(text) {

    init {
        isOpaque = false
        foreground = pillFg
        font = font.deriveFont(Font.BOLD, (font.size2D + fontSizeOffset).coerceAtLeast(10f))
        border = JBUI.Borders.empty(2, 7, 2, 7)
    }

    fun updateStyle(text: String, bg: Color, fg: Color) {
        this.text = text
        this.pillBg = bg
        this.pillFg = fg
        this.foreground = fg
        repaint()
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g2.color = pillBg
        g2.fillRoundRect(0, 0, width - 1, height - 1, arc, arc)
        g2.dispose()
        super.paintComponent(g)
    }
}

class FilterChipBar<T>(
    items: List<Pair<T, String>>,
    initial: T,
    private val onSelected: (T) -> Unit
) : JPanel(FlowLayout(FlowLayout.LEFT, 5, 2)) {

    private var selected: T = initial
    private val chips = linkedMapOf<T, ChipLabel>()

    init {
        isOpaque = false
        for ((value, label) in items) {
            val chip = ChipLabel(label, value == initial).apply {
                addMouseListener(object : MouseAdapter() {
                    override fun mouseClicked(e: MouseEvent) {
                        select(value)
                        onSelected(value)
                    }
                })
            }
            chips[value] = chip
            add(chip)
        }
    }

    fun select(value: T) {
        selected = value
        chips.forEach { (k, chip) ->
            chip.isActive = (k == value)
            chip.repaint()
        }
    }

    private class ChipLabel(text: String, var isActive: Boolean) : JLabel(text) {
        init {
            isOpaque = false
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            font = font.deriveFont(if (isActive) Font.BOLD else Font.PLAIN, (font.size2D - 1f).coerceAtLeast(11f))
            border = JBUI.Borders.empty(3, 9, 3, 9)
        }

        override fun paintComponent(g: Graphics) {
            val g2 = g.create() as Graphics2D
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            if (isActive) {
                g2.color = DepForgeColors.chipSelectedBg
                g2.fillRoundRect(0, 0, width - 1, height - 1, 14, 14)
                foreground = DepForgeColors.chipSelectedFg
            } else {
                g2.color = DepForgeColors.neutralBg
                g2.fillRoundRect(0, 0, width - 1, height - 1, 14, 14)
                g2.color = DepForgeColors.cardBorder
                g2.stroke = BasicStroke(1f)
                g2.drawRoundRect(0, 0, width - 1, height - 1, 14, 14)
                foreground = DepForgeColors.neutralFg
            }
            g2.dispose()
            super.paintComponent(g)
        }

        override fun getPreferredSize(): Dimension = super.getPreferredSize()
    }
}

data class StagedForgeItem(
    val id: String,
    val label: String,
    val targetModule: ModuleInfo,
    val plugins: List<PlannedPluginInsert>,
    val dependencies: List<PlannedDependencyInsert>
)

class ForgeQueueModel {
    private val items = linkedMapOf<String, StagedForgeItem>()

    fun addOrReplace(item: StagedForgeItem) {
        items[item.id] = item
    }

    fun remove(id: String) {
        items.remove(id)
    }

    fun clear() {
        items.clear()
    }

    fun all(): List<StagedForgeItem> = items.values.toList()

    fun size(): Int = items.size
}
