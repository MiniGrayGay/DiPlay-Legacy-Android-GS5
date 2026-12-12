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
 */
internal object BulkOutFailurePolicy {
    const val RESET_AT_FAILURE = 2
    const val RECLAIM_AT_FAILURE = 3
    const val MAX_FAILURES = 25
    const val GIVE_UP_AFTER_MILLIS = 3_000L

    fun clearHalt(failures: Int): Boolean = failures == 1

    fun giveUp(failures: Int, elapsedMillis: Long): Boolean =
        failures >= MAX_FAILURES || (failures > RECLAIM_AT_FAILURE && elapsedMillis >= GIVE_UP_AFTER_MILLIS)

    /** Which failures reach the exported report; the rest stay in logcat. */
    fun report(failures: Int, giveUp: Boolean): Boolean =
        failures == 1 || failures == RESET_AT_FAILURE || failures == RECLAIM_AT_FAILURE || giveUp
}
