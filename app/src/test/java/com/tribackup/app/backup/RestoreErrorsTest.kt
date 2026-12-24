package com.tribackup.app.backup

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RestoreErrorsTest {
    private val time = "tar: settime 1798093450 files/: Operation not permitted"

    @Test fun `only the time of a folder failed`() {
        // Seen on Android 17 without root: the app had made its "files" folder already.
        assertTrue(onlyTimesFailed("$time\ntar: had errors"))
    }

    @Test fun `anything else still counts as a failure`() {
        assertFalse(onlyTimesFailed("$time\ntar: write: No space left on device\ntar: had errors"))
        assertFalse(onlyTimesFailed("tar: had errors"))
        assertFalse(onlyTimesFailed(""))
    }
}
