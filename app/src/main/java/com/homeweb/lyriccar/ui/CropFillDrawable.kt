package com.homeweb.lyriccar.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable

/**
 * 壁纸的绘制方式：按窗口比例「居中裁切」，不再拉伸。
 *
 * 以前用 BitmapDrawable + Gravity.FILL，竖屏或分屏时图会被横向压扁；
 * 现在每次都按当前 bounds 算一块和窗口同比例的区域画进去，多出来的部分裁掉，
 * 所以任何窗口比例下图片都保持原来的比例。
 *
 * [focusX] / [focusY] 是用户选的「中心点」（0..1），[zoom] 是取景倍率：
 * 1 表示刚好铺满，越大裁得越紧。
 */
class CropFillDrawable(
    private val bitmap: Bitmap,
    private val focusX: Float,
    private val focusY: Float,
    private val zoom: Float,
    private val anchorX: Float = focusX,
    private val anchorY: Float = focusY,
) : Drawable() {

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val src = RectF()
    private val dst = RectF()

    override fun onBoundsChange(bounds: Rect) {
        dst.set(bounds)
        src.set(
            sourceRect(
                bitmap.width, bitmap.height, bounds.width(), bounds.height(),
                focusX, focusY, zoom, anchorX, anchorY,
            ),
        )
    }

    override fun draw(canvas: Canvas) {
        if (bitmap.isRecycled || dst.width() <= 0f || dst.height() <= 0f) return
        if (src.width() <= 0f || src.height() <= 0f) {
            src.set(0f, 0f, bitmap.width.toFloat(), bitmap.height.toFloat())
        }
        // 裁切 + 缩放用 canvas 变换来做，省掉 Rect 取整带来的 1px 抖动。
        val scale = dst.width() / src.width()
        canvas.save()
        canvas.clipRect(dst)
        canvas.translate(dst.left - src.left * scale, dst.top - src.top * scale)
        canvas.scale(scale, scale)
        canvas.drawBitmap(bitmap, 0f, 0f, paint)
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    companion object {
        /**
         * 算出要显示的原图区域：和窗口同比例、以中心点为中心、完全落在图片内。
         *
         * 先按「铺满」求一块基准区域（短边对齐），再按 zoom 缩紧；中心点贴边时
         * 往回收，保证区域不会超出图片。
         */
        fun sourceRect(
            bitmapWidth: Int,
            bitmapHeight: Int,
            viewWidth: Int,
            viewHeight: Int,
            focusX: Float,
            focusY: Float,
            zoom: Float,
            anchorX: Float = focusX,
            anchorY: Float = focusY,
        ): RectF {
            if (bitmapWidth <= 0 || bitmapHeight <= 0 || viewWidth <= 0 || viewHeight <= 0) {
                return RectF()
            }
            val viewAspect = viewWidth.toFloat() / viewHeight
            var width = bitmapWidth.toFloat()
            var height = bitmapHeight.toFloat()
            if (width / height > viewAspect) {
                width = height * viewAspect
            } else {
                height = width / viewAspect
            }
            val safeZoom = zoom.coerceIn(1f, 4f)
            width /= safeZoom
            height /= safeZoom
            val centerX = focusX.coerceIn(0f, 1f) * bitmapWidth
            val centerY = focusY.coerceIn(0f, 1f) * bitmapHeight
            var left = (centerX - width / 2f).coerceIn(0f, bitmapWidth - width)
            var top = (centerY - height / 2f).coerceIn(0f, bitmapHeight - height)
            // 锚点在方框外时，把框整体挪到刚好把它包进来为止（只挪最少的那点距离）。
            val axPx = anchorX.coerceIn(0f, 1f) * bitmapWidth
            val ayPx = anchorY.coerceIn(0f, 1f) * bitmapHeight
            if (axPx < left) left = axPx
            if (axPx > left + width) left = axPx - width
            if (ayPx < top) top = ayPx
            if (ayPx > top + height) top = ayPx - height
            left = left.coerceIn(0f, bitmapWidth - width)
            top = top.coerceIn(0f, bitmapHeight - height)
            return RectF(left, top, left + width, top + height)
        }
    }
}
