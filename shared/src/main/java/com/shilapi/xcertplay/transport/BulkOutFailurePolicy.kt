package com.shilapi.xcertplay.transport

/**
 * The NCM bulk-out failure ladder once the data path is live (issue #12). It used to give up only
 * after 25 failures, each up to a 500 ms write timeout plus a clear-halt control transfer, with the
 * interface reset at the 5th and the re-claim at the 12th, all under the write lock: the screen
 * froze for well over ten seconds before the session reconnected.
 *
 * Now: clear-halt once, at the first failure (the reset and re-claim clear it again themselves);
 * reset the data interface at the 2nd failure and re-claim it at the 3rd; give up once a failure
 * after the re-claim lands [GIVE_UP_AFTER_MILLIS] after the run started, or at [MAX_FAILURES].
 *
 * None of this applies before the first bulk-out completed. The phone may send a frame seconds before
 * it accepts one: on the GS5 it took 2 to 14 s after StartSession. In the 2026-12-22 and 2026-12-27
 * car logs all 5 starts with such an early frame were reset at the 2nd failure and given up after
 * about 8 s, and all 6 without one connected. Until then only [giveUpFirstWrite] ends the wait.
 */
internal object BulkOutFailurePolicy {
    const val RESET_AT_FAILURE = 2
    const val RECLAIM_AT_FAILURE = 3
    const val MAX_FAILURES = 25
    const val GIVE_UP_AFTER_MILLIS = 3_000L
    const val FIRST_WRITE_GIVE_UP_MILLIS = 25_000L

    fun clearHalt(failures: Int): Boolean = failures == 1

    fun giveUp(failures: Int, elapsedMillis: Long): Boolean =
        failures >= MAX_FAILURES || (failures > RECLAIM_AT_FAILURE && elapsedMillis >= GIVE_UP_AFTER_MILLIS)

    /** The phone sends but has accepted nothing since the first attempt [elapsedMillis] ago. */
    fun giveUpFirstWrite(elapsedMillis: Long): Boolean = elapsedMillis >= FIRST_WRITE_GIVE_UP_MILLIS

    /** Which failures reach the exported report; the rest stay in logcat. */
    fun report(failures: Int, giveUp: Boolean): Boolean =
        failures == 1 || failures == RESET_AT_FAILURE || failures == RECLAIM_AT_FAILURE || giveUp
}
