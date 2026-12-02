package io.github.johnfawkes.mediaservarrsync.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay

/** Runs [tick] every [periodMs] while the screen is visible (resumed); stops in the background. */
@Composable
fun PollWhileVisible(key: Any, periodMs: Long, tick: suspend () -> Unit) {
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(key, owner) {
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                tick()
                delay(periodMs)
            }
        }
    }
}
