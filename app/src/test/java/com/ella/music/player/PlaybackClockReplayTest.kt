package com.ella.music.player

import kotlin.math.abs
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackClockReplayTest {
    private data class Sample(
        val readMs: Long,
        val mediaMs: Long,
        val referenceMs: Long,
        val sinkMs: Long,
        val playing: Boolean,
        val speed: Float
    )

    private fun samples(): List<Sample> {
        val input = requireNotNull(javaClass.getResourceAsStream("/lyrics/playback-clock-sampling.csv"))
        return input.bufferedReader().use { reader ->
            val columns = reader.readLine().split(',').withIndex().associate { it.value to it.index }
            reader.lineSequence().filter { it.isNotBlank() }.map { line ->
                val fields = line.split(',')
                fun field(name: String) = fields[columns.getValue(name)]
                Sample(
                    field("readMs").toLong(),
                    field("exoMs").toLong(),
                    field("exoUpdatedRefMs").toLong(),
                    field("sinkSampledMs").toLong(),
                    field("playing").toBooleanStrict(),
                    field("speed").toFloat()
                )
            }.toList()
        }
    }

    @Test fun recordingIncludesSinkSkewOnBothAdvancingAndRepeatedPositions() {
        val pairs = samples().zipWithNext()
        assertTrue("Missing 12 ms skew on a new position", pairs.any { (previous, current) ->
            current.mediaMs > previous.mediaMs && current.sinkMs - current.referenceMs == 12L
        })
        assertTrue("Missing 17 ms skew on a repeated position", pairs.any { (previous, current) ->
            current.mediaMs == previous.mediaMs && current.sinkMs - current.referenceMs == 17L
        })
    }

    @Test fun replayKeepsDisplayMonotonicAndCloseToReference() {
        val clock = PlaybackClock()
        var anchorPosition = Long.MIN_VALUE
        var anchorTime = 0L
        var last = Long.MIN_VALUE
        for (sample in samples()) {
            if (sample.mediaMs != anchorPosition) {
                anchorPosition = sample.mediaMs
                anchorTime = sample.sinkMs
            }
            clock.update(PlaybackClockSnapshot(1, 0, "song", sample.mediaMs, anchorTime, sample.speed, sample.playing))
            val display = requireNotNull(clock.position(sample.readMs))
            val elapsed = if (sample.playing) sample.readMs - sample.referenceMs else 0L
            val reference = sample.mediaMs + elapsed * sample.speed.toDouble()
            assertTrue("Display moved backwards at $sample", display >= last)
            assertTrue("Display $display diverged from $reference at $sample", abs(display - reference) <= 200)
            last = display
        }
    }
}
