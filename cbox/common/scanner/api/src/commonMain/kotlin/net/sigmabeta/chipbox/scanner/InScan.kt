package net.sigmabeta.chipbox.scanner

/**
 * A state or an event of the scanner, with the scan it is from. [scanId] is the same throughout one scan and larger in
 * each later one, from 1. It is 0 before the first.
 */
data class InScan<out T>(val scanId: Long, val value: T)
