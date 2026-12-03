package io.github.johnfawkes.mediaservarrsync.data

import io.github.johnfawkes.mediaservarrsync.Fixtures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The fixtures are real responses captured from the Flask server's /api/v1. */
class ParsingTest {
    @Test fun info() {
        val info = ApiJson.decodeFromString<ServerInfo>(Fixtures.read("info"))
        assertEquals("media-servarr-sync", info.app)
        assertEquals(1, info.apiVersion)
        assertTrue(info.plexSignIn)
    }

    @Test fun historyItemsAndRetryStates() {
        val page = ApiJson.decodeFromString<HistoryPage>(Fixtures.read("history"))
        assertEquals(4, page.items.size)
        assertEquals(4, page.total)
        val (newFailure, retryRow, fixed, batch) = page.items

        assertTrue(newFailure.failed && newFailure.canRetry && !newFailure.fixedByRetry)
        assertEquals("RADARR", newFailure.label)

        assertTrue(retryRow.isRetry && !retryRow.failed)
        assertEquals(fixed.id, retryRow.retryOf)

        assertTrue(fixed.failed && fixed.fixedByRetry && !fixed.canRetry)
        assertEquals("ok", fixed.retryStatus)
        assertEquals("Plex is not reachable, no scan was performed", fixed.error)

        assertEquals("2 episodes", batch.episodeDisplay)
        assertEquals(Episode("The.Bear.S03E01.1080p.mkv", "WEB-DL-1080p", listOf("HLG", "ATMOS")), batch.episodes[0])
        assertEquals(listOf("HLG"), batch.customFormats)
        assertEquals("WEB-1080p", batch.qualityProfile)
        assertNull(batch.retryStatus)
    }

    @Test fun failuresAfterId() {
        val page = ApiJson.decodeFromString<HistoryPage>(Fixtures.read("history_failed_after"))
        assertTrue(page.items.all { it.failed })
        assertEquals(listOf("Dune.2021.2160p.mkv"), page.items.single().episodes.map { it.file })
    }

    @Test fun stats() {
        val s = ApiJson.decodeFromString<SyncStats>(Fixtures.read("stats"))
        assertEquals(5, s.syncs.total)
        assertEquals(3, s.syncs.failed)
        assertEquals(s.syncs.total, s.syncs.ok + s.syncs.failed)
        assertTrue(s.worker.alive)
        assertEquals(7, s.retentionDays)
    }

    @Test fun errorBodies() {
        assertEquals("Invalid username or password", ApiJson.decodeFromString<ErrorBody>(Fixtures.read("login_bad")).error)
        assertTrue(ApiJson.decodeFromString<ErrorBody>(Fixtures.read("scan_unmapped")).error!!.contains("no section mapping"))
        assertEquals("Sign in required", ApiJson.decodeFromString<ErrorBody>(Fixtures.read("unauthorized")).error)
    }

    @Test fun unknownFieldsAreIgnored() {
        val item = ApiJson.decodeFromString<HistoryItem>(
            """{"id":1,"ts":"2026-12-01T10:00:00+00:00","label":"SONARR","path":"/x/","status":"ok","something_new":[1,2]}""")
        assertFalse(item.failed)
    }

    @Test fun invitesInEveryState() {
        val r = ApiJson.decodeFromString<InvitesResponse>(Fixtures.read("invites"))
        assertEquals("https://sync.example.com", r.publicUrl)
        assertEquals(listOf("full", "active", "revoked", "active", "expired"), r.invites.map { it.state })
        val (sam, family, _, unlabeled, old) = r.invites
        assertEquals("https://sync.example.com/invite/invite-token-sam", sam.url)
        assertEquals(listOf("TV Shows", "Movies"), sam.sectionNames)
        assertEquals(1 to 1, sam.uses to sam.maxUses)
        assertEquals("sam_watches", sam.grants.single().plexUsername)
        assertTrue(sam.grants.single().accessExpiresAt != null && !sam.isActive)
        assertTrue(family.isActive && family.allowSync && family.homeUser && family.allowChannels)
        assertEquals(null, family.linkExpiresAt)
        assertEquals(0, family.maxUses)
        assertEquals(listOf("mum", "grandad").sorted(), family.grants.map { it.plexUsername }.sorted())
        assertEquals("", unlabeled.label)
        assertTrue(old.grants.single().revoked)

        val made = ApiJson.decodeFromString<CreateInviteResponse>(Fixtures.read("invite_created")).invite
        assertEquals("Alex" to listOf("1"), made.label to made.sectionIds)
        assertEquals(listOf("TV Shows"), made.sectionNames)
        val warn = ApiJson.decodeFromString<RevokeResponse>(Fixtures.read("grant_revoked_warning"))
        assertTrue(warn.warning!!.contains("Plex isn't connected"))
    }

    @Test fun createInviteRequestUsesTheServersFieldNames() {
        assertEquals(
            """{"label":"Sam","section_ids":["1"],"allow_sync":true,"allow_channels":false,"home_user":true,"duration_days":30,"max_uses":0,"link_expires_days":7}""",
            ApiJson.encodeToString(CreateInviteRequest("Sam", listOf("1"), true, false, true, 30, 0, 7)),
        )
    }
}
