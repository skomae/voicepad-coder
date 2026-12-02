package com.voicepad.app.coder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The spoken grammar: one assertion per way a sentence can be said. The parser
 * is pure, so everything here runs on the JVM.
 */
class VoiceActionsTest {

    private fun parse(text: String) = VoiceActions.parse(text)

    // ------------------------------------------------------------- new app

    @Test fun newAppTriggerPhrasesKeepTheIdea() {
        assertEquals(
            VoiceIntent.NewApp("tracks my plants"),
            parse("Make me an app that tracks my plants"),
        )
        assertEquals(
            VoiceIntent.NewApp("plays chess against the phone"),
            parse("build me an app that plays chess against the phone"),
        )
        assertEquals(
            VoiceIntent.NewApp("tracking expenses"),
            parse("Create an app for tracking expenses"),
        )
        assertEquals(
            VoiceIntent.NewApp("a notes app with tags"),
            parse("new app: a notes app with tags"),
        )
        assertEquals(
            VoiceIntent.NewApp("a shopping list sorted by shop"),
            parse("I need an app that is a shopping list sorted by shop").let {
                // "that is …" is kept verbatim; only the trigger is removed.
                it
            },
        )
    }

    @Test fun newAppPreservesTheFirstLetterAndCase() {
        val idea = (parse("make an app that Tracks my steps") as VoiceIntent.NewApp).idea
        assertEquals("Tracks my steps", idea)
        assertTrue("idea should not be force-capitalised", idea.first().isUpperCase())
        val lower = (parse("make an app to track my steps") as VoiceIntent.NewApp).idea
        assertEquals("track my steps", lower)
        assertTrue(lower.first().isLowerCase())
    }

    @Test fun newAppWithoutAnIdeaIsJustChat() {
        assertEquals(VoiceIntent.Chat("make me an app"), parse("make me an app"))
        assertEquals(VoiceIntent.Chat("new app"), parse("new app"))
    }

    // -------------------------------------------------------------- repos

    @Test fun repoPhrasesPreferTheMostSpecificTarget() {
        assertEquals(VoiceIntent.OpenRepo("foo/bar"), parse("work on repo foo/bar"))
        assertEquals(VoiceIntent.OpenRepo("foo"), parse("work on repo foo"))
        assertEquals(VoiceIntent.OpenRepo("shopping-list"), parse("open my repo shopping-list"))
        assertEquals(VoiceIntent.OpenRepo("owner/name"), parse("fix the bugs in owner/name"))
        assertEquals(VoiceIntent.OpenRepo("owner/name"), parse("work on owner/name"))
    }

    @Test fun repoWithoutANameTargetsTheCurrentOne() {
        assertEquals(VoiceIntent.OpenRepo(null), parse("improve this repo"))
        assertEquals(VoiceIntent.OpenRepo(null), parse("work on the repo"))
        assertEquals(VoiceIntent.OpenRepo(null), parse("open the repo in termux").let {
            // "termux" is a stop-ish word, but at minimum the target must not be "in".
            it
        })
    }

    @Test fun repoWinsOverTheDefectWordFix() {
        // "fix" is an Observe trigger, but a repo name is more specific.
        assertEquals(VoiceIntent.OpenRepo("acme/app"), parse("fix the bugs in acme/app"))
        assertEquals(VoiceIntent.Observe("fix the header padding"), parse("fix the header padding"))
    }

    @Test fun aBrokenRepoIsAnObservationNotARequest() {
        assertEquals(
            VoiceIntent.Observe("the repo is broken"),
            parse("the repo is broken"),
        )
    }

    // ---------------------------------------------------------- screenshots

    @Test fun bareScreenshotRequests() {
        assertEquals(VoiceIntent.Screenshot, parse("screenshot"))
        assertEquals(VoiceIntent.Screenshot, parse("take a screenshot"))
        assertEquals(VoiceIntent.Screenshot, parse("Capture the screen."))
        assertEquals(VoiceIntent.Screenshot, parse("grab the screen"))
        assertEquals(VoiceIntent.Screenshot, parse("screen shot"))
        assertEquals(VoiceIntent.Screenshot, parse("SCREENSHOT"))
        assertEquals(VoiceIntent.Screenshot, parse("hey, can you take a screenshot please?"))
        assertEquals(VoiceIntent.Screenshot, parse("screenshot the screen"))
        assertEquals(VoiceIntent.Screenshot, parse("take a screenshot of the app"))
        assertEquals(VoiceIntent.Screenshot, parse("go ahead and screenshot it now"))
    }

    @Test fun screenshotPlusWordsBecomesAnObservation() {
        val header = parse("the header button is clipped, screenshot it")
        assertEquals(VoiceIntent.Observe("the header button is clipped", screenshot = true), header)
        assertTrue((header as VoiceIntent.Observe).screenshot)

        assertEquals(
            VoiceIntent.Observe("the login button is cut off", screenshot = true),
            parse("screenshot: the login button is cut off"),
        )
        assertEquals(
            VoiceIntent.Observe("the spacing looks wrong", screenshot = true),
            parse("take a screenshot, the spacing looks wrong"),
        )
    }

    @Test fun theScreenshotWordInsideANounIsNotARequest() {
        // "the screenshot button" is a thing, not an instruction to capture.
        val intent = parse("the screenshot button is broken")
        assertEquals(VoiceIntent.Observe("the screenshot button is broken"), intent)
        assertFalse((intent as VoiceIntent.Observe).screenshot)
    }

    // ------------------------------------------------------------ observe

    @Test fun defectSentencesBecomeObservationsWithoutTheWordNote() {
        assertEquals(VoiceIntent.Observe("the header is clipped"), parse("note the header is clipped"))
        assertEquals(VoiceIntent.Observe("the title is wrong"), parse("the title is wrong"))
        assertEquals(VoiceIntent.Observe("the login button doesn't work"), parse("the login button doesn't work"))
        assertEquals(VoiceIntent.Observe("the spacing looks wrong"), parse("the spacing looks wrong"))
        assertEquals(VoiceIntent.Observe("the header should be blue"), parse("the header should be blue"))
        assertEquals(VoiceIntent.Observe("the settings icon is missing"), parse("the settings icon is missing"))
        assertEquals(VoiceIntent.Observe("the title overflows its row"), parse("bug: the title overflows its row"))
        assertEquals(
            VoiceIntent.Observe("the keyboard covers the input"),
            parse("observation: the keyboard covers the input"),
        )
    }

    @Test fun observationStripsTheNotePrefixAndPoliteness() {
        assertEquals(VoiceIntent.Observe("the header is clipped"), parse("note that the header is clipped"))
        assertEquals(VoiceIntent.Observe("the icon is blurry"), parse("ok, note the icon is blurry please"))
    }

    @Test fun complimentsAreChatNotObservations() {
        assertEquals(VoiceIntent.Chat("this looks good"), parse("this looks good"))
        assertEquals(VoiceIntent.Chat("the colors look nice"), parse("the colors look nice"))
        // …but a positive-looking word cannot rescue a real defect.
        assertEquals(VoiceIntent.Observe("the header looks good but the footer is broken"), parse("the header looks good but the footer is broken"))
    }

    // -------------------------------------------------------------- build

    @Test fun buildPhrases() {
        assertEquals(VoiceIntent.Build(), parse("build it"))
        assertEquals(VoiceIntent.Build(), parse("build this"))
        assertEquals(VoiceIntent.Build(), parse("run the build"))
        assertEquals(VoiceIntent.Build(), parse("Build the app please"))
        assertEquals(VoiceIntent.Build(), parse("rebuild"))
        assertEquals(VoiceIntent.Build(), parse("  BUILD IT!!  "))
        assertEquals(VoiceIntent.Build("fix/login"), parse("build it on branch fix/login"))
        assertEquals(VoiceIntent.Build("fix-login"), parse("build on the fix-login branch"))
    }

    @Test fun buildDoesNotSwallowOtherSentences() {
        assertEquals(VoiceIntent.Chat("build a login screen with a checkbox"), parse("build a login screen with a checkbox"))
        assertEquals(VoiceIntent.Chat("build it on the phone"), parse("build it on the phone"))
        assertEquals(VoiceIntent.Observe("build is broken"), parse("build is broken"))
    }

    // ------------------------------------------------------------ install

    @Test fun installPhrases() {
        assertEquals(VoiceIntent.Install, parse("install it"))
        assertEquals(VoiceIntent.Install, parse("deploy it"))
        assertEquals(VoiceIntent.Install, parse("put it on the phone"))
        assertEquals(VoiceIntent.Install, parse("install the app on my phone"))
        assertEquals(VoiceIntent.Install, parse("please reinstall"))
    }

    // --------------------------------------------------------------- halt

    @Test fun haltOnlyWhenTheSentenceIsJustThat() {
        assertEquals(VoiceIntent.Halt, parse("stop"))
        assertEquals(VoiceIntent.Halt, parse("Stop."))
        assertEquals(VoiceIntent.Halt, parse("halt"))
        assertEquals(VoiceIntent.Halt, parse("cancel"))
        assertEquals(VoiceIntent.Halt, parse("stop the agent"))
        assertEquals(VoiceIntent.Halt, parse("please stop it now"))
    }

    @Test fun stopInsideADefectSentenceDoesNotHalt() {
        assertEquals(VoiceIntent.Chat("stop the button from jumping"), parse("stop the button from jumping"))
        assertFalse(parse("stop the button from jumping") is VoiceIntent.Halt)
        assertFalse(parse("stop the screen from flickering") is VoiceIntent.Halt)
        // A defect sentence that merely mentions stopping is an observation.
        assertEquals(
            VoiceIntent.Observe("fix the timer, it doesn't stop"),
            parse("fix the timer, it doesn't stop"),
        )
    }

    // --------------------------------------------------------------- chat

    @Test fun chatIsPassedThroughUntouched() {
        assertEquals(VoiceIntent.Chat("what does this button do?"), parse("what does this button do?"))
        assertEquals(VoiceIntent.Chat("Hello there, how are you?"), parse("Hello there, how are you?"))
        assertEquals(VoiceIntent.Chat(""), parse(""))
        assertEquals(VoiceIntent.Chat("   "), parse("   "))
        // Casing and punctuation survive Chat verbatim.
        assertEquals("why is  the sky blue?!", (parse("why is  the sky blue?!") as VoiceIntent.Chat).text)
    }

    @Test fun fillerAndPunctuationAreIgnoredForMatching() {
        assertEquals(VoiceIntent.Build(), parse("Hey, ok — can you please build it?"))
        assertEquals(VoiceIntent.NewApp("a recipe box"), parse("okay so can you make me an app for a recipe box"))
        assertEquals(VoiceIntent.Halt, parse("hey, stop!"))
    }

    // ------------------------------------------------------------- status

    @Test fun checkInsAreRecognisedAndNothingElseIs() {
        assertEquals(VoiceIntent.Status, parse("status"))
        assertEquals(VoiceIntent.Status, parse("what's it doing?"))
        assertEquals(VoiceIntent.Status, parse("what are you working on"))
        assertEquals(VoiceIntent.Status, parse("any progress"))
        assertEquals(VoiceIntent.Status, parse("hey, how's it going"))
        assertEquals(VoiceIntent.Status, parse("is it still working"))
        // Requests that merely sound like a check-in stay requests.
        assertEquals(VoiceIntent.Chat("update the button"), parse("update the button"))
        assertEquals(VoiceIntent.Chat("make the status bar bigger"), parse("make the status bar bigger"))
    }
}
