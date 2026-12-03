package net.sigmabeta.chipbox.browserstate

internal class FakeClock(private var next: Long = 1L) {
    fun now(): Long = next++
}
