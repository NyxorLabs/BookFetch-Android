package ru.nyxor.bookfetch

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Test
import ru.nyxor.bookfetch.provider.BookReference

class ParallelQueueTest {
    private class FakeDao : DownloadDao {
        private val rows = MutableStateFlow<List<DownloadJobEntity>>(emptyList())
        override fun observeAll(): Flow<List<DownloadJobEntity>> = rows
        override fun observeCount(): Flow<Int> = rows.map { it.size }
        override suspend fun find(id: String) = rows.value.firstOrNull { it.id == id }
        override suspend fun findBook(providerId: String, bookId: String) =
            rows.value.firstOrNull { it.providerId == providerId && it.bookId == bookId }
        override suspend fun nextQueued() = rows.value.filter { it.state == QueueStates.QUEUED }
            .minWithOrNull(compareBy<DownloadJobEntity> { it.createdAt }.thenBy { it.id })
        override suspend fun recoverInterrupted() = Unit
        override suspend fun upsert(job: DownloadJobEntity) {
            rows.update { old -> old.filterNot { it.id == job.id } + job }
        }
        override suspend fun delete(job: DownloadJobEntity) {
            rows.update { old -> old.filterNot { it.id == job.id } }
        }
    }

    @Test fun changingLimitAndPausingOneJobDoNotCancelOthers() = runBlocking {
        withTimeout(10000) {
            val dao = FakeDao()
            val limit = MutableStateFlow(2)
            val started = Channel<String>(Channel.UNLIMITED)
            val gates = (1..3).associate { "TextBook:b$it" to CompletableDeferred<Unit>() }
            val queue = DownloadQueue(dao, mapOf("yandex" to DownloadHandler { job, progress ->
                progress(EpubProgress("download", 100, 1000))
                started.send(job.bookId)
                gates.getValue(job.bookId).await()
                SavedEpub("content://fixture/" + job.id, 1000)
            }), deleteOutput = { _, _ -> }, clearPartial = {}, readPartial = { 100L to 1000L }, parallelism = limit)
            for (i in 1..3) {
                assertTrue(queue.enqueue(BookReference("yandex","TextBook:b$i","Book $i",kind = "TextBook"), true))
            }
            val runner = launch { queue.runUntilIdle() }
            val first = started.receive()
            val second = started.receive()
            assertNotEquals(first, second)
            val third = gates.keys.single { it != first && it != second }
            assertEquals(2, dao.observeAll().first().count { it.state == QueueStates.RUNNING })
            limit.value = 1
            yield()
            val firstRow = requireNotNull(dao.findBook("yandex", first))
            queue.pause(firstRow.id)
            dao.observeAll().first { rows -> rows.any { it.id == firstRow.id && it.state == QueueStates.PAUSED } }
            assertEquals(QueueStates.RUNNING, dao.findBook("yandex", second)?.state)
            assertEquals(QueueStates.QUEUED, dao.findBook("yandex", third)?.state)
            gates.getValue(second).complete(Unit)
            assertEquals(third, started.receive())
            gates.getValue(third).complete(Unit)
            runner.join()
            assertEquals(2, dao.observeAll().first().count { it.state == QueueStates.COMPLETED })
            assertEquals(QueueStates.PAUSED, dao.find(firstRow.id)?.state)
        }
    }

    @Test fun deletingOneJobDoesNotBlockOtherJobControls() = runBlocking {
        withTimeout(10000) {
            val dao = FakeDao()
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val queue = DownloadQueue(dao, mapOf("yandex" to DownloadHandler { _, _ ->
                error("not used")
            }), deleteOutput = { _, _ -> entered.complete(Unit); release.await() },
                clearPartial = {}, readPartial = { 0L to null })
            val first = DownloadJobEntity("a","yandex","TextBook:a","A",QueueStates.COMPLETED,100,100,1,outputUri="content://fixture/a")
            val second = DownloadJobEntity("b","yandex","TextBook:b","B",QueueStates.PAUSED,createdAt=2,exportAuthorized=true)
            dao.upsert(first)
            dao.upsert(second)
            try {
                queue.requestRemove(first.id, true)
                entered.await()
                assertEquals(mapOf(first.id to true), queue.removing.value)
                queue.resume(second.id)
                assertEquals(QueueStates.QUEUED, dao.find(second.id)?.state)
                queue.remove(first.id, false)
                assertNotNull(dao.find(first.id))
            } finally { release.complete(Unit) }
            queue.removing.first { it.isEmpty() }
            assertNull(dao.find(first.id))
            assertNotNull(dao.find(second.id))
        }
    }

    @Test fun failedDeletionKeepsRecordAndReleasesReservation() = runBlocking {
        withTimeout(10000) {
            val dao = FakeDao()
            val queue = DownloadQueue(dao, emptyMap(),
                deleteOutput = { _, _ -> throw EpubFailure("delete_file") },
                clearPartial = {}, readPartial = { 0L to null })
            val row = DownloadJobEntity("a","yandex","TextBook:a","A",QueueStates.COMPLETED,100,100,1,outputUri="content://fixture/a")
            dao.upsert(row)
            queue.requestRemove(row.id, true)
            queue.removalErrors.first { row.id in it }
            queue.removing.first { it.isEmpty() }
            assertEquals(row, dao.find(row.id))
            assertEquals("delete_file", queue.removalErrors.value[row.id])
            queue.remove(row.id)
            assertNull(dao.find(row.id))
            assertTrue(queue.removalErrors.value.isEmpty())
        }
    }

    @Test fun boundsAndWeightedNotification() {
        assertEquals(1, normalizeParallelism(0))
        assertEquals(4, normalizeParallelism(99))
        val one = DownloadJobEntity("a","yandex","a","A",QueueStates.RUNNING,50,100,1,"download")
        val two = DownloadJobEntity("b","yandex","b","B",QueueStates.RUNNING,100,300,2,"download")
        assertEquals(37, aggregateNotificationPercent(listOf(one,two)))
        assertNull(aggregateNotificationPercent(listOf(one,two.copy(totalBytes = null))))
    }
}
