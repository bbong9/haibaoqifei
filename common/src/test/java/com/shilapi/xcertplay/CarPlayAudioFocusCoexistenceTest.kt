package com.shilapi.xcertplay

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Looper
import android.view.Surface
import com.shilapi.xcertplay.compat.AudioFocusRequestCompat
import com.shilapi.xcertplay.media.AndroidMediaSink
import com.shilapi.xcertplay.media.CarPlayNowPlaying
import com.shilapi.xcertplay.orchestration.CarPlayController
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.RealObject
import org.robolectric.shadows.ShadowAudioManager
import org.robolectric.util.ReflectionHelpers

/** Verifies CarPlayMediaKeys and AndroidMediaSink share one USAGE_MEDIA focus request without fighting. */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [25, 28, 33],
    manifest = Config.NONE,
    shadows = [
        CarPlayAudioFocusCoexistenceTest.CountingAudioManager::class,
        CarPlayAudioFocusCoexistenceTest.VolumeTrackingAudioTrack::class,
    ],
)
@LooperMode(LooperMode.Mode.PAUSED)
class CarPlayAudioFocusCoexistenceTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
    private val controllers = mutableListOf<CarPlayController>()
    private val sinks = mutableListOf<AndroidMediaSink>()
    private val tracks = mutableListOf<AudioTrack>()

    @Before fun reset() {
        CountingAudioManager.reset()
        VolumeTrackingAudioTrack.volumes.clear()
        AirPlayPersistence.saveDisableMediaKeyAudioFocus(app, false)
        shadowOf(app.getSystemService(AudioManager::class.java))
            .setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
    }

    @After fun cleanup() {
        controllers.forEach(CarPlayMediaKeys::detach)
        sinks.forEach(AndroidMediaSink::close)
        tracks.forEach(AudioTrack::release)
        CarPlayBackgroundSession.clear()
        AirPlayPersistence.saveDisableMediaKeyAudioFocus(app, false)
        shadowOf(Looper.getMainLooper()).idle()
        CountingAudioManager.reset()
        VolumeTrackingAudioTrack.volumes.clear()
    }

    @Test fun mediaKeysAndSinkIssueOnlyOneGainRequestAndForwardMuteDuckGainToActiveMedia() {
        val diagnostics = mutableListOf<String>()
        val controller = mock(CarPlayController::class.java).also(controllers::add)
        `when`(controller.nowPlayingSnapshot()).thenReturn(CarPlayNowPlaying())
        val sink = AndroidMediaSink(
            context = app,
            audioFocusEnabled = true,
            audioFocusAutoYield = true,
            onAudioDiagnostic = diagnostics::add,
            mediaFocusExternallyOwned = !AirPlayPersistence.loadDisableMediaKeyAudioFocus(app),
        ).also(sinks::add)

        CarPlayBackgroundSession.store(
            controller,
            sink,
            800,
            480,
            Any(),
            CarPlaySessionDisplay(800, 480, Surface.ROTATION_0, false, false, 800, 480),
        ) {}
        CarPlayMediaKeys.attach(app, controller)
        CarPlayMediaKeys.onMediaAudioChanged(true)
        shadowOf(Looper.getMainLooper()).idle()

        val mediaTrack = track()
        acquireMediaTrack(sink, mediaTrack)

        assertEquals(
            "Only CarPlayMediaKeys should request USAGE_MEDIA / AUDIOFOCUS_GAIN",
            listOf(AudioManager.AUDIOFOCUS_GAIN),
            CountingAudioManager.requestedGains,
        )

        val focusRequest = ReflectionHelpers.getField<AudioFocusRequestCompat>(CarPlayMediaKeys, "focusRequest")
        val listener = ReflectionHelpers.getField<AudioManager.OnAudioFocusChangeListener>(focusRequest, "listener")

        diagnostics.clear()
        listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)

        assertEquals(listOf(0f, 0.2f, 1f), VolumeTrackingAudioTrack.volumes[mediaTrack])
        assertFalse(diagnostics.any { it.contains("dropped") || it.contains("noRequest=true") })
    }

    @Test fun disableMediaKeyAudioFocusDelegatesMediaGainBackToSink() {
        AirPlayPersistence.saveDisableMediaKeyAudioFocus(app, true)
        val controller = mock(CarPlayController::class.java).also(controllers::add)
        `when`(controller.nowPlayingSnapshot()).thenReturn(CarPlayNowPlaying())
        val sink = AndroidMediaSink(
            context = app,
            audioFocusEnabled = true,
            audioFocusAutoYield = true,
            mediaFocusExternallyOwned = !AirPlayPersistence.loadDisableMediaKeyAudioFocus(app),
        ).also(sinks::add)

        CarPlayMediaKeys.attach(app, controller)
        CarPlayMediaKeys.onMediaAudioChanged(true)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(emptyList<Int>(), CountingAudioManager.requestedGains)

        val mediaTrack = track()
        acquireMediaTrack(sink, mediaTrack)
        assertEquals(listOf(AudioManager.AUDIOFOCUS_GAIN), CountingAudioManager.requestedGains)
    }

    private fun acquireMediaTrack(sink: AndroidMediaSink, track: AudioTrack) {
        val coordinator = ReflectionHelpers.getField<Any>(sink, "audioFocusCoordinator")
        val channelClass = Class.forName("com.shilapi.xcertplay.media.AudioChannel")
        val mediaChannel = channelClass.enumConstants!!.first { (it as Enum<*>).name == "MEDIA" }
        coordinator.javaClass.getDeclaredMethod(
            "acquire",
            AudioTrack::class.java,
            channelClass,
            AudioAttributes::class.java,
        ).apply { isAccessible = true }.invoke(coordinator, track, mediaChannel, attributes)
    }

    private fun track(): AudioTrack = AudioTrack.Builder()
        .setAudioAttributes(attributes)
        .setAudioFormat(
            AudioFormat.Builder()
                .setSampleRate(44100)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                .build(),
        )
        .setTransferMode(AudioTrack.MODE_STREAM)
        .setBufferSizeInBytes(4096)
        .build()
        .also(tracks::add)

    @Implements(AudioManager::class)
    class CountingAudioManager : ShadowAudioManager() {
        @Implementation(minSdk = Build.VERSION_CODES.O)
        override fun requestAudioFocus(focusRequest: android.media.AudioFocusRequest): Int {
            requestedGains += focusRequest.focusGain
            return super.requestAudioFocus(focusRequest)
        }

        @Implementation
        override fun requestAudioFocus(
            listener: AudioManager.OnAudioFocusChangeListener?,
            streamType: Int,
            durationHint: Int,
        ): Int {
            requestedGains += durationHint
            return super.requestAudioFocus(listener, streamType, durationHint)
        }

        companion object {
            val requestedGains = mutableListOf<Int>()
            fun reset() {
                requestedGains.clear()
            }
        }
    }

    @Implements(AudioTrack::class)
    class VolumeTrackingAudioTrack {
        @RealObject private lateinit var track: AudioTrack

        @Implementation fun setStereoVolume(left: Float, right: Float): Int {
            volumes.getOrPut(track) { mutableListOf() }.add(left)
            return AudioTrack.SUCCESS
        }

        companion object {
            val volumes = linkedMapOf<AudioTrack, MutableList<Float>>()
        }
    }
}
