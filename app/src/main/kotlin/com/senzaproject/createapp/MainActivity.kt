package com.senzaproject.createapp

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.senzaproject.createapp.di.AppViewModelFactory
import com.senzaproject.createapp.ui.CreateAppRoot
import com.senzaproject.createapp.ui.theme.CreateAppTheme
import com.senzaproject.createapp.ui.theme.ThemeMode

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val themeMode = com.senzaproject.createapp.ui.settings.ThemePrefs.read(this)
        val barStyle = when (themeMode) {
            ThemeMode.DARK -> SystemBarStyle.dark(Color.TRANSPARENT)
            ThemeMode.LIGHT -> SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
            ThemeMode.SYSTEM -> SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT)
        }
        enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)

        val container = (application as CreateAppApplication).container
        val viewModelFactory = AppViewModelFactory(container)

        setContent {
            CreateAppTheme(themeMode = themeMode) {
                CreateAppRoot(viewModelFactory = viewModelFactory)
            }
        }
    }
}
