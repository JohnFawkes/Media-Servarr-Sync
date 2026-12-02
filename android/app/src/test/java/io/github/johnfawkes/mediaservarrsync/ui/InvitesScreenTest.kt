package io.github.johnfawkes.mediaservarrsync.ui

import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import io.github.johnfawkes.mediaservarrsync.Fixtures
import io.github.johnfawkes.mediaservarrsync.TestApplication
import io.github.johnfawkes.mediaservarrsync.data.ApiJson
import io.github.johnfawkes.mediaservarrsync.data.Invite
import io.github.johnfawkes.mediaservarrsync.data.InviteGrant
import io.github.johnfawkes.mediaservarrsync.data.InvitesResponse
import io.github.johnfawkes.mediaservarrsync.ui.invites.InvitesContent
import io.github.johnfawkes.mediaservarrsync.ui.invites.InvitesState
import io.github.johnfawkes.mediaservarrsync.ui.theme.ServarrTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel7, application = TestApplication::class)
class InvitesScreenTest {
    @get:Rule val compose = createComposeRule()

    private val family = ApiJson.decodeFromString<InvitesResponse>(Fixtures.read("invites")).invites[1]

    @Test fun revokeAndRemoveAskFirst() {
        val revoked = mutableListOf<Invite>(); val removed = mutableListOf<InviteGrant>(); var news = 0
        compose.setContent {
            ServarrTheme {
                InvitesContent(InvitesState(loading = false, invites = listOf(family)),
                    onNew = { news++ }, onRevokeInvite = { revoked += it }, onRevokeGrant = { removed += it })
            }
        }
        val inDialog = hasAnyAncestor(isDialog())

        compose.onNodeWithText("Revoke").performClick()
        compose.onNodeWithText("Revoke this invite?").assertExists()
        compose.onNode(hasText("Cancel") and inDialog).performClick()
        compose.runOnIdle { assertEquals("cancel does nothing", 0, revoked.size) }

        compose.onNodeWithText("Revoke").performClick()
        compose.onNode(hasText("Revoke") and inDialog).performClick()
        compose.runOnIdle { assertEquals(listOf(family), revoked) }

        val mum = family.grants.first { it.plexUsername == "mum" }
        compose.onNodeWithText("mum").assertExists()
        val removeButtons = compose.onAllNodes(hasText("Remove"))
        removeButtons[family.grants.indexOf(mum)].performClick()
        compose.onNodeWithText("Remove mum?").assertExists()
        compose.onNode(hasText("Remove") and inDialog).performClick()
        compose.runOnIdle { assertEquals(listOf(mum), removed) }

        compose.onNodeWithText("New invite", useUnmergedTree = true).performClick()
        compose.runOnIdle { assertEquals(1, news) }
    }
}
