package me.laumss.docucraft.convert

/** Serializes completion UI with both halves of the asynchronous host close. */
internal class ResultDelivery {
    enum class Action { NONE, WAIT, REVEAL, PRESENT }
    private var closing = false
    private var awaitingHostClose = false
    private var revealing = false
    var generation = 0
        private set

    fun beginClose() {
        closing = true
        awaitingHostClose = true
        revealing = false
        generation++
    }

    fun hostClosed() { awaitingHostClose = false }
    fun closeFinished(success: Boolean) {
        closing = false
        if (!success) awaitingHostClose = false
    }

    fun revealFailed(token: Int) {
        if (token == generation) revealing = false
    }

    fun next(hasResult: Boolean, opening: Boolean, ready: Boolean): Action {
        if (!hasResult) { revealing = false; return Action.NONE }
        if (closing || awaitingHostClose || opening) return Action.WAIT
        if (ready) { revealing = false; return Action.PRESENT }
        if (revealing) return Action.WAIT
        revealing = true
        generation++
        return Action.REVEAL
    }
}
