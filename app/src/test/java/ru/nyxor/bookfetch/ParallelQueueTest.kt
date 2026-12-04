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

    @Test fun boundsAndWeightedNotification() {
        assertEquals(1, normalizeParallelism(0))
        assertEquals(4, normalizeParallelism(99))
        val one = DownloadJobEntity("a","yandex","a","A",QueueStates.RUNNING,50,100,1,"download")
        val two = DownloadJobEntity("b","yandex","b","B",QueueStates.RUNNING,100,300,2,"download")
        assertEquals(37, aggregateNotificationPercent(listOf(one,two)))
        assertNull(aggregateNotificationPercent(listOf(one,two.copy(totalBytes = null))))
    }
}
