package com.skd.notebook.ui

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.util.AttributeSet
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import com.skd.notebook.R

/**
 * The floating "New Note" / "New Folder" button, drawn as a small spiral notebook: a front cover over a few
 * pages and a back cover, binding rings down the spine and a bookmark ribbon hanging below. A line all round it,
 * light on light screens and dark on dark ones, keeps it clear of note cards of any color.
 * Whatever it holds (the "+") is centered on the cover, to the right of the spine.
 *
 * Everything is measured from the button's width, so it looks the same at any size. Give it a width of about
 * six parts to seven of height.
 */
class NotebookButton @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    /** The part of the front cover to the right of the spine, from [faceLeft] to [faceRight] (pixels). */
    var faceLeft = 0f
        private set
    val faceRight: Float get() = cover.right

    private val cover = RectF()
    private val back = RectF()

    private val coverPath = Path()
    private val backPath = Path()
    private val pagesPath = Path()
    private val sheetPath = Path()
    private val spinePath = Path()
    private val rimPath = Path()
    private val ribbonPath = Path()
    private val crease = RectF()

    private fun colorOf(id: Int) = ContextCompat.getColor(context, id)
    private fun fill(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
    private fun stroke(color: Int) = fill(color).apply { style = Paint.Style.STROKE }

    private val edgePaint = stroke(colorOf(R.color.notebook_edge)).apply { strokeJoin = Paint.Join.ROUND }
    private val backPaint = fill(colorOf(R.color.notebook_back))
    private val pagePaint = fill(colorOf(R.color.notebook_page))
    private val sheetPaint = stroke(colorOf(R.color.notebook_page_line))
    private val ribbonPaint = fill(colorOf(R.color.notebook_ribbon))
    private val coverPaint = fill(colorOf(R.color.fab_home_mid))
    private val spinePaint = fill(colorOf(R.color.notebook_spine))
    private val creasePaint = fill(CREASE_LIGHT)
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = stroke(RIM_LIGHT)
    private val holePaint = fill(colorOf(R.color.notebook_hole))
    private val ringPaint = stroke(colorOf(R.color.notebook_ring)).apply { strokeCap = Paint.Cap.ROUND }
    private val ringShadePaint = stroke(colorOf(R.color.notebook_ring_shade)).apply { strokeCap = Paint.Cap.ROUND }
    private val ringEdgePaint = stroke(colorOf(R.color.notebook_ring_edge)).apply { strokeCap = Paint.Cap.ROUND }

    private var bigRadius = 0f
    private var edge = 0f
    private var pressAnimator: ObjectAnimator? = null

    init {
        setWillNotDraw(false)
        if (Build.VERSION.SDK_INT >= 28) {
            val glow = colorOf(R.color.fab_home_glow)
            outlineSpotShadowColor = glow
            outlineAmbientShadowColor = glow
        }
        // The shadow follows the closed book and the line round it; the rings and the ribbon stick out of it.
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                if (back.isEmpty) return
                outline.setRoundRect(
                    (cover.left - edge).toInt(), (cover.top - edge).toInt(),
                    (back.right + edge).toInt(), (back.bottom + edge).toInt(), bigRadius + edge
                )
            }
        }
        // The touch ripple stays on the front cover.
        foreground = RippleDrawable(ColorStateList.valueOf(colorOf(R.color.notebook_ripple)), null, CoverMask())
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val width = w.toFloat()
        val height = h.toFloat()
        edge = width * 0.04f                 // the line round the book
        val ringReach = width * 0.085f       // how far the rings stick out to the left of the cover
        val depth = width * 0.075f           // how much of the pages and back cover shows right and below
        val ribbonDrop = height * 0.12f      // room under the book for the ribbon
        val small = width * 0.065f           // corners at the spine
        bigRadius = width * 0.14f            // corners at the opening edge

        cover.set(edge + ringReach, edge, width - depth - edge, height - ribbonDrop - depth)
        back.set(cover.left + depth * 0.5f, cover.top + depth * 0.9f, width - edge, cover.bottom + depth)
        val pages = RectF(back.left, cover.top + depth * 0.45f, back.right - depth * 0.28f, cover.bottom + depth * 0.72f)
        // One line along the open edges, so the pages read as several sheets.
        val sheet = RectF(
            pages.left, pages.top,
            pages.right - (pages.right - cover.right) * 0.36f, pages.bottom - (pages.bottom - cover.bottom) * 0.36f
        )
        val spineWidth = cover.width() * 0.23f
        faceLeft = cover.left + spineWidth

        backPath.book(back, small, bigRadius)
        pagesPath.book(pages, small, bigRadius * 0.85f)
        sheetPath.book(sheet, small, bigRadius * 0.85f)
        coverPath.book(cover, small, bigRadius)
        sheetPaint.strokeWidth = width * 0.009f
        edgePaint.strokeWidth = edge * 2f    // half of it is hidden under the book itself

        // The spine is the cover's own left strip, so it keeps the cover's rounded corners.
        spinePath.reset()
        spinePath.addRect(cover.left, cover.top, faceLeft, cover.bottom, Path.Direction.CW)
        spinePath.op(coverPath, Path.Op.INTERSECT)
        crease.set(faceLeft, cover.top, faceLeft + width * 0.015f, cover.bottom)

        rimPaint.strokeWidth = width * 0.014f
        val inset = rimPaint.strokeWidth / 2f
        rimPath.book(RectF(cover).apply { inset(inset, inset) }, small, bigRadius)

        // A bookmark: it comes out from under the cover and ends in a notch.
        val ribbonWidth = width * 0.15f
        val ribbonLeft = cover.left + cover.width() * 0.66f
        ribbonPath.reset()
        ribbonPath.moveTo(ribbonLeft, cover.bottom - width * 0.18f)
        ribbonPath.lineTo(ribbonLeft + ribbonWidth, cover.bottom - width * 0.18f)
        val ribbonEnd = height - edge
        ribbonPath.lineTo(ribbonLeft + ribbonWidth, ribbonEnd)
        ribbonPath.lineTo(ribbonLeft + ribbonWidth / 2f, ribbonEnd - ribbonWidth * 0.48f)
        ribbonPath.lineTo(ribbonLeft, ribbonEnd)
        ribbonPath.close()
        ribbonPaint.shader = LinearGradient(
            ribbonLeft, 0f, ribbonLeft + ribbonWidth, 0f,
            colorOf(R.color.notebook_ribbon), colorOf(R.color.notebook_ribbon_shade), Shader.TileMode.CLAMP
        )

        coverPaint.shader = LinearGradient(
            cover.left, cover.top, cover.right, cover.bottom,
            intArrayOf(colorOf(R.color.fab_home_start), colorOf(R.color.fab_home_mid), colorOf(R.color.fab_home_end)),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
        )
        // Light falling from above, fading out toward the middle of the cover.
        sheenPaint.shader = LinearGradient(
            0f, cover.top, 0f, cover.top + cover.height() * 0.55f, SHEEN_TOP, 0x00FFFFFF, Shader.TileMode.CLAMP
        )

        ringPaint.strokeWidth = width * RING_THICKNESS
        ringShadePaint.strokeWidth = width * RING_THICKNESS
        ringEdgePaint.strokeWidth = width * (RING_THICKNESS + RING_EDGE * 2f)
        invalidateOutline()
    }

    /** A rectangle with tighter corners on the left (the spine) than on the right, like a bound book. */
    private fun Path.book(bounds: RectF, left: Float, right: Float) {
        reset()
        addRoundRect(bounds, floatArrayOf(left, left, right, right, right, right, left, left), Path.Direction.CW)
    }

    /** The "+" sits in the middle of the cover's face, not of the whole button. */
    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val centerX = ((faceLeft + faceRight) / 2f).toInt()
        val centerY = cover.centerY().toInt()
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            val x = centerX - child.measuredWidth / 2
            val y = centerY - child.measuredHeight / 2
            child.layout(x, y, x + child.measuredWidth, y + child.measuredHeight)
        }
    }

    override fun onDraw(canvas: Canvas) {
        // The line round the book goes down first, so only the part outside the book is left showing.
        canvas.drawPath(backPath, edgePaint)
        canvas.drawPath(coverPath, edgePaint)
        canvas.drawPath(ribbonPath, edgePaint)
        canvas.drawPath(backPath, backPaint)
        canvas.drawPath(pagesPath, pagePaint)
        canvas.drawPath(sheetPath, sheetPaint)
        canvas.drawPath(ribbonPath, ribbonPaint)
        canvas.drawPath(coverPath, coverPaint)
        canvas.drawPath(spinePath, spinePaint)
        canvas.drawRect(crease, creasePaint)
        canvas.drawPath(coverPath, sheenPaint)
        canvas.drawPath(rimPath, rimPaint)
        drawRings(canvas)
    }

    /**
     * Each ring comes out of a punched hole in the spine and loops past the left edge. A shade below rounds it,
     * and a darker line round both keeps it visible against a pale background.
     */
    private fun drawRings(canvas: Canvas) {
        val thickness = ringPaint.strokeWidth
        val start = ringEdgePaint.strokeWidth / 2f
        val hole = cover.left + (faceLeft - cover.left) * 0.66f
        RING_HEIGHTS.forEach { at ->
            val y = cover.top + cover.height() * at
            val shadeY = y + thickness * 0.35f
            canvas.drawCircle(hole, y, thickness * 0.72f, holePaint)
            canvas.drawLine(start, y, hole, y, ringEdgePaint)
            canvas.drawLine(start, shadeY, hole, shadeY, ringEdgePaint)
            canvas.drawLine(start, shadeY, hole, shadeY, ringShadePaint)
            canvas.drawLine(start, y, hole, y, ringPaint)
        }
    }

    override fun setPressed(pressed: Boolean) {
        val changed = isPressed != pressed
        super.setPressed(pressed)
        if (changed) animatePress(pressed)
    }

    /**
     * A little squeeze while the button is held, and a springy return. This is an ObjectAnimator on purpose:
     * the tuck-away uses view.animate(), which cancels anything else on the same view and could leave the button
     * stuck at a smaller size.
     */
    private fun animatePress(down: Boolean) {
        pressAnimator?.cancel()
        val target = if (down) PRESSED_SCALE else 1f
        pressAnimator = ObjectAnimator.ofPropertyValuesHolder(
            this,
            PropertyValuesHolder.ofFloat(SCALE_X, target),
            PropertyValuesHolder.ofFloat(SCALE_Y, target)
        ).apply {
            duration = if (down) 90L else 240L
            interpolator = if (down) DecelerateInterpolator() else OvershootInterpolator(2.6f)
            start()
        }
    }

    /** The shape the ripple is clipped to. */
    private inner class CoverMask : Drawable() {
        private val paint = fill(Color.WHITE)
        override fun draw(canvas: Canvas) = canvas.drawPath(coverPath, paint)
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(colorFilter: ColorFilter?) {}

        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
}

private const val PRESSED_SCALE = 0.92f
private const val RING_THICKNESS = 0.054f
/** The darker line round each ring; like the thickness, a fraction of the button's width. */
private const val RING_EDGE = 0.02f
/** Where the rings sit, as fractions of the cover's height. */
private val RING_HEIGHTS = floatArrayOf(0.17f, 0.39f, 0.61f, 0.83f)

// Light painted over the cover's colors (the same in light and dark themes).
private const val CREASE_LIGHT = 0x4DFFFFFF
private const val SHEEN_TOP = 0x4DFFFFFF
private const val RIM_LIGHT = 0x61FFFFFF
