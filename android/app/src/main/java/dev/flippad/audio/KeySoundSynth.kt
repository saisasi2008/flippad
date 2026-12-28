package dev.flippad.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/**
 * Mechanical key switch acoustic profiles synthesized procedurally with zero asset files.
 */
enum class SwitchSoundProfile(val label: String) {
    OFF("Off"),
    CLICKY_BLUE("Clicky Blue"),
    TACTILE_BROWN("Tactile Brown"),
    LINEAR_RED("Linear Red"),
    THOCK_CREAM("Thock Cream"),
}

/**
 * Zero-asset procedural PCM mechanical switch synthesizer.
 * Plays short pre-computed switch bursts on a single dedicated background thread so
 * key taps never block the UI thread or wait on disk I/O.
 */
class KeySoundSynth(
    initialProfile: SwitchSoundProfile = SwitchSoundProfile.TACTILE_BROWN,
) {
    @Volatile
    var profile: SwitchSoundProfile = initialProfile

    private val sampleRate = 24_000
    private val released = AtomicBoolean(false)
    private val playing = AtomicBoolean(false)
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "FlipPad-KeySound").apply { isDaemon = true }
    }

    private val cache: Map<SwitchSoundProfile, ShortArray> by lazy {
        mapOf(
            SwitchSoundProfile.CLICKY_BLUE to synthClickyBlue(),
            SwitchSoundProfile.TACTILE_BROWN to synthTactileBrown(),
            SwitchSoundProfile.LINEAR_RED to synthLinearRed(),
            SwitchSoundProfile.THOCK_CREAM to synthThockCream(),
        )
    }

    fun playKeyPress(overrideProfile: SwitchSoundProfile? = null) {
        if (released.get()) return
        val selected = overrideProfile ?: profile
        if (selected == SwitchSoundProfile.OFF) return
        val pcm = cache[selected] ?: return
        // Drop overlapping clicks instead of queueing a multi-second sleep backlog during rapid typing
        if (!playing.compareAndSet(false, true)) return

        try {
            executor.execute {
                try {
                    if (!released.get()) playBuffer(pcm)
                } finally {
                    playing.set(false)
                }
            }
        } catch (_: RejectedExecutionException) {
            playing.set(false)
        }
    }

    fun release() {
        if (!released.compareAndSet(false, true)) return
        executor.shutdownNow()
    }

    private fun playBuffer(samples: ShortArray) {
        var track: AudioTrack? = null
        try {
            val byteSize = samples.size * 2
            val minBuf = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            ).coerceAtLeast(256)
            track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(maxOf(byteSize, minBuf))
                .build()

            if (track.state != AudioTrack.STATE_INITIALIZED) return
            val written = track.write(samples, 0, samples.size)
            if (written <= 0) return
            track.play()
            val durationMs = (written * 1000L) / sampleRate + 12L
            Thread.sleep(durationMs)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (_: Throwable) {
            // Audio hardware unavailable or muted; never crash input flow.
        } finally {
            try {
                track?.stop()
            } catch (_: Throwable) {
            }
            try {
                track?.release()
            } catch (_: Throwable) {
            }
        }
    }

    private fun synthClickyBlue(): ShortArray {
        val len = (sampleRate * 0.032).toInt()
        val rng = Random(101)
        return ShortArray(len) { i ->
            val t = i.toDouble() / sampleRate
            // Crisp high snap + subtle body click
            val snap = exp(-t * 420.0) * sin(2.0 * PI * 3650.0 * t) * 0.72
            val click = exp(-t * 210.0) * sin(2.0 * PI * 1450.0 * t) * 0.45
            val burst = if (t < 0.004) (rng.nextDouble(-1.0, 1.0) * exp(-t * 700.0) * 0.45) else 0.0
            toPcm16(snap + click + burst)
        }
    }

    private fun synthTactileBrown(): ShortArray {
        val len = (sampleRate * 0.030).toInt()
        val rng = Random(202)
        return ShortArray(len) { i ->
            val t = i.toDouble() / sampleRate
            // Rounded mid bump + soft bottom-out
            val bump = exp(-t * 260.0) * sin(2.0 * PI * 980.0 * t) * 0.62
            val body = exp(-t * 170.0) * sin(2.0 * PI * 390.0 * t) * 0.50
            val grit = exp(-t * 480.0) * rng.nextDouble(-1.0, 1.0) * 0.22
            toPcm16(bump + body + grit)
        }
    }

    private fun synthLinearRed(): ShortArray {
        val len = (sampleRate * 0.026).toInt()
        val rng = Random(303)
        return ShortArray(len) { i ->
            val t = i.toDouble() / sampleRate
            // Soft muted bottom-out thump with minimal high transient
            val thump = exp(-t * 200.0) * sin(2.0 * PI * 270.0 * t) * 0.58
            val air = exp(-t * 360.0) * rng.nextDouble(-1.0, 1.0) * 0.14
            toPcm16(thump + air)
        }
    }

    private fun synthThockCream(): ShortArray {
        val len = (sampleRate * 0.042).toInt()
        val rng = Random(404)
        return ShortArray(len) { i ->
            val t = i.toDouble() / sampleRate
            // Deep resonant PBT/cream housing thock
            val low = exp(-t * 120.0) * sin(2.0 * PI * 185.0 * t) * 0.78
            val mid = exp(-t * 190.0) * sin(2.0 * PI * 470.0 * t) * 0.40
            val tap = exp(-t * 520.0) * rng.nextDouble(-1.0, 1.0) * 0.18
            toPcm16(low + mid + tap)
        }
    }

    private fun toPcm16(sample: Double): Short {
        val clamped = sample.coerceIn(-0.98, 0.98)
        return (clamped * Short.MAX_VALUE).toInt().toShort()
    }
}
