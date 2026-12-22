package com.spacejump.app.agent

enum class Phase { IDLE, LISTENING, THINKING, ACTING, CONFIRMING, DONE, ERROR }

/** Where a goal with several steps stands: [at] is the current step, counted from 0. */
data class StepProgress(val at: Int, val total: Int, val current: String) {
    val label: String get() = "Step ${minOf(at + 1, total)} of $total"
}

data class AgentStatus(
    val phase: Phase,
    val label: String,
    val detail: String = "",
    val countdown: Int? = null,
    /** Set while Jarvis waits for the user's yes to this step. */
    val approval: Approval? = null,
    val progress: StepProgress? = null,
    /** The user has a part to do; "carry on" picks the task up again. */
    val canResume: Boolean = false,
    /** The goal's steps with whether each is done, shown on the "your turn" card. */
    val checklist: List<Pair<String, Boolean>> = emptyList(),
) {
    companion object {
        val idle = AgentStatus(Phase.IDLE, "Off")
        val listening = AgentStatus(Phase.LISTENING, "Listening")
    }
}

class Halt(val title: String, message: String) : Exception(message)

/** The user said no to a step, or didn't answer in time. */
class Declined(val approval: Approval, val timedOut: Boolean) : Exception(approval.summary)
