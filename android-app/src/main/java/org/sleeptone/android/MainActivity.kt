package org.sleeptone.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import org.sleeptone.android.ui.HomeScreen
import org.sleeptone.android.ui.SleepToneTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            SleepToneTheme {
                HomeScreen()
            }
        }
    }
}
