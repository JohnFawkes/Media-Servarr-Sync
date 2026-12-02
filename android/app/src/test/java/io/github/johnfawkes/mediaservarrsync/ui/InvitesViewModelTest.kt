package io.github.johnfawkes.mediaservarrsync.ui

import io.github.johnfawkes.mediaservarrsync.Fixtures
import io.github.johnfawkes.mediaservarrsync.data.ApiJson
import io.github.johnfawkes.mediaservarrsync.data.ApiResult
import io.github.johnfawkes.mediaservarrsync.data.CreateInviteRequest
import io.github.johnfawkes.mediaservarrsync.data.CreateInviteResponse
import io.github.johnfawkes.mediaservarrsync.data.InvitesResponse
import io.github.johnfawkes.mediaservarrsync.data.LibrariesResponse
import io.github.johnfawkes.mediaservarrsync.data.Library
import io.github.johnfawkes.mediaservarrsync.data.RevokeResponse
import io.github.johnfawkes.mediaservarrsync.ui.invites.InviteDraft
import io.github.johnfawkes.mediaservarrsync.ui.invites.InviteSource
import io.github.johnfawkes.mediaservarrsync.ui.invites.InvitesViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class InvitesViewModelTest {
    @Before fun main() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun reset() = Dispatchers.resetMain()

    private val fixture = ApiJson.decodeFromString<InvitesResponse>(Fixtures.read("invites"))
    private val made = ApiJson.decodeFromString<CreateInviteResponse>(Fixtures.read("invite_created"))

    private class FakeSource(var list: ApiResult<InvitesResponse>) : InviteSource {
        var listCalls = 0
        var librariesCalls = 0
        val created = mutableListOf<CreateInviteRequest>()
        val revokedInvites = mutableListOf<String>()
        val revokedGrants = mutableListOf<Long>()
        var createResult: ApiResult<CreateInviteResponse> = ApiResult.Err("not set up")
        var revokeResult: ApiResult<RevokeResponse> = ApiResult.Ok(RevokeResponse("ok"))
        override suspend fun invites(): ApiResult<InvitesResponse> { listCalls++; return list }
        override suspend fun libraries(): ApiResult<LibrariesResponse> {
            librariesCalls++
            return ApiResult.Ok(LibrariesResponse(listOf(Library("1", "TV Shows", "show"), Library("2", "Movies", "movie"))))
        }
        override suspend fun create(request: CreateInviteRequest) = createResult.also { created += request }
        override suspend fun revokeInvite(token: String) = revokeResult.also { revokedInvites += token }
        override suspend fun revokeGrant(id: Long) = revokeResult.also { revokedGrants += id }
    }

    @Test fun loadsAndKnowsWhenLinksOnlyWorkLocally() = runTest {
        val s = InvitesViewModel(FakeSource(ApiResult.Ok(fixture))).state.value
        assertFalse(s.loading)
        assertEquals(5, s.invites.size)
        assertFalse("PUBLIC_URL is set", s.linksArePrivate)

        fun withLinks(base: String) = fixture.copy(publicUrl = null, invites = fixture.invites.map { it.copy(url = "$base/invite/${it.token}") })
        assertTrue(InvitesViewModel(FakeSource(ApiResult.Ok(withLinks("http://192.168.1.10:5000")))).state.value.linksArePrivate)
        assertTrue(InvitesViewModel(FakeSource(ApiResult.Ok(withLinks("http://100.101.102.103:5000")))).state.value.linksArePrivate)
        assertFalse(InvitesViewModel(FakeSource(ApiResult.Ok(withLinks("https://sync.example.com")))).state.value.linksArePrivate)
    }

    @Test fun aLoadErrorIsShown() = runTest {
        val s = InvitesViewModel(FakeSource(ApiResult.Err("Plex not connected", 503))).state.value
        assertFalse(s.loading)
        assertEquals("Plex not connected", s.error)
    }

    @Test fun newInviteUsesTheWebDefaultsAndSendsWhatWasPicked() = runTest {
        val src = FakeSource(ApiResult.Ok(fixture)).apply { createResult = ApiResult.Ok(made) }
        val vm = InvitesViewModel(src)
        vm.newInvite()
        assertEquals(InviteDraft(), vm.state.value.draft)
        assertTrue(vm.state.value.draft!!.allowChannels)
        assertEquals(listOf("1", "2"), vm.state.value.libraries.map { it.id })

        vm.editDraft { it.copy(label = "  Alex ", sectionIds = setOf("2", "1"), allowSync = true, durationDays = 30, maxUses = "0", linkExpiresDays = 0) }
        vm.create()
        assertEquals(CreateInviteRequest("Alex", listOf("1", "2"), true, true, false, 30, 0, 0), src.created.single())
        val s = vm.state.value
        assertNull("the form closes", s.draft)
        assertEquals(made.invite, s.created)
        assertEquals("the new invite is at the top", made.invite.id, s.invites.first().id)

        vm.dismissCreated()
        assertNull(vm.state.value.created)
        vm.newInvite()
        assertEquals("libraries are fetched once", 1, src.librariesCalls)
    }

    @Test fun aBadUseCountIsNeverSent() = runTest {
        val src = FakeSource(ApiResult.Ok(fixture))
        val vm = InvitesViewModel(src)
        vm.newInvite()
        for (bad in listOf("", "5000")) {
            vm.editDraft { it.copy(maxUses = bad) }
            assertNull(vm.state.value.draft!!.maxUsesValue)
            vm.create()
        }
        assertTrue(src.created.isEmpty())
        assertNotNull(vm.state.value.draft)
    }

    @Test fun aRejectedCreateKeepsTheFormAndSaysWhy() = runTest {
        val src = FakeSource(ApiResult.Ok(fixture)).apply { createResult = ApiResult.Err("label must be text of at most 100 characters", 400) }
        val vm = InvitesViewModel(src)
        val messages = mutableListOf<String>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.messages.collect { messages += it } }
        vm.newInvite(); vm.create()
        val s = vm.state.value
        assertNotNull(s.draft)
        assertFalse(s.creating)
        assertNull(s.created)
        assertEquals(listOf("label must be text of at most 100 characters"), messages)
    }

    @Test fun revokingReloadsAndPassesOnPlexWarnings() = runTest {
        val src = FakeSource(ApiResult.Ok(fixture))
        val vm = InvitesViewModel(src)
        val messages = mutableListOf<String>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.messages.collect { messages += it } }
        val family = fixture.invites[1]

        vm.revokeInvite(family)
        val warning = "Marked as revoked, but removing them from Plex failed: Plex isn't connected"
        src.revokeResult = ApiResult.Ok(RevokeResponse("ok", warning))
        vm.revokeGrant(family.grants[0])
        src.revokeResult = ApiResult.Err("No such user", 404)
        vm.revokeGrant(family.grants[1])

        assertEquals(listOf(family.token), src.revokedInvites)
        assertEquals(family.grants.map { it.id }, src.revokedGrants)
        assertEquals(listOf("Invite link revoked", warning, "No such user"), messages)
        assertEquals("the first load plus one per successful revoke", 3, src.listCalls)
        assertTrue(vm.state.value.busy.isEmpty())
    }
}
