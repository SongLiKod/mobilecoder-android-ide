package com.mobilecoder.ide

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mobilecoder.ide.core.common.theme.AppPalette
import com.mobilecoder.ide.core.common.theme.LocalAppPalette
import com.mobilecoder.ide.core.common.theme.MobileCoderTheme
import com.mobilecoder.ide.ui.AppRoot

/**
 * 主入口 Activity（Manifest：.MainActivity，LAUNCHER）。
 *
 * 通过 configChanges 声明（orientation|screenSize|...|uiMode|fontScale|locale），
 * 深浅色与横竖屏切换不会重建 Activity，主题由 Compose 局部重组完成切换。
 */
class MainActivity : ComponentActivity() {

    /** 构建完成通知需要运行时授权（Android 13+ / POST_NOTIFICATIONS）。 */
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted) {
                // 拒绝授权不阻塞功能：构建状态仍会在 App 内实时展示
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        requestNotificationPermissionIfNeeded()

        val themeManager = (application as MobileCoderApplication).themeManager

        setContent {
            val themeMode by themeManager.mode.collectAsStateWithLifecycle()

            MobileCoderTheme(mode = themeMode) {
                // 系统栏（状态栏 / 刘海区 / 导航栏）颜色跟随应用内主题，而非系统深色模式：
                // XML 主题只在 Activity 创建时生效，手动切换主题（含跟随系统变化）不会重建
                // Activity，必须在每次调色板变化后同步 Window 颜色与图标明暗。
                val palette = LocalAppPalette.current
                SideEffect { applySystemBars(palette) }
                AppRoot(themeManager = themeManager)
            }
        }
    }

    /** 把系统栏背景与图标明暗同步到当前应用主题色。 */
    @Suppress("DEPRECATION")
    private fun applySystemBars(palette: AppPalette) {
        val surface = (0xFF000000L or palette.surface.rgb).toInt()
        window.statusBarColor = surface
        window.navigationBarColor = surface
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.isAppearanceLightStatusBars = !palette.isDark
        controller.isAppearanceLightNavigationBars = !palette.isDark
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}
