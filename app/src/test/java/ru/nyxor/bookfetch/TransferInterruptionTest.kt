package ru.nyxor.bookfetch

import org.junit.Assert.*
import org.junit.Test

class TransferInterruptionTest {
    @Test fun onlySafeTransferStagesAreRequeuedAfterSystemStop() {
        val row = DownloadJobEntity("id","yandex","AudioBook:book","Book",QueueStates.RUNNING,
            createdAt=1,stage="download")
        for (stage in listOf("metadata","metadata_network_retry","transfer_network_retry","audio_cache_check","audio_connect","audio_network_retry","download","audio_verify")) {
            assertEquals(QueueStates.QUEUED,interruptedTransferState(row.copy(stage=stage),true))
            assertEquals(QueueStates.INTERRUPTED,interruptedTransferState(row.copy(stage=stage),false))
        }
        assertEquals(QueueStates.INTERRUPTED,interruptedTransferState(row.copy(stage="save"),true))
        assertEquals(QueueStates.INTERRUPTED,interruptedTransferState(row.copy(stage=null),true))
    }
}
