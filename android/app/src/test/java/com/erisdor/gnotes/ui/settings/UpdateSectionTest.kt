package com.erisdor.gnotes.ui.settings

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.erisdor.gnotes.update.ReleaseInfo
import com.erisdor.gnotes.update.UpdateState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

class UpdateLogicTest {
    private val info = ReleaseInfo("android-v0.2.0", "0.2.0", "gnotes-0.2.0.apk", "u", 5, "s", "n")

    @Test fun everyStepHasOneLineAndOneButton() {
        fun at(s: UpdateState) = UpdateLogic.line(s) to UpdateLogic.button(s)
        assertEquals("0.2.0 available" to "Update", at(UpdateState.Available(info)))
        assertEquals("Downloading 0.2.0 · 37%" to null, at(UpdateState.Downloading(info, 37, 100)))
        assertEquals("Downloading 0.2.0" to null, at(UpdateState.Downloading(info, 37, -1)))
        assertEquals("Allow installs to continue" to "Allow", at(UpdateState.NeedsInstallPermission(info)))
        assertEquals("Installing 0.2.0…" to null, at(UpdateState.Installing(info)))
        assertEquals("Ready to install 0.2.0" to "Install", at(UpdateState.AwaitingConfirmation(info)))
        assertEquals("Install canceled" to "Try again", at(UpdateState.Failed("Install canceled", info)))
    }

    @Test fun theCheckRowSaysWhatHappened() {
        assertNull(UpdateLogic.checkLine(UpdateState.Idle)); assertNull(UpdateLogic.line(UpdateState.Failed("x")))
        assertEquals("Checking…", UpdateLogic.checkLine(UpdateState.Checking)); assertFalse(UpdateLogic.checkEnabled(UpdateState.Checking))
        assertEquals("Up to date", UpdateLogic.checkLine(UpdateState.UpToDate(1)))
        assertEquals("Can't reach the update server", UpdateLogic.checkLine(UpdateState.Failed("Can't reach the update server")))
    }

    @Test fun aRefusedCheckAsksForAToken() {
        assertEquals("Needs an update token", UpdateLogic.checkLine(UpdateState.NeedsToken(false)))
        assertEquals("That token was refused", UpdateLogic.checkLine(UpdateState.NeedsToken(true)))
        assertTrue(UpdateLogic.checkIsError(UpdateState.NeedsToken(false))); assertFalse(UpdateLogic.checkEnabled(UpdateState.NeedsToken(false)))
        assertTrue(UpdateLogic.showToken(UpdateState.NeedsToken(false), false)); assertTrue(UpdateLogic.showToken(UpdateState.Idle, true))
        assertFalse(UpdateLogic.showToken(UpdateState.Idle, false)); assertFalse(UpdateLogic.showToken(UpdateState.Disabled, true))
    }

    @Test fun notesAreShort() {
        assertEquals("Faster lists.\n• Sorting", UpdateLogic.shortNotes("## New\n\nFaster lists.\n- Sorting\n---\nMore"))
        assertEquals("a\nb…", UpdateLogic.shortNotes("a\nb\nc", lines = 2))
        assertTrue(UpdateLogic.shortNotes("x".repeat(900)).length <= 401)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UpdateSectionTest {
    @get:Rule val rule = createComposeRule()

    @Test fun anOfferReplacesTheCheckAndItsButtonActs() {
        var acted = 0
        rule.setContent { UpdateSection(UpdateState.Available(ReleaseInfo("android-v0.2.0", "0.2.0", "a", "u", 5, "s", "Faster lists.")), "0.1.0", false, {}, { acted++ }, {}, {}) }
        rule.onNodeWithText("0.1.0").assertIsDisplayed(); rule.onNodeWithText("Faster lists.").assertIsDisplayed()
        rule.onNodeWithText("Check for updates").assertDoesNotExist(); rule.onNodeWithText("Update token").assertDoesNotExist()
        rule.onNodeWithText("Update").performClick()
        assertEquals(1, acted)
    }

    @Test fun aListThatCouldNotLoadSaysWhyAndTriesAgain() {
        var tries = 0
        rule.setContent { SettingsSection("Keys") { LoadedRows<String>(null, "Can't reach the server.", "your keys", "No keys yet", { tries++ }) {} } }
        rule.onNodeWithText("Couldn't load your keys").assertIsDisplayed(); rule.onNodeWithText("Can't reach the server.").assertIsDisplayed()
        rule.onNodeWithText("Try again").performClick()
        assertEquals(1, tries)
    }

    @Test fun anEmptyListSaysSo() {
        rule.setContent { SettingsSection("Keys") { LoadedRows(emptyList<String>(), null, "your keys", "No keys yet", {}) {} } }
        rule.onNodeWithText("No keys yet").assertIsDisplayed()
    }
}

class SettingsOrderTest {
    @Test fun sectionsComeInTheSuiteOrderWithUpdateLast() {
        val src = java.io.File("src/main/java/com/erisdor/gnotes/ui/settings/SettingsScreen.kt").readText().substringAfter("private fun RootPage").substringBefore("private fun InvitesSection")
        val names = Regex("""(?:SettingsSection\("(\w+)"\)|(Update)Section\()""").findAll(src).map { it.groupValues[1] + it.groupValues[2] }.toList()
        assertEquals(listOf("Server", "Notes", "Sharing", "Notifications", "Appearance", "About", "Update"), names)
        assertFalse(src.substringAfter("SettingsSection(\"About\")").substringBefore("UpdateSection(").contains("Version"))
    }

    @Test fun licensesListTheAppFirst() { assertEquals("Gnotes", Licenses.ALL.first().name) }
}
