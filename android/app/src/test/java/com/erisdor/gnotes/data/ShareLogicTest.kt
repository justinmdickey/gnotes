package com.erisdor.gnotes.data

import com.erisdor.gnotes.model.CreatedInvite
import com.erisdor.gnotes.model.ShareInfo
import com.erisdor.gnotes.model.UserSummary
import org.junit.Assert.assertEquals
import org.junit.Test

class ShareLogicTest {
    private val users = listOf(UserSummary("1", "me", "Me"), UserSummary("2", "ann", "Ann"), UserSummary("3", "bob", "Bob"), UserSummary("4", "cy", ""))

    @Test fun leavesOutYouAndPeopleAlreadyShared() =
        assertEquals(listOf("ann", "cy"), ShareLogic.candidates(users, listOf(ShareInfo("s", "bob")), "me", "").map { it.username })

    @Test fun filtersByNameOrUsername() {
        assertEquals(listOf("bob"), ShareLogic.candidates(users, emptyList(), "me", "BO").map { it.username })
        assertEquals(listOf("cy"), ShareLogic.candidates(users, emptyList(), "me", "cy").map { it.username })
    }

    @Test fun inviteLinkPrefersTheServersOwnUrl() {
        assertEquals("https://x.test/join/tok", ShareLogic.inviteUrl("https://x.test/", CreatedInvite(token = "tok")))
        assertEquals("https://other/j", ShareLogic.inviteUrl("https://x.test", CreatedInvite(token = "tok", url = "https://other/j")))
    }

    @Test fun roleLabels() { assertEquals("Can edit", ShareLogic.roleLabel("editor")); assertEquals("owner", ShareLogic.roleLabel("owner")) }
}
