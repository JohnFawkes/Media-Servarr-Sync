package io.github.johnfawkes.mediaservarrsync

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.johnfawkes.mediaservarrsync.ui.Auth
import io.github.johnfawkes.mediaservarrsync.ui.ServarrApp
import io.github.johnfawkes.mediaservarrsync.ui.theme.Palette
import io.github.johnfawkes.mediaservarrsync.ui.theme.ServarrTheme
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

class MainActivity : ComponentActivity() {
    private var openFailed by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        openFailed = intent?.getBooleanExtra(EXTRA_SHOW_FAILED, false) == true
        val c = container
        val auth = c.sessions.session
            .map { s -> if (s == null) Auth.SignedOut else Auth.SignedIn(s) }
            .stateIn(c.scope, SharingStarted.Eagerly, Auth.Loading)
        setContent {
            ServarrTheme {
                val a by auth.collectAsStateWithLifecycle()
                // A Surface, not a bare Box: it sets the text colour for screens
                // outside the Scaffold, like sign-in.
                Surface(Modifier.fillMaxSize(), color = Palette.Bg, contentColor = Palette.Text) {
                    ServarrApp(c, a, openFailed) { openFailed = false }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_SHOW_FAILED, false)) openFailed = true
    }

    companion object {
        const val EXTRA_SHOW_FAILED = "show_failed"
    }
}
