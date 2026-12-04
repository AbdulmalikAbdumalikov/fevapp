package uz.selerown.fevapp.engine.render

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import uz.selerown.fevapp.core.model.Keyframe
import uz.selerown.fevapp.core.model.TextAnimation
import uz.selerown.fevapp.core.model.TextClip
import uz.selerown.fevapp.core.model.TextFont
import uz.selerown.fevapp.core.model.stateAt
import kotlin.math.ceil
import kotlin.math.min

/**
 * Draws text clips onto an Android [Canvas] of the output frame size. The
 * SAME code draws the editor preview and the exported video, so both look
 * identical.
 */
object TextRenderer {

    private const val MAX_WIDTH = 0.9f
    private const val BOX_COLOR = 0x99000000.toInt()
    private const val SHADOW_COLOR = 0xAA000000.toInt()

    /** Length of the in and out parts of an animation. */
    const val ANIMATION_US = 400_000L

    /**
     * Alpha (0..1), scale, shifts (fractions of the frame), clockwise rotation
     * in degrees and the shown part of the text (0..1) of a clip at a time.
     */
    data class Motion(
        val alpha: Float,
        val scale: Float,
        val shiftY: Float,
        val shiftX: Float = 0f,
        val rotation: Float = 0f,
        val reveal: Float = 1f,
    ) {
        companion object {
            val STILL = Motion(1f, 1f, 0f)
        }
    }

    /** Typing takes longer than the other entrances. */
    private const val TYPEWRITER_US = 1_200_000L

    /** Where [clip] is in its animation at timeline time [timeUs] (null = no animation). */
    fun motion(clip: TextClip, timeUs: Long?): Motion {
        if (timeUs == null || clip.style.animation == TextAnimation.NONE) return Motion.STILL
        val length = minOf(ANIMATION_US, clip.durationUs / 2).coerceAtLeast(1)
        val inT = ((timeUs - clip.startUs).toFloat() / length).coerceIn(0f, 1f)
        val typeLength = minOf(TYPEWRITER_US, clip.durationUs / 2).coerceAtLeast(1)
        val typeT = ((timeUs - clip.startUs).toFloat() / typeLength).coerceIn(0f, 1f)
        val outT = ((clip.endUs - timeUs).toFloat() / length).coerceIn(0f, 1f)
        val ease = { t: Float -> 1f - (1f - t) * (1f - t) } // ease-out
        val visible = minOf(ease(inT), ease(outT))
        return when (clip.style.animation) {
            TextAnimation.NONE -> Motion.STILL
            TextAnimation.FADE -> Motion(visible, 1f, 0f)
            TextAnimation.POP -> Motion(visible, 0.6f + 0.4f * ease(inT), 0f)
            TextAnimation.SLIDE_UP -> Motion(visible, 1f, 0.06f * (1f - ease(inT)))
            TextAnimation.SLIDE_DOWN -> Motion(visible, 1f, -0.06f * (1f - ease(inT)))
            TextAnimation.SLIDE_LEFT -> Motion(visible, 1f, 0f, shiftX = 0.2f * (1f - ease(inT)))
            TextAnimation.ZOOM_OUT -> Motion(visible, 1.5f - 0.5f * ease(inT), 0f)
            TextAnimation.SPIN -> Motion(visible, 0.5f + 0.5f * ease(inT), 0f, rotation = -180f * (1f - ease(inT)))
            TextAnimation.BOUNCE -> Motion(visible, 0.4f + 0.6f * backOut(inT), 0f)
            TextAnimation.TYPEWRITER -> Motion(ease(outT), 1f, 0f, reveal = typeT)
        }
    }

    /** Ease-out that overshoots a little before settling (a soft bounce). */
    private fun backOut(t: Float): Float {
        val c1 = 1.70158f
        val u = t - 1f
        return 1f + (c1 + 1f) * u * u * u + c1 * u * u
    }

    /**
     * Draws [clips]. With [timeUs] (timeline time) in/out animations are
     * applied; without it every clip is drawn still.
     */
    fun draw(canvas: Canvas, width: Int, height: Int, clips: List<TextClip>, timeUs: Long? = null) {
        if (width <= 0 || height <= 0) return
        clips.forEach { clip ->
            val (animated, k) = animated(clip, timeUs)
            val motion = motion(clip, timeUs)
            drawOne(canvas, width, height, animated, motion.copy(alpha = motion.alpha * k.alpha, rotation = motion.rotation + k.rotation))
        }
    }

    private val NO_KEYFRAME = Keyframe(0, 0f, 0f, 0f, 1f, 0f)

    /** The clip with its keyframed position/size at [timeUs], plus the keyframe (opacity, rotation). */
    private fun animated(clip: TextClip, timeUs: Long?): Pair<TextClip, Keyframe> {
        if (timeUs == null || clip.keyframes.isEmpty()) return clip to NO_KEYFRAME
        val k = clip.stateAt(timeUs)
        return clip.copy(style = clip.style.copy(positionX = k.x, positionY = k.y, sizeFraction = k.scale)) to k
    }

    private fun drawOne(canvas: Canvas, width: Int, height: Int, clip: TextClip, motion: Motion) {
        if (motion.alpha <= 0f) return
        val alpha = (motion.alpha * 255).toInt()
        val style = clip.style
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = style.color
            textSize = style.sizeFraction * min(width, height)
            typeface = typeface(style.font, style.bold)
            // Without a box, a soft shadow keeps text readable on bright video.
            if (!style.background) setShadowLayer(textSize * 0.08f, 0f, 0f, SHADOW_COLOR)
            this.alpha = Color.alpha(style.color) * alpha / 255
        }
        val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = BOX_COLOR
            this.alpha = Color.alpha(BOX_COLOR) * alpha / 255
        }
        val layoutWidth = (width * MAX_WIDTH).toInt()
        // Typewriter: only the first part of the text is laid out and drawn.
        val text = if (motion.reveal >= 1f) clip.text else clip.text.take(ceil(clip.text.length * motion.reveal).toInt())
        if (text.isEmpty()) return
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, layoutWidth)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setIncludePad(false)
            .build()
        val contentWidth = (0 until layout.lineCount).maxOf { layout.getLineWidth(it) }
        // Horizontal center, kept so the text never leaves the frame.
        val pad = paint.textSize * 0.3f
        val halfWidth = contentWidth / 2f + if (style.background) pad else 0f
        val centerX = if (halfWidth * 2 >= width) {
            width / 2f
        } else {
            (style.positionX * width).coerceIn(halfWidth, width - halfWidth)
        }
        val left = (width - layoutWidth) / 2f + (centerX - width / 2f)
        val top = (style.positionY * height - layout.height / 2f)
            .coerceIn(0f, (height - layout.height).coerceAtLeast(0).toFloat()) + motion.shiftY * height
        canvas.save()
        if (motion.shiftX != 0f) canvas.translate(motion.shiftX * width, 0f)
        val centerY = top + layout.height / 2f
        if (motion.rotation != 0f) canvas.rotate(motion.rotation, centerX, centerY)
        canvas.scale(motion.scale, motion.scale, centerX, centerY)

        if (style.background) {
            val box = RectF(
                centerX - contentWidth / 2f - pad,
                top - pad / 2f,
                centerX + contentWidth / 2f + pad,
                top + layout.height + pad / 2f,
            )
            canvas.drawRoundRect(box, pad, pad, boxPaint)
        }
        canvas.translate(left, top)
        if (style.stroke) {
            // Outline pass first (with the shadow), then the letters on top.
            val fillColor = paint.color
            val fillAlpha = paint.alpha
            paint.style = Paint.Style.STROKE
            paint.strokeJoin = Paint.Join.ROUND
            paint.strokeWidth = paint.textSize * style.strokeWidth
            paint.color = style.strokeColor
            paint.alpha = Color.alpha(style.strokeColor) * alpha / 255
            layout.draw(canvas)
            paint.style = Paint.Style.FILL
            paint.clearShadowLayer()
            paint.color = fillColor
            paint.alpha = fillAlpha
        }
        layout.draw(canvas)
        canvas.restore()
    }

    /**
     * Where [clip] is drawn in a [width]×[height] frame (without animation),
     * used to hit-test taps on the preview.
     */
    fun bounds(clip: TextClip, width: Int, height: Int, timeUs: Long? = null): RectF {
        val style = animated(clip, timeUs).first.style
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = style.sizeFraction * min(width, height)
            typeface = typeface(style.font, style.bold)
        }
        val layoutWidth = (width * MAX_WIDTH).toInt().coerceAtLeast(1)
        val layout = StaticLayout.Builder.obtain(clip.text, 0, clip.text.length, paint, layoutWidth)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setIncludePad(false)
            .build()
        val contentWidth = (0 until layout.lineCount).maxOf { layout.getLineWidth(it) }
        val pad = paint.textSize * 0.3f
        val halfWidth = contentWidth / 2f + pad
        val centerX = if (halfWidth * 2 >= width) width / 2f else (style.positionX * width).coerceIn(halfWidth, width - halfWidth)
        val top = (style.positionY * height - layout.height / 2f).coerceIn(0f, (height - layout.height).coerceAtLeast(0).toFloat())
        return RectF(centerX - halfWidth, top - pad, centerX + halfWidth, top + layout.height + pad)
    }

    private var manrope: Typeface? = null

    /** Loads the bundled font once (called from Application.onCreate). */
    fun installFonts(context: Context) {
        if (manrope == null) manrope = runCatching { context.resources.getFont(R.font.text_manrope) }.getOrNull()
    }

    private fun typeface(font: TextFont, bold: Boolean): Typeface {
        val family = when (font) {
            TextFont.SANS -> Typeface.SANS_SERIF
            TextFont.SERIF -> Typeface.SERIF
            TextFont.MONO -> Typeface.MONOSPACE
            TextFont.MANROPE -> manrope ?: Typeface.SANS_SERIF
            TextFont.CURSIVE -> Typeface.create("cursive", Typeface.NORMAL)
            TextFont.CASUAL -> Typeface.create("casual", Typeface.NORMAL)
            TextFont.CONDENSED -> Typeface.create("sans-serif-condensed", Typeface.NORMAL)
        }
        return Typeface.create(family, if (bold) Typeface.BOLD else Typeface.NORMAL)
    }
}
