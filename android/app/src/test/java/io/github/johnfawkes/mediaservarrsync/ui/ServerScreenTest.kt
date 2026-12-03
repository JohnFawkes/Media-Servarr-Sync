package io.github.johnfawkes.mediaservarrsync.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import io.github.johnfawkes.mediaservarrsync.TestApplication
import io.github.johnfawkes.mediaservarrsync.ui.server.ServerContent
import io.github.johnfawkes.mediaservarrsync.ui.server.ServerState
import io.github.johnfawkes.mediaservarrsync.ui.theme.ServarrTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = TestApplication::class)
class ServerScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun pullingDownRefreshes() {
        var refreshes = 0
        compose.setContent { ServarrTheme { ServerContent(ServerState(), onRefresh = { refreshes++ }) } }
        compose.onRoot().performTouchInput { swipeDown() }
        compose.runOnIdle { assertEquals(1, refreshes) }
    }
}
