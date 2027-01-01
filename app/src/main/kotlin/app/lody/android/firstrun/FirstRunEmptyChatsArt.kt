package app.lody.android.firstrun

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.dp
import app.lody.android.designsystem.LodyTheme

private const val WIDTH = 176f
private const val HEIGHT = 138f
private const val DEPTH = 4f

/** The shear of the connect page's devices, around the middle of this smaller picture. */
private val shear = Matrix().apply { this[0, 1] = -0.17f; this[3, 1] = 0.17f * WIDTH / 2 }

/** One side runs straight down into a tail, as in the Chats tab icon. */
private fun bubble(box: Rect, tailOnLeft: Boolean) = Path().apply {
    val turn = 36f
    val tip = Offset(box.left, box.bottom + 14)
    moveTo(tip.x, tip.y - 5)
    lineTo(box.left, box.top + turn / 2)
    arcTo(Rect(box.left, box.top, box.left + turn, box.top + turn), 180f, 90f, false)
    arcTo(Rect(box.right - turn, box.top, box.right, box.top + turn), 270f, 90f, false)
    arcTo(Rect(box.right - turn, box.bottom - turn, box.right, box.bottom), 0f, 90f, false)
    lineTo(box.left + 18, box.bottom)
    lineTo(tip.x + 4.5f, tip.y - 3.5f)
    quadraticTo(tip.x, tip.y, tip.x, tip.y - 5)
    close()
    if (!tailOnLeft) transform(Matrix().apply { this[0, 0] = -1f; this[3, 0] = box.left + box.right })
}

private val backBox = Rect(62f, 18f, 166f, 80f)
private val frontBox = Rect(12f, 58f, 104f, 112f)
private val back = bubble(backBox, tailOnLeft = false)
private val front = bubble(frontBox, tailOnLeft = true)

/** Two blank messages, drawn like the devices on the connect page: a face and a thin body behind it. */
@Composable
internal fun FirstRunEmptyChatsArt() {
    val colors = LodyTheme.colors
    val line = Stroke(1f, join = StrokeJoin.Round)

    fun DrawScope.message(path: Path, box: Rect) {
        for (offset in listOf(DEPTH, 0f)) withTransform({ translate(-offset, -offset) }) {
            // Each face hides the lines behind it.
            drawPath(path, colors.bgBase)
            drawPath(path, colors.iconSecondary, style = line)
        }
        val inner = box.deflate(5f)
        drawRoundRect(colors.borderDefault, inner.topLeft, inner.size, CornerRadius(13f), line)
    }

    Canvas(Modifier.size(WIDTH.dp, HEIGHT.dp)) {
        val unit = density
        withTransform({
            scale(unit, unit, Offset.Zero)
            transform(shear)
        }) {
            message(back, backBox)
            message(front, frontBox)
        }
    }
}
