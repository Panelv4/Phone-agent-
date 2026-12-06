package dev.phoneagent.agent

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The §6 failure taxonomy: every outcome maps to exactly one documented status, and no
 * path can return an unmapped state. Pure functions, exhaustively covered.
 */
class RunStatusTaxonomyTest {

    @Test
    fun `every outcome maps to its documented status`() {
        assertEquals(RunStatus.DONE, statusForOutcome(RunOutcome.Success("ok"), true))
        assertEquals(RunStatus.DONE, statusForOutcome(RunOutcome.Success("ok"), null))
        assertEquals(RunStatus.UNVERIFIED, statusForOutcome(RunOutcome.Success("ok"), false))
        assertEquals(RunStatus.FAILED, statusForOutcome(RunOutcome.Failed("boom"), null))
        // D: a question for the human is WAITING, never a failure.
        assertEquals(
            RunStatus.AWAITING_INPUT,
            statusForOutcome(RunOutcome.NeedsInput("which network?"), null),
        )
        assertEquals(RunStatus.TIMED_OUT, statusForOutcome(RunOutcome.TimedOut("slow"), null))
        assertEquals(RunStatus.FAILED, statusForOutcome(RunOutcome.Aborted("limit"), null))
        assertEquals(RunStatus.STOPPED, statusForOutcome(RunOutcome.StoppedByUser, null))
    }

    @Test
    fun `success is only verified when the last executed step actually changed the screen`() {
        // A run whose final executed step showed no effect must not claim plain DONE.
        assertEquals(
            RunStatus.UNVERIFIED,
            statusForOutcome(RunOutcome.Success("wifi is on"), lastStepVerified = false)
        )
        // Unverified evidence must not downgrade a failure or a timeout.
        assertEquals(RunStatus.FAILED, statusForOutcome(RunOutcome.Failed("x"), false))
        assertEquals(RunStatus.TIMED_OUT, statusForOutcome(RunOutcome.TimedOut("x"), false))
    }

    @Test
    fun `recovery flag switches the mid-run status`() {
        assertEquals(RunStatus.RECOVERING, stepStatus(recoveryActive = true))
        assertEquals(RunStatus.RUNNING, stepStatus(recoveryActive = false))
    }
}
