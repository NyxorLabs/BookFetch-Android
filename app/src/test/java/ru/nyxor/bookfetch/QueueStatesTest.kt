package ru.nyxor.bookfetch

import org.junit.Assert.*
import org.junit.Test

class QueueStatesTest {
    private fun job(state: String, stage: String? = null) =
        DownloadJobEntity("id", "yandex", "TextBook:book", "Title", state,
            500, 1000, 123, stage, "network", "content://example/book")

    @Test fun cancelIsAllowedExceptWhenSavingOrTerminal() {
        assertTrue(QueueStates.canCancel(job(QueueStates.QUEUED)))
        assertTrue(QueueStates.canCancel(job(QueueStates.RUNNING, "download")))
        assertFalse(QueueStates.canCancel(job(QueueStates.RUNNING, "save")))
        assertFalse(QueueStates.canCancel(job(QueueStates.COMPLETED)))
        assertFalse(QueueStates.canCancel(job(QueueStates.CANCELLING)))
    }
    @Test fun retryAndRemovalAreRestricted() {
        for (state in listOf(QueueStates.FAILED, QueueStates.CANCELED, QueueStates.INTERRUPTED)) {
            assertTrue(QueueStates.canRetry(state))
            assertTrue(QueueStates.canRemove(state))
        }
        assertFalse(QueueStates.canRetry(QueueStates.COMPLETED))
        assertTrue(QueueStates.canRemove(QueueStates.COMPLETED))
        assertFalse(QueueStates.canRemove(QueueStates.RUNNING))
        assertFalse(QueueStates.canRetry(QueueStates.QUEUED))
    }
    @Test fun onlyCompletedJobsWithSavedOutputCanDeleteFiles() {
        assertTrue(QueueStates.canDeleteFile(job(QueueStates.COMPLETED)))
        assertFalse(QueueStates.canDeleteFile(job(QueueStates.COMPLETED).copy(outputUri = null)))
        assertFalse(QueueStates.canDeleteFile(job(QueueStates.COMPLETED).copy(outputUri = "")))
        assertFalse(QueueStates.canDeleteFile(job(QueueStates.FAILED)))
        assertFalse(QueueStates.canDeleteFile(job(QueueStates.RUNNING)))
    }

    @Test fun retryClearsTransferDataButKeepsIdentity() {
        val old = job(QueueStates.FAILED)
        val reset = QueueStates.reset(old)
        assertEquals(old.id, reset.id)
        assertEquals(old.bookId, reset.bookId)
        assertEquals(QueueStates.QUEUED, reset.state)
        assertEquals(0L, reset.bytesDownloaded)
        assertNull(reset.totalBytes)
        assertNull(reset.errorCode)
        assertNull(reset.outputUri)
        assertNull(reset.stage)
    }
}
