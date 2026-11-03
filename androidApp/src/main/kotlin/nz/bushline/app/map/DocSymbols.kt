package nz.bushline.app.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import androidx.core.graphics.createBitmap
import org.maplibre.android.maps.Style

/**
 * The campsite mark: a tent ruled in bark ink on paper, beside the hut's solid ink dot, so the two
 * read apart at a glance and both survive on aerial photos through their white edge.
 */
object DocSymbols {
    private const val INK = 0xFF2A211B.toInt()
    private const val PAPER = 0xFFFFFFFF.toInt()

    fun install(style: Style, density: Float) {
        if (style.getImage(AlidadeStyle.TENT_IMAGE) == null) style.addImage(AlidadeStyle.TENT_IMAGE, tent(density))
    }

    fun tent(density: Float): Bitmap {
        val w = 20f * density
        val h = 17f * density
        val bitmap = createBitmap(w.toInt(), h.toInt())
        val c = Canvas(bitmap)
        val inset = 2.4f * density
        val outline = Path().apply {
            moveTo(w / 2, inset)
            lineTo(w - inset, h - inset)
            lineTo(inset, h - inset)
            close()
        }
        val door = Path().apply {
            moveTo(w / 2 - 2.6f * density, h - inset)
            lineTo(w / 2, h - inset - 5.2f * density)
            lineTo(w / 2 + 2.6f * density, h - inset)
        }
        fun paint(style: Paint.Style, colour: Int, width: Float = 0f) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = style; color = colour; strokeWidth = width; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
        }
        c.drawPath(outline, paint(Paint.Style.STROKE, PAPER, 4.4f * density))
        c.drawPath(outline, paint(Paint.Style.FILL, PAPER))
        c.drawPath(outline, paint(Paint.Style.STROKE, INK, 1.8f * density))
        c.drawPath(door, paint(Paint.Style.FILL, INK))
        return bitmap
    }
}
