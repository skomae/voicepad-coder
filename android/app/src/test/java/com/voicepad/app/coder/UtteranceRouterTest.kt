package com.voicepad.app.coder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The routing table behind CoderController.handleUtterance: one spoken
 * sentence + a little state in, one action out. Pure, so the whole table runs
 * here without a Context, a workspace or a device.
 */
class UtteranceRouterTest {

    private fun route(text: String, context: RoutingContext = RoutingContext()): UtteranceAction =
        UtteranceRouter.route(VoiceActions.parse(text), context, text)

    private val idleWithProject = RoutingContext(hasFocusedProject = true)
    private val running = RoutingContext(hasFocusedProject = true, running = true)

    // ------------------------------------------------------------- new app

    @Test fun ideaBecomesAProjectWithTheSpeakersWords() {
        assertEquals(
            UtteranceAction.CreateApp("tracks my plants"),
            route("make me an app that tracks my plants"),
        )
        // No project needed: an idea is how you get one.
        assertEquals(
            UtteranceAction.CreateApp("tracks my plants"),
            route("make me an app that tracks my plants", RoutingContext()),
        )
    }

    // ----------------------------------------------------------- observing

    @Test fun anObservationGoesToTheFocusedProject() {
        assertEquals(UtteranceAction.Observe("the button is clipped", false), route("the button is clipped", idleWithProject))
        assertEquals(UtteranceAction.Observe("the header overlaps", false), route("the header overlaps", idleWithProject))
        // A plain sentence is an observation, not a chat reply.
        assertEquals(UtteranceAction.Observe("it looks cramped", false), route("it looks cramped", idleWithProject))
    }

    @Test fun observationAsksForAScreenshotWhenTheSentenceDoes() {
        val action = route("the button is clipped, take a screenshot", idleWithProject)
        assertEquals(UtteranceAction.Observe("the button is clipped", true), action)
    }

    @Test fun aBareScreenshotRequestIsJustAScreenshot() {
        assertEquals(UtteranceAction.Screenshot, route("take a screenshot", idleWithProject))
        assertEquals(UtteranceAction.Screenshot, route("screenshot", idleWithProject))
    }

    @Test fun nothingToObserveWithoutAProject() {
        assertEquals(UtteranceAction.NeedProject, route("the button is clipped", RoutingContext()))
        assertEquals(UtteranceAction.NeedProject, route("screenshot", RoutingContext()))
        assertEquals(UtteranceAction.NeedProject, route("hello there", RoutingContext()))
    }

    // ------------------------------------------------------------ steering

    @Test fun wordsSpokenMidRunQueueInsteadOfReplacingTheTask() {
        assertEquals(UtteranceAction.QueueSteering("the button is clipped"), route("the button is clipped", running))
        assertEquals(UtteranceAction.QueueSteering("hello there"), route("hello there", running))
        // Even a screenshot request waits its turn: the run owns the project.
        assertEquals(UtteranceAction.QueueSteering("the header overlaps, take a screenshot"), route("the header overlaps, take a screenshot", running))
    }

    @Test fun buildAndInstallMidRunWaitForTheCurrentTurn() {
        assertTrue(route("build it", running) is UtteranceAction.QueueSteering)
        assertTrue(route("install it", running) is UtteranceAction.QueueSteering)
    }

    @Test fun stopIsTheOneThingThatActsImmediately() {
        assertEquals(UtteranceAction.Halt, route("stop", running))
        assertEquals(UtteranceAction.NothingRunning, route("stop", idleWithProject))
    }

    // ------------------------------------------------------- build/install

    @Test fun buildAndInstallNeedAProjectAndGoStraightThrough() {
        assertEquals(UtteranceAction.Build(null), route("build it", idleWithProject))
        assertEquals(UtteranceAction.Install, route("install it", idleWithProject))
        assertEquals(UtteranceAction.NeedProject, route("build it", RoutingContext()))
        assertEquals(UtteranceAction.NeedProject, route("install it", RoutingContext()))
    }

    // --------------------------------------------------------------- repos

    @Test fun repoRequestsCarryTheirTarget() {
        assertEquals(UtteranceAction.OpenRepo("skomae/plants"), route("work on the repo skomae/plants", RoutingContext()))
        // "the repo" with a project focused means that project's own repo.
        assertEquals(UtteranceAction.OpenRepo(null), route("open the repo", idleWithProject))
        assertEquals(UtteranceAction.NeedProject, route("open the repo", RoutingContext()))
    }

    // --------------------------------------------------------------- ideas

    @Test fun theBriefIsSentOnlyWhenTheModelWroteItAndTheUserKeptIt() {
        val draft = "a plant tracker"
        val brief = Spec("GOAL: track plants.", usedModel = true, modelName = "qwen2.5-0.5b-instruct-q4.gguf")
        assertEquals(brief.text, Ideas.toSend(draft, brief, escaped = false))
        // "model didn't help, use my words"
        assertEquals(draft, Ideas.toSend(draft, brief, escaped = true))
        // A model that answered nothing usable never replaces the words.
        assertEquals(draft, Ideas.toSend(draft, Spec(draft, usedModel = false, modelName = null), escaped = false))
        // Off (no spec at all): the words, unchanged.
        assertEquals(draft, Ideas.toSend(draft, null, escaped = false))
    }

    // ----------------------------------------------------------- follow-ups

    @Test fun plainWordsGoBackToALiveSession() {
        val held = RoutingContext(hasFocusedProject = true, liveSession = true)
        assertEquals(UtteranceAction.FollowUp("add a dark mode"), route("add a dark mode", held))
    }

    @Test fun whileWorkingTheSameWordsSteerAndWhileObservingTheyAreANote() {
        val live = RoutingContext(hasFocusedProject = true, running = true, liveSession = true)
        assertEquals(UtteranceAction.QueueSteering("add a dark mode"), route("add a dark mode", live))
        val observing = RoutingContext(hasFocusedProject = true, liveSession = true, observing = true)
        assertEquals(UtteranceAction.Observe("add a dark mode", false), route("add a dark mode", observing))
    }

    @Test fun statusOnlyReads() {
        assertEquals(UtteranceAction.Status, route("what's it doing", running))
        assertEquals(UtteranceAction.Status, route("status", RoutingContext(hasFocusedProject = true, liveSession = true)))
        assertEquals(UtteranceAction.NothingRunning, route("any progress", idleWithProject))
        assertEquals(UtteranceAction.NeedProject, route("status", RoutingContext()))
    }

    // -------------------------------------------------------------- phases

    @Test fun projectChipsFollowTheStateNotTheString() {
        assertEquals(ProjectPhase.RUNNING, ProjectStatuses.phase(busy = true, status = "Vibing…", hasApk = false, built = false))
        assertEquals(ProjectPhase.READY, ProjectStatuses.phase(busy = false, status = "Built on GitHub", hasApk = true, built = true))
        assertEquals(ProjectPhase.BUILT, ProjectStatuses.phase(busy = false, status = "Built on GitHub", hasApk = false, built = true))
        assertEquals(ProjectPhase.FAILED, ProjectStatuses.phase(busy = false, status = "Build failed", hasApk = false, built = false))
        assertEquals(ProjectPhase.DRAFT, ProjectStatuses.phase(busy = false, status = "Ready to vibe", hasApk = false, built = false))
    }

    @Test fun aFinishedRunReadsAsBuilt() {
        assertTrue(ProjectStatuses.looksBuilt("Vibed — review the log, then build"))
        assertTrue(ProjectStatuses.looksBuilt("Built on GitHub"))
        assertTrue(ProjectStatuses.looksBuilt("Exported — build it on the Mac, then tap Install"))
        assertTrue(ProjectStatuses.looksBuilt("installed via Shizuku"))
        assertTrue(!ProjectStatuses.looksBuilt("Ready to vibe"))
        assertTrue(!ProjectStatuses.looksBuilt("Writing the project…"))
    }
}
