package io.github.johnfawkes.mediaservarrsync.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.github.johnfawkes.mediaservarrsync.TestApplication
import io.github.johnfawkes.mediaservarrsync.ui.settings.AppUpdateCard
import io.github.johnfawkes.mediaservarrsync.ui.settings.UpdateActions
import io.github.johnfawkes.mediaservarrsync.ui.theme.ServarrTheme
import io.github.johnfawkes.mediaservarrsync.update.AppUpdate
import io.github.johnfawkes.mediaservarrsync.update.UpdatePhase
import io.github.johnfawkes.mediaservarrsync.update.UpdateState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = TestApplication::class)
class AppUpdateCardTest {
    @get:Rule val compose = createComposeRule()

    private val update = AppUpdate("0.32.0", "https://example.test/app.apk", "app.apk", 5_242_880, "https://example.test/notes")
    private val calls = mutableListOf<String>()
    private val actions = UpdateActions(
        onCheck = { calls += "check" }, onDownload = { calls += "download" }, onCancel = { calls += "cancel" },
        onInstall = { calls += "install" }, onOpenLink = { calls += "open $it" },
    )

    private fun show(phase: UpdatePhase, needsPermission: Boolean = false) = compose.setContent {
        ServarrTheme { AppUpdateCard(UpdateState("0.31.1", phase = phase, needsInstallPermission = needsPermission), actions) }
    }

    @Test fun checkButtonChecks() {
        show(UpdatePhase.Idle)
        compose.onNodeWithText("Installed: 0.31.1").assertIsDisplayed()
        compose.onNodeWithText("Check for updates").performClick()
        compose.runOnIdle { assertEquals(listOf("check"), calls) }
    }

    @Test fun anUpdateCanBeDownloadedOrItsNotesOpened() {
        show(UpdatePhase.Available(update))
        compose.onNodeWithText("0.32.0 is available (5.0 MB).").assertIsDisplayed()
        compose.onNodeWithText("Download and install").performClick()
        compose.onNodeWithText("What's new").performClick()
        compose.runOnIdle { assertEquals(listOf("download", "open https://example.test/notes"), calls) }
    }

    @Test fun downloadingShowsProgressAndCanBeCancelled() {
        show(UpdatePhase.Downloading(update, 40))
        compose.onNodeWithText("Downloading 0.32.0… 40%").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertEquals(listOf("cancel"), calls) }
    }

    @Test fun aDownloadedUpdateExplainsThePermissionAndInstalls() {
        show(UpdatePhase.Downloaded(update), needsPermission = true)
        compose.onNodeWithText("Android asks you to let Servarr Sync install apps", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Install").performClick()
        compose.runOnIdle { assertEquals(listOf("install"), calls) }
    }

    @Test fun aFailedDownloadOffersTheBrowser() {
        show(UpdatePhase.DownloadFailed(update, "The download was interrupted. Try again."))
        compose.onNodeWithText("The download was interrupted. Try again.").assertIsDisplayed()
        compose.onNodeWithText("Download in browser").performClick()
        compose.runOnIdle { assertEquals(listOf("open https://example.test/app.apk"), calls) }
    }

    @Test fun debugBuildsHaveNoButton() {
        compose.setContent { ServarrTheme { AppUpdateCard(UpdateState("0.0.0-dev-debug", channel = null), actions) } }
        compose.onNodeWithText("Debug build: updates aren't checked.").assertIsDisplayed()
        compose.onNodeWithText("Check for updates").assertDoesNotExist()
    }
}
