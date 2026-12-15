package com.bayan.studio

import android.app.UiModeManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewmodel.compose.viewModel
import com.bayan.studio.data.AppThemeMode
import com.bayan.studio.studio.ListeningPlaybackService
import com.bayan.studio.ui.BayanViewModel
import com.bayan.studio.ui.BayanApp
import com.bayan.studio.ui.BayanTheme

class MainActivity : ComponentActivity() {
    private var openPlayback by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) openPlayback = intent.action == ListeningPlaybackService.OPEN_PLAYER
        enableEdgeToEdge()
        setContent {
            val vm: BayanViewModel = viewModel()
            val themeMode = vm.themeMode
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                LaunchedEffect(themeMode) {
                    val nightMode = when (themeMode) {
                        AppThemeMode.SYSTEM -> UiModeManager.MODE_NIGHT_AUTO
                        AppThemeMode.LIGHT -> UiModeManager.MODE_NIGHT_NO
                        AppThemeMode.DARK -> UiModeManager.MODE_NIGHT_YES
                    }
                    getSystemService(UiModeManager::class.java)?.setApplicationNightMode(nightMode)
                }
            }
            BayanTheme(darkTheme = themeMode.usesDarkTheme(isSystemInDarkTheme())) {
                BayanApp(vm, openPlayback, onPlaybackOpened = { openPlayback = false })
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == ListeningPlaybackService.OPEN_PLAYER) openPlayback = true
    }

    override fun onStop() {
        (application as BayanApplication).listening.savePlaybackPosition()
        super.onStop()
    }
}
