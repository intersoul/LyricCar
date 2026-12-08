package com.homeweb.lyriccar.ui

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.view.Gravity
import android.view.ScaleGestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.homeweb.lyriccar.data.Diagnostics
import com.homeweb.lyriccar.data.carlyricDirectory
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import kotlin.math.max
import kotlin.math.min

/**
 * 背景图片的读取 / 保存。
 *
 * 从系统选择器拿到的是 Uri，这里先落到缓存文件（顺便按 EXIF 转正），
 * 解码时限制到 2048px 以内；用户框好区域后按屏幕大小压成 JPEG 存进
 * 应用私有目录，从此不再需要读外部文件。
 */
object BackgroundImages {

    const val FILE_NAME = com.homeweb.lyriccar.LyricCarApp.BACKGROUND_IMAGE_NAME

    /**
     * 上一次读取失败是不是「没有读权限」。
     * 界面据此决定要不要换一个选择器重试 —— 车机文件管理器的老毛病。
     */
    @Volatile
    var lastFailureWasPermission: Boolean = false
        private set

    /** 目标画面宽高比 = 屏幕宽高比。 */
    fun screenAspect(activity: Activity): Float {
        val metrics = activity.resources.displayMetrics
        if (metrics.heightPixels <= 0) return 16f / 9f
        return metrics.widthPixels.toFloat() / metrics.heightPixels.toFloat()
    }

    fun load(context: Context, uri: Uri): Bitmap? {
        val temp = File(context.cacheDir, "background_src")
        val source = openSource(context, uri) ?: run {
            temp.delete()
            return null
        }
        try {
            source.use { input ->
                temp.outputStream().use { output -> input.copyTo(output) }
            }
        } catch (error: Exception) {
            Diagnostics.log("[背景] 读取图片失败：$error")
            temp.delete()
            return null
        }
        val orientation = try {
            ExifInterface(temp.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(temp.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            com.homeweb.lyriccar.data.Diagnostics.log("[背景] 图片尺寸读不出来：${bounds.outWidth}x${bounds.outHeight}")
            temp.delete()
            return null
        }
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / sample > 2048) sample *= 2
        val decoded = try {
            BitmapFactory.decodeFile(
                temp.absolutePath,
                BitmapFactory.Options().apply { inSampleSize = sample },
            )
        } catch (error: Exception) {
            com.homeweb.lyriccar.data.Diagnostics.log("[背景] 解码失败：$error")
            null
        } finally {
            temp.delete()
        }
        return decoded?.let { rotate(it, orientation) }
    }

    /**
     * 打开选中的图片。
     *
     * 正常的系统选择器会把读权限一起授过来；但部分车机自带的文件管理器（实测 BYD）
     * 返回的是没授权的 content:// URI，会抛 SecurityException。这时退回按 raw 路径读文件
     * —— 只在旧系统（有存储权限）或自己应用目录下能奏效，失败就返回 null 让界面提示。
     */
    private fun openSource(context: Context, uri: Uri): InputStream? {
        lastFailureWasPermission = false

        // 直接给了文件路径的情况（相册、部分车机文件管理器会这么返回）。
        if (uri.scheme == "file") {
            val path = uri.path
            if (!path.isNullOrEmpty()) {
                try {
                    Diagnostics.log("[背景] 按 file:// 路径读取：$path")
                    return File(path).inputStream()
                } catch (error: Exception) {
                    Diagnostics.log("[背景] file:// 路径读不了：$error")
                }
            }
        }

        try {
            context.contentResolver.openInputStream(uri)?.let { return it }
        } catch (error: Exception) {
            if (error is SecurityException) lastFailureWasPermission = true
            Diagnostics.log("[背景] 选择器 URI 打不开：$error")
        }
        // 少数 provider 只实现了 openFileDescriptor，没实现 openInputStream。
        try {
            context.contentResolver.openFileDescriptor(uri, "r")?.let { descriptor ->
                Diagnostics.log("[背景] 改走 openFileDescriptor")
                return FileInputStream(descriptor.fileDescriptor)
            }
        } catch (error: Exception) {
            if (error is SecurityException) lastFailureWasPermission = true
            Diagnostics.log("[背景] openFileDescriptor 也不行：$error")
        }
        val segment = try {
            uri.lastPathSegment
        } catch (_: Exception) {
            null
        } ?: return null
        val path = if (segment.startsWith("raw:")) segment.removePrefix("raw:") else segment
        if (!path.startsWith("/")) return null
        return try {
            Diagnostics.log("[背景] 改从文件路径读取：$path")
            File(path).inputStream()
        } catch (error: Exception) {
            Diagnostics.log("[背景] 文件路径也读不了：$error")
            null
        }
    }

    private fun rotate(bitmap: Bitmap, orientation: Int): Bitmap {
        val degrees = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        if (degrees == 0f) return bitmap
        return try {
            val matrix = Matrix().apply { postRotate(degrees) }
            val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            if (rotated !== bitmap) bitmap.recycle()
            rotated
        } catch (_: Exception) {
            bitmap
        }
    }

    /** 已经保存好的背景图。长边超过 [MAX_EDGE] 时降采样，别把内存撑爆。 */
    fun loadSaved(context: Context): Bitmap? {
        val file = File(carlyricDirectory(context), FILE_NAME)
        if (!file.exists()) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / sample > MAX_EDGE) sample *= 2
            BitmapFactory.decodeFile(
                file.absolutePath,
                BitmapFactory.Options().apply { inSampleSize = sample },
            )
        } catch (_: Exception) {
            null
        }
    }

    /**
     * 按长边压成 JPEG（默认 2048）。
     *
     * 以前是「按屏幕宽度存成裁剪后的图」，转屏就只能从那张图里再取，像素不够；
     * 现在存整张、只缩到 2048，取景交给显示时算。
     */
    fun save(context: Context, bitmap: Bitmap, maxEdge: Int = MAX_EDGE): Boolean {
        val longest = max(bitmap.width, bitmap.height)
        val width: Int
        val height: Int
        if (longest > maxEdge) {
            width = (bitmap.width.toLong() * maxEdge / longest).toInt().coerceAtLeast(1)
            height = (bitmap.height.toLong() * maxEdge / longest).toInt().coerceAtLeast(1)
        } else {
            width = bitmap.width
            height = bitmap.height
        }
        val scaled = if (width != bitmap.width || height != bitmap.height) {
            Bitmap.createScaledBitmap(bitmap, width, height, true)
        } else {
            bitmap
        }
        return try {
            FileOutputStream(File(carlyricDirectory(context), FILE_NAME)).use { out ->
                scaled.compress(Bitmap.CompressFormat.JPEG, 88, out)
            }
            true
        } catch (_: Exception) {
            false
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
    }

    /** 存图用的长边上限：转屏后还要够裁，2048 是画质和内存的折中。 */
    const val MAX_EDGE = 2048
}

/**
 * 选背景图用的取景器。
 *
 * 整张图按 contain 铺在对话框里，上面浮一个「和屏幕同比例」的取景框：
 * - 双指缩放：改取景框的大小（放大 = 框变小 = 画面更放大）；
 * - 单指拖动：移动取景框，框心就是那句「中心点」；
 * - 框始终被夹在图片内，所以取景框不会拖出图片。
 *
 * 存下来的只有「中心点（归一化）+ 缩放倍率」，显示时按当前窗口比例现算，
 * 于是竖屏、分屏都不会把图拉变形。
 */
class BackgroundCropView(context: Context, private val bitmap: Bitmap) : View(context) {

    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dimPaint = Paint().apply { color = 0xA6000000.toInt() }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpF(2)
        color = Palette.ACCENT
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Palette.ACCENT }
    private val dotRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpF(3)
        color = 0xEEFFFFFF.toInt()
    }
    private val dotShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x66000000 }

    private val imageRect = RectF()
    private val frameRect = RectF()

    private var aspect = 16f / 9f
    private var zoom = 1f
    private var focusX = 0.5f
    private var focusY = 0.5f
    // 圆点：和方框分开拖，方框决定「现在看到哪」，圆点决定「转屏后谁必须还在画面里」。
    private var anchorX = 0.5f
    private var anchorY = 0.5f

    private var lastX = 0f
    private var lastY = 0f
    private var draggingDot = false

    private fun hitDot(x: Float, y: Float): Boolean {
        val dx = x - (imageRect.left + anchorX * imageRect.width())
        val dy = y - (imageRect.top + anchorY * imageRect.height())
        return dx * dx + dy * dy <= dpF(52) * dpF(52)
    }

    /** 只动圆点：方框原地不动。 */
    private fun setAnchorRaw(x: Float, y: Float) {
        if (imageRect.width() <= 0f || imageRect.height() <= 0f) return
        anchorX = ((x - imageRect.left) / imageRect.width()).coerceIn(0f, 1f)
        anchorY = ((y - imageRect.top) / imageRect.height()).coerceIn(0f, 1f)
        invalidate()
    }

    /** 只动方框：圆点原地不动。 */
    private fun setFocusRaw(x: Float, y: Float) {
        if (imageRect.width() <= 0f || imageRect.height() <= 0f) return
        focusX = ((x - imageRect.left) / imageRect.width()).coerceIn(0f, 1f)
        focusY = ((y - imageRect.top) / imageRect.height()).coerceIn(0f, 1f)
        updateFrame()
        invalidate()
    }

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                setZoom(zoom * detector.scaleFactor)
                return true
            }
        },
    )

    init {
        isClickable = true
        contentDescription = "双指缩放，拖动圆点选择画面中心"
    }

    fun setTargetAspect(value: Float) {
        if (value <= 0f) return
        aspect = value
        if (width > 0 && height > 0) layoutImage()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        layoutImage()
    }

    private fun layoutImage() {
        if (width == 0 || height == 0 || bitmap.width == 0 || bitmap.height == 0) return
        val scale = min(
            width.toFloat() / bitmap.width,
            height.toFloat() / bitmap.height,
        )
        val imageWidth = bitmap.width * scale
        val imageHeight = bitmap.height * scale
        imageRect.set(
            (width - imageWidth) / 2f,
            (height - imageHeight) / 2f,
            (width + imageWidth) / 2f,
            (height + imageHeight) / 2f,
        )
        updateFrame()
    }

    /** 按「比例 + 缩放 + 中心点」算出取景框，并把中心点夹回图片范围内。 */
    private fun updateFrame() {
        if (imageRect.width() <= 0f || imageRect.height() <= 0f) return
        val bw = imageRect.width()
        val bh = imageRect.height()
        var frameWidth = bw
        var frameHeight = bh
        if (frameWidth / frameHeight > aspect) {
            frameWidth = frameHeight * aspect
        } else {
            frameHeight = frameWidth / aspect
        }
        frameWidth /= zoom
        frameHeight /= zoom
        val cx = imageRect.left + focusX * bw
        val cy = imageRect.top + focusY * bh
        // 浮点误差会让 (right - frameWidth) 比 left 小几个 ulp，coerceIn 会抛
        // IllegalArgumentException，所以先保证区间非空。
        val maxLeft = (imageRect.right - frameWidth).coerceAtLeast(imageRect.left)
        val maxTop = (imageRect.bottom - frameHeight).coerceAtLeast(imageRect.top)
        val left = (cx - frameWidth / 2f).coerceIn(imageRect.left, maxLeft)
        val top = (cy - frameHeight / 2f).coerceIn(imageRect.top, maxTop)
        frameRect.set(left, top, left + frameWidth, top + frameHeight)
        // focus 是圆点的位置，也是存盘的中心点；框被边界夹住时不再反过来改写它，
        // 否则 1 倍（框=整张图）时拖动会把圆点“钉”在原地，看起来就是拖不动。
    }

    private fun setZoom(value: Float) {
        val next = value.coerceIn(MIN_ZOOM, MAX_ZOOM)
        if (next == zoom) return
        zoom = next
        updateFrame()
        invalidate()
    }

    private fun moveFocusBy(dx: Float, dy: Float) {
        if (imageRect.width() <= 0f || imageRect.height() <= 0f) return
        focusX += dx / imageRect.width()
        focusY += dy / imageRect.height()
        updateFrame()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (bitmap.isRecycled) return
        canvas.drawBitmap(bitmap, null, imageRect, bitmapPaint)

        // 框外压暗，只留取景框里亮着
        canvas.drawRect(0f, 0f, width.toFloat(), frameRect.top, dimPaint)
        canvas.drawRect(0f, frameRect.bottom, width.toFloat(), height.toFloat(), dimPaint)
        canvas.drawRect(0f, frameRect.top, frameRect.left, frameRect.bottom, dimPaint)
        canvas.drawRect(frameRect.right, frameRect.top, width.toFloat(), frameRect.bottom, dimPaint)

        canvas.drawRect(frameRect, borderPaint)

        // 中心点：阴影 + 白色圆环 + 实心点，拖它就是在图上选锚点
        val cx = imageRect.left + anchorX * imageRect.width()
        val cy = imageRect.top + anchorY * imageRect.height()
        canvas.drawCircle(cx, cy + dpF(2), dpF(11), dotShadow)
        canvas.drawCircle(cx, cy, dpF(10), dotRing)
        canvas.drawCircle(cx, cy, dpF(4), dotPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                draggingDot = hitDot(event.x, event.y)
                lastX = event.x
                lastY = event.y
                return true
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                lastX = event.x
                lastY = event.y
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (scaleDetector.isInProgress || event.pointerCount > 1) return true
                if (draggingDot) {
                    setAnchorRaw(event.x, event.y)
                } else {
                    setFocusRaw(event.x, event.y)
                }
                lastX = event.x
                lastY = event.y
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                draggingDot = false
                performClick()
                return true
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    fun focusX(): Float = focusX

    fun focusY(): Float = focusY

    fun anchorX(): Float = anchorX

    fun anchorY(): Float = anchorY

    fun zoom(): Float = zoom

    companion object {
        const val MIN_ZOOM = 1f

        /** 最多放大到 4 倍，再大就只剩像素了。 */
        const val MAX_ZOOM = 4f
    }
}

/**
 * 全屏的取景对话框：中间是 [BackgroundCropView]，底部「取消 / 使用这张」。
 * 确认时把原图和「中心点 + 缩放」交给调用方；原图由调用方负责回收。
 */
class BackgroundCropperDialog(
    private val activity: Activity,
    private val bitmap: Bitmap,
    private val targetAspect: Float,
    private val onConfirm: (Bitmap, Float, Float, Float, Float, Float) -> Unit,
) {

    private val dialog = Dialog(activity, android.R.style.Theme_Material_NoActionBar)
    private val cropView = BackgroundCropView(activity, bitmap)
    private var confirmed = false

    fun show() {
        val root = FrameLayout(activity).apply {
            setBackgroundColor(0xFF000000.toInt())
        }
        root.addView(
            cropView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ).apply {
                // 上下工具条是叠在图上的，这里留出等高留白，取景框的边才看得见。
                topMargin = activity.dp(52)
                bottomMargin = activity.dp(76)
            },
        )
        cropView.setTargetAspect(targetAspect)

        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPaddingDp(24, 16, 24, 12)
            // 图片可能是任何颜色，垫一层半透明底，标题才读得清。
            setBackgroundColor(0xB3000000.toInt())
        }
        header.addView(
            textView(activity, "双指缩放，拖动圆点选中心", 16, 0xFFFFFFFF.toInt(), bold = true),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        header.addView(textButton(activity, "✕") { dialog.dismiss() })
        root.addView(
            header,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP,
            ),
        )

        val actions = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPaddingDp(24, 12, 24, 20)
            setBackgroundColor(0xB3000000.toInt())
        }
        actions.addView(textButton(activity, "取消") { dialog.dismiss() })
        actions.addView(space(activity, 0).apply {
            layoutParams = LinearLayout.LayoutParams(activity.dp(12), 1)
        })
        actions.addView(filledButton(activity, "使用这张") {
            confirmed = true
            onConfirm(
                bitmap,
                cropView.focusX(),
                cropView.focusY(),
                cropView.zoom(),
                cropView.anchorX(),
                cropView.anchorY(),
            )
            dialog.dismiss()
        })
        root.addView(
            actions,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM,
            ),
        )

        root.setOnApplyWindowInsetsListener { _, insets ->
            val bottom = if (Build.VERSION.SDK_INT >= 30) {
                insets.getInsets(WindowInsets.Type.navigationBars()).bottom
            } else {
                @Suppress("DEPRECATION")
                insets.systemWindowInsetBottom
            }
            actions.setPadding(
                activity.dp(24),
                activity.dp(12),
                activity.dp(24),
                activity.dp(20) + bottom,
            )
            insets
        }

        dialog.setContentView(root)
        dialog.setOnDismissListener {
            // 取消时由对话框回收；确认时交给调用方（后台线程还要读它）。
            if (!confirmed && !bitmap.isRecycled) bitmap.recycle()
        }
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(0xFF000000.toInt()))
            setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
            )
        }
    }
}
