package com.homeweb.lyriccar.model

/** 主界面背景的来源。 */
enum class BackgroundMode {
    DEFAULT,
    IMAGE,
    COLOR;

    companion object {
        fun fromName(name: String?): BackgroundMode =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: DEFAULT
    }
}

/**
 * 纯色背景预设。
 *
 * 深浅两套：深色主题用暗色、浅色主题用浅色，保证配对应主题时歌词和文字看得清。
 */
enum class BackgroundColorPreset(
    val label: String,
    val darkColor: Int,
    val lightColor: Int,
) {
    NIGHT("墨黑", 0xFF0E141A.toInt(), 0xFFF3F6F9.toInt()),
    INDIGO("藏青", 0xFF111C2B.toInt(), 0xFFE8EFF7.toInt()),
    FOREST("墨绿", 0xFF0F2019.toInt(), 0xFFE7F1EB.toInt()),
    PLUM("深紫", 0xFF1B1426.toInt(), 0xFFEFE9F6.toInt()),
    COFFEE("咖色", 0xFF221912.toInt(), 0xFFF5EEE7.toInt()),
    SLATE("石板", 0xFF191E23.toInt(), 0xFFEDF0F3.toInt());

    fun colorFor(lightTheme: Boolean): Int = if (lightTheme) lightColor else darkColor

    companion object {
        fun fromName(name: String?): BackgroundColorPreset =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: NIGHT
    }
}

/**
 * 自定义图片背景时，左栏（控制区）要不要铺底色。
 *
 * 铺一层半透明底方便在花哨图片上看清文字；透明则整块图直接露出来，
 * 只留中间那条可拖动的分栏条，画面更干净。
 */
enum class PanelTone(val label: String) {
    TRANSLUCENT("半透明"),
    TRANSPARENT("透明");

    companion object {
        /** 默认透明：背景图整块露出来最干净；嫌文字看不清再换半透明。 */
        fun fromName(name: String?): PanelTone =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: TRANSPARENT
    }
}

/** 主界面背景设置：默认 / 自定义图片 / 纯色。 */
data class BackgroundStyle(
    val mode: BackgroundMode = BackgroundMode.DEFAULT,
    val color: BackgroundColorPreset = BackgroundColorPreset.NIGHT,
    /** 自定义图片存在应用私有目录里的文件名；为空表示还没选过。 */
    val imageName: String = "",
    /** 图片背景时左栏的底色：半透明 / 透明。别的背景模式下忽略。 */
    val panel: PanelTone = PanelTone.TRANSPARENT,
    /**
     * 取景中心点（归一化 0..1）。
     *
     * 选图时用户拖的那个圆点就是它；转屏 / 分屏时按这个点重新算裁切区域，
     * 所以画面不会跑偏。老数据没有这两项，默认居中。
     */
    val focusX: Float = 0.5f,
    val focusY: Float = 0.5f,
    /** 取景倍率：1 = 刚好铺满，越大裁得越紧（上限 4）。 */
    val zoom: Float = 1f,
    /**
     * 锚点（归一化 0..1）：取景页里那个可拖动的小圆点。
     *
     * 和 [focusX]/[focusY]（方框中心）分开存：方框决定当前屏幕比例下看到哪一块，
     * 锚点则保证转屏 / 分屏后这个位置一定还在画面里。
     */
    val anchorX: Float = 0.5f,
    val anchorY: Float = 0.5f,
)
