package com.ella.music.player

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackLyricRequestsTest {
    @Test
    fun differentKeysKeepIndependentPendingRevisionsInGlobalOrder() {
        val requests = PlaybackLyricRequests()

        requests.request("song-a")
        requests.request("song-b")
        requests.request("song-c")

        val pending = requests.revisions.value
        assertEquals(setOf("song-a", "song-b", "song-c"), pending.keys)
        val revisionA = pending.getValue("song-a")
        val revisionB = pending.getValue("song-b")
        val revisionC = pending.getValue("song-c")
        assertTrue(revisionA < revisionB)
        assertTrue(revisionB < revisionC)
    }

    @Test
    fun repeatedRequestForSameKeyReplacesOnlyThatKeysPendingRevision() {
        val requests = PlaybackLyricRequests()

        requests.request("song-a")
        val firstA = requests.revisions.value.getValue("song-a")
        requests.request("song-b")
        val revisionB = requests.revisions.value.getValue("song-b")
        requests.request("song-a")
        val secondA = requests.revisions.value.getValue("song-a")

        assertTrue(secondA > firstA)
        assertTrue(secondA > revisionB)
        assertEquals(mapOf("song-a" to secondA, "song-b" to revisionB), requests.revisions.value)
    }

    @Test
    fun staleAcknowledgeCannotRemoveNewerRequest() {
        val requests = PlaybackLyricRequests()

        requests.request("song-a")
        val staleRevision = requests.revisions.value.getValue("song-a")
        requests.request("song-a")
        val currentRevision = requests.revisions.value.getValue("song-a")
        requests.request("song-b")
        val revisionB = requests.revisions.value.getValue("song-b")

        requests.acknowledge("song-a", staleRevision)

        assertEquals(
            mapOf("song-a" to currentRevision, "song-b" to revisionB),
            requests.revisions.value
        )

        requests.acknowledge("song-a", currentRevision)

        assertEquals(mapOf("song-b" to revisionB), requests.revisions.value)
    }

    @Test
    fun acknowledgeOnlyConsumesAnExactPendingRevision() {
        val requests = PlaybackLyricRequests()
        requests.request("song-a")
        val revision = requests.revisions.value.getValue("song-a")

        requests.acknowledge("song-a", revision + 1)
        requests.acknowledge("missing-song", revision)
        requests.acknowledge("song-a", 0L)

        assertEquals(mapOf("song-a" to revision), requests.revisions.value)

        requests.acknowledge("song-a", revision)
        requests.acknowledge("song-a", revision)

        assertTrue(requests.revisions.value.isEmpty())
    }

    @Test
    fun clearDropsPendingRequestsButKeepsRevisionOrderMonotonic() {
        val requests = PlaybackLyricRequests()
        requests.request("song-a")
        requests.request("song-b")
        val clearedRevision = requests.revisions.value.getValue("song-b")

        requests.clear()

        assertTrue(requests.revisions.value.isEmpty())

        requests.request("song-a")
        val nextRevision = requests.revisions.value.getValue("song-a")
        assertTrue(nextRevision > clearedRevision)

        requests.acknowledge("song-a", clearedRevision)
        assertEquals(mapOf("song-a" to nextRevision), requests.revisions.value)
    }

    @Test
    fun concurrentRequestsProduceUniqueRevisionsWithoutDroppingKeys() {
        val requests = PlaybackLyricRequests()
        val keyCount = 32
        val start = CountDownLatch(1)
        val done = CountDownLatch(keyCount)
        val workers = (0 until keyCount).map { index ->
            thread(start = false) {
                try {
                    start.await()
                    requests.request("song-$index")
                } finally {
                    done.countDown()
                }
            }
        }

        workers.forEach { it.start() }
        start.countDown()
        assertTrue(done.await(10, TimeUnit.SECONDS))
        workers.forEach { it.join() }

        val pending = requests.revisions.value
        assertFalse(pending.isEmpty())
        assertEquals(keyCount, pending.size)
        assertEquals((1L..keyCount.toLong()).toSet(), pending.values.toSet())
    }
}
