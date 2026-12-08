package com.homeweb.lyriccar.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.view.View
import android.view.WindowInsetsController
import android.view.WindowManager
import com.homeweb.lyriccar.LyricCarApp
import com.homeweb.lyriccar.data.AppSettings
import com.homeweb.lyriccar.data.Diagnostics
import com.homeweb.lyriccar.model.BackgroundMode
import com.homeweb.lyriccar.model.LyricSessionState
import com.homeweb.lyriccar.model.ThemeMode
import com.homeweb.lyriccar.overlay.LyricOverlayService
import com.homeweb.lyriccar.transfer.DownloadsRepository

/** 唯一界面：横屏全屏歌词。 */
class MainActivity : Activity() {

    private lateinit var app: LyricCarApp
    private lateinit var screen: MainScreen
    private lateinit var downloads: DownloadsRepository

    /** 用户被引导去开悬浮窗权限；回来时若已经授权，就把他刚才要的悬浮窗打开。 */
    private var pendingOverlayEnable = false

    /** 选背景图时依次尝试的选择器；某个返回的 URI 读不了（没给权限）就自动换下一个。 */
    private var pickerCandidates: List<Intent> = emptyList()
    private var pickerIndex = 0

    private val stateHandler: (LyricSessionState) -> Unit = { state -> screen.render(state) }
    private val themeHandler: () -> Unit = { applyThemeIfNeeded() }
    private val settingsHandler: (AppSettings) -> Unit = {
        applyKeepScreenOn()
        if (::screen.isInitialized) {
            screen.applyLyricDisplay()
            screen.applyBackground()
            screen.onChannelChanged()
        }
        applyThemeIfNeeded()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = application as LyricCarApp
        // 界面里到处读 Palette，所以必须在建视图之前把主题定好。
        Palette.mode = app.settings.theme.resolve(this)
        downloads = DownloadsRepository(this)
        screen = MainScreen(this, app, downloads)
        setContentView(screen)

        app.addStateObserver(stateHandler)
        app.settingsListener = settingsHandler
        app.themeWatcher = themeHandler

        setupWindow()
        screen.render(app.currentState())
        handleIncomingImage(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingImage(intent)
    }

    private fun setupWindow() {
        val light = Palette.mode == ThemeMode.LIGHT
        window.setBackgroundDrawable(ColorDrawable(Palette.BACKGROUND))
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            // 浅色背景要深色图标，深色背景反过来；mask 保持两位都设。
            val appearance = if (light) {
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            } else {
                0
            }
            window.insetsController?.setSystemBarsAppearance(
                appearance,
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
            )
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                (if (light) View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR else 0)
        }
    }

    /** 主题变了就整页重建：所有 Palette 颜色都是在建视图时取值的。 */
    private fun applyThemeIfNeeded() {
        val resolved = app.settings.theme.resolve(this)
        if (Palette.mode == resolved) return
        Palette.mode = resolved
        window.decorView.post {
            if (!isFinishing && !isDestroyed) recreate()
        }
    }

    override fun onResume() {
        super.onResume()
        app.activityForeground = true
        applyKeepScreenOn()
        applyThemeIfNeeded()
        screen.refreshNotificationAccess()
        app.repository.checkAccessAndRearm()
        app.runSelfCheckAsync()
        screen.render(app.currentState())
        finishPendingOverlay()
        LyricOverlayService.refresh(this)
    }

    override fun onPause() {
        app.activityForeground = false
        app.store.flush()
        app.diagnostics.flush()
        super.onPause()
    }

    override fun onDestroy() {
        app.removeStateObserver(stateHandler)
        if (app.settingsListener === settingsHandler) app.settingsListener = null
        if (app.themeWatcher === themeHandler) app.themeWatcher = null
        super.onDestroy()
    }

    /** 打开系统文件管理器 / 图库选一张背景图。 */
    fun pickBackgroundImage() {
        pickerCandidates = buildPickerIntents()
        pickerIndex = 0
        launchPicker()
    }

    /**
     * 按「授权成功率」排的选择器。
     *
     * 实测 BYD 车机自带的文件管理器：能打开、能选中，但回传的
     * `content://com.android.providers.downloads.documents/document/msf%3A...`
     * 没带 FLAG_GRANT_READ_URI_PERMISSION，一读就 SecurityException。
     * 所以这里排了四个，读不到就自动换下一个，而不是让用户干瞪眼。
     */
    private fun buildPickerIntents(): List<Intent> {
        fun document(action: String) = Intent(action).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return listOf(
            // 1. 系统 DocumentsUI：正常会把读权限一起授过来。
            document(Intent.ACTION_OPEN_DOCUMENT).apply { setPackage("com.android.documentsui") },
            // 2. 任意文件管理器。
            document(Intent.ACTION_OPEN_DOCUMENT),
            // 3. GET_CONTENT：多数 ROM 会先把文件复制到自己的缓存再授权。
            document(Intent.ACTION_GET_CONTENT),
            // 4. 相册：content://media/external/images/media/… 一定带读权限（车机上最稳）。
            Intent(Intent.ACTION_PICK, MediaStore.Images.Media.EXTERNAL_CONTENT_URI).apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            },
        )
    }

    private fun launchPicker() {
        while (pickerIndex < pickerCandidates.size) {
            val intent = pickerCandidates[pickerIndex]
            try {
                Diagnostics.log("[背景] 打开选择器 #$pickerIndex：${intent.action}")
                startActivityForResult(intent, REQUEST_BACKGROUND_IMAGE)
                return
            } catch (error: Exception) {
                Diagnostics.log("[背景] 选择器 #$pickerIndex 不可用：$error")
                pickerIndex++
            }
        }
        toast(this, "这台车机没有可用的图片选择器")
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_OVERLAY_PERMISSION) {
            // 有的 ROM 直接返回 RESULT_CANCELED，但权限其实已经给了；统一在 onResume 里再确认。
            finishPendingOverlay()
            LyricOverlayService.refresh(this)
            return
        }
        if (requestCode != REQUEST_BACKGROUND_IMAGE) return
        val uri: Uri? = data?.data
            ?: data?.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
            ?: @Suppress("DEPRECATION") data?.getParcelableExtra(Intent.EXTRA_STREAM)
        if (uri == null) {
            Diagnostics.log("[背景] 选择器返回但没有图片：resultCode=$resultCode")
            return
        }
        // 能持久化就持久化：有些 ROM 的选择器只在返回那一刻给临时授权。
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) {
        }
        Diagnostics.log("[背景] 选择器返回：resultCode=$resultCode uri=$uri")
        loadBackgroundFrom(uri, allowPickerFallback = true)
    }

    /**
     * 读一张图并进裁剪界面。
     *
     * allowPickerFallback：选图失败且原因是「没读权限」时，自动换下一个选择器，
     * 不把这个选择器的毛病算到用户头上。
     */
    private fun loadBackgroundFrom(uri: Uri, allowPickerFallback: Boolean) {
        toast(this, "正在读取图片…")
        Thread {
            val bitmap = try {
                BackgroundImages.load(this, uri)
            } catch (error: Exception) {
                Diagnostics.log("[背景] 读取异常：$error")
                null
            }
            Diagnostics.log(
                "[背景] 解码结果：" + (
                    bitmap?.let { "${it.width}x${it.height}" } ?: "失败"
                    ),
            )
            runOnUiThread {
                when {
                    bitmap != null -> showBackgroundCropper(bitmap)
                    allowPickerFallback &&
                        BackgroundImages.lastFailureWasPermission &&
                        pickerIndex + 1 < pickerCandidates.size -> {
                        pickerIndex++
                        Diagnostics.log("[背景] URI 没带读权限，换选择器 #$pickerIndex 重试")
                        toast(this, "这个文件管理器没把读权限传过来，换个入口再选一次")
                        screen.postDelayed({ launchPicker() }, 260)
                    }
                    else -> toast(this, "这张图片读不出来，换一张试试")
                }
            }
        }.start()
    }

    /** 支持「分享图片给 LyricCar」：相册长按 → 分享 → LyricCar，直接当背景。 */
    private fun handleIncomingImage(intent: Intent?) {
        if (intent == null) return
        val action = intent.action
        if (action != Intent.ACTION_SEND && action != Intent.ACTION_VIEW) return
        val uri: Uri? = intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
            ?: @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_STREAM)
            ?: intent.data
        if (uri == null) {
            Diagnostics.log("[背景] 外部图片没有 URI：$action")
            return
        }
        // 置空 action，避免转屏重建时又进一次。
        intent.action = null
        Diagnostics.log("[背景] 收到外部图片：$uri")
        loadBackgroundFrom(uri, allowPickerFallback = false)
    }

    private fun showBackgroundCropper(bitmap: Bitmap) {
        BackgroundCropperDialog(this, bitmap, screen.backgroundAspect()) { source, focusX, focusY, zoom, anchorX, anchorY ->
            // 2048 的图压 JPEG 要几百毫秒，别卡主线程。
            Thread {
                val saved = BackgroundImages.save(this, source)
                runOnUiThread {
                    if (saved) {
                        app.setBackground(
                            // 保留用户选的左栏底色 / 底色档位，只把模式换成图片。
                            app.settings.background.copy(
                                mode = BackgroundMode.IMAGE,
                                imageName = LyricCarApp.BACKGROUND_IMAGE_NAME,
                                focusX = focusX,
                                focusY = focusY,
                                zoom = zoom,
                                anchorX = anchorX,
                                anchorY = anchorY,
                            ),
                        )
                        toast(this, "背景已更新")
                    } else {
                        toast(this, "保存背景失败")
                    }
                    if (!source.isRecycled) source.recycle()
                }
            }.start()
        }.show()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        downloads.onPermissionResult(requestCode, grantResults)
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
    }

    private fun applyKeepScreenOn() {
        if (app.settings.keepScreenOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // ----------------------------------------------------------
    // 悬浮歌词权限
    // ----------------------------------------------------------

    /**
     * 请求「显示在其他应用上层」。有的车机 ROM 把这个页面删了，
     * 弹不出系统页面时给出 adb 兜底命令。
     */
    fun requestOverlayPermission() {
        if (Settings.canDrawOverlays(this)) {
            toast(this, "已经拥有悬浮窗权限")
            return
        }
        pendingOverlayEnable = true
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName"),
        )
        try {
            startActivityForResult(intent, REQUEST_OVERLAY_PERMISSION)
            Diagnostics.log("[Overlay] 打开悬浮窗授权页")
        } catch (error: Exception) {
            Diagnostics.log("[Overlay] 悬浮窗授权页打不开：$error")
            toast(this, "这台车机没有悬浮窗授权页，请用 adb 授权（见设置里的提示）", long = true)
        }
    }

    /** 从授权页回来：用户刚才想开悬浮歌词的话，现在补上。 */
    private fun finishPendingOverlay() {
        if (!pendingOverlayEnable) return
        if (!Settings.canDrawOverlays(this)) return
        pendingOverlayEnable = false
        if (!app.settings.overlay.enabled) {
            app.setOverlay(app.settings.overlay.copy(enabled = true))
        }
        LyricOverlayService.refresh(this)
        toast(this, "悬浮歌词已开启，回到桌面或导航就能看到")
        Diagnostics.log("[Overlay] 授权完成，悬浮歌词已开启")
    }

    private companion object {
        const val REQUEST_BACKGROUND_IMAGE = 1001
        const val REQUEST_OVERLAY_PERMISSION = 1002
    }
}
