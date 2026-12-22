package com.example.vpn

/** A probe result is provisional until startLoop returns and no shutdown occurred. */
internal class SmartConnectAttemptOutcome {
    private var startupFinished = false
    private var probeSucceeded = false
    private var failed = false

    @Synchronized fun startupFinished() { startupFinished = true }
    @Synchronized fun probeSucceeded() { probeSucceeded = true }
    @Synchronized fun failed() { failed = true }
    @Synchronized fun canConnect(): Boolean = startupFinished && probeSucceeded && !failed
}
