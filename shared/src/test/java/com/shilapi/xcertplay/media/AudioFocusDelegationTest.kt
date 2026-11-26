package com.shilapi.xcertplay.media

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadows.ShadowAudioManager

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [25, 28, 33],
    manifest = Config.NONE,
    shadows = [
        AudioFocusDelegationTest.CountingAudioManager::class,
        AudioFocusDelegationTest.VolumeTrackingAudioTrack::class,
    ],
)
class AudioFocusDelegationTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val manager get() = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val mediaAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
    private val phoneAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).build()
    private val assistantAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).build()
    private val tracks = mutableListOf<AudioTrack>()
    private val coordinators = mutableListOf<AudioFocusCoordinator>()

    @Before fun reset() {
        CountingAudioManager.reset()
        VolumeTrackingAudioTrack.volumes.clear()
        shadowOf(manager).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
    }

    @After fun cleanup() {
        coordinators.forEach(AudioFocusCoordinator::close)
        tracks.forEach(AudioTrack::release)
        CountingAudioManager.reset()
        VolumeTrackingAudioTrack.volumes.clear()
    }

    @Test fun externallyOwnedMediaSkipsDuplicateGainRequestAndHonorsForwardedCallbacks() {
        val diagnostics = mutableListOf<String>()
        val coordinator = AudioFocusCoordinator(
            context = context,
            enabled = true,
            muteMediaOnTransientLoss = true,
            report = diagnostics::add,
            mediaFocusExternallyOwned = true,
        ).also(coordinators::add)
        val first = track()
        val second = track()

        coordinator.acquire(first, AudioChannel.MEDIA, mediaAttributes)
        coordinator.acquire(second, AudioChannel.MEDIA, mediaAttributes)

        assertTrue("Expected no duplicate AudioManager focus requests for MEDIA", CountingAudioManager.requestedGains.isEmpty())
        assertTrue(diagnostics.any { it.contains("Audio: focus delegated channel=MEDIA") })
        assertFalse(diagnostics.any { it.contains("Audio: focus requested") })

        coordinator.onExternalFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertEquals(listOf(0f), volumes(first))
        assertEquals(listOf(0f), volumes(second))
        assertTrue(diagnostics.last().contains("Audio: focus change=-2 activeTracks=2"))
        assertFalse(diagnostics.any { it.contains("noRequest=true") })

        coordinator.onExternalFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        assertEquals(listOf(0f, 0.2f), volumes(first))
        assertEquals(listOf(0f, 0.2f), volumes(second))

        coordinator.onExternalFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(listOf(0f, 0.2f, 1f), volumes(first))
        assertEquals(listOf(0f, 0.2f, 1f), volumes(second))
    }

    @Test fun externallyOwnedMediaStillRespectsEmptyActiveGuardAndOptionOff() {
        val diagnostics = mutableListOf<String>()
        val coordinator = AudioFocusCoordinator(
            context = context,
            enabled = true,
            muteMediaOnTransientLoss = true,
            report = diagnostics::add,
            mediaFocusExternallyOwned = true,
        ).also(coordinators::add)

        coordinator.onExternalFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertTrue(diagnostics.last().contains("dropped stale=false noRequest=true activeTracks=0"))

        val media = track()
        coordinator.acquire(media, AudioChannel.MEDIA, mediaAttributes)
        assertTrue("Dropped callback while idle must not mute a later media track", volumes(media).isEmpty())

        val noAutoYield = AudioFocusCoordinator(
            context = context,
            enabled = true,
            muteMediaOnTransientLoss = false,
            mediaFocusExternallyOwned = true,
        ).also(coordinators::add)
        val mediaNoYield = track()
        noAutoYield.acquire(mediaNoYield, AudioChannel.MEDIA, mediaAttributes)
        noAutoYield.onExternalFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertTrue(volumes(mediaNoYield).isEmpty())

        val focusDisabled = AudioFocusCoordinator(
            context = context,
            enabled = false,
            muteMediaOnTransientLoss = true,
            mediaFocusExternallyOwned = true,
        ).also(coordinators::add)
        val mediaDisabled = track()
        focusDisabled.acquire(mediaDisabled, AudioChannel.MEDIA, mediaAttributes)
        focusDisabled.onExternalFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertTrue(volumes(mediaDisabled).isEmpty())
        assertTrue(CountingAudioManager.requestedGains.isEmpty())
    }

    @Test fun externallyOwnedMediaStillRequestsAndAbandonsPhoneAndAssistantWithoutReissuingMedia() {
        val diagnostics = mutableListOf<String>()
        val coordinator = AudioFocusCoordinator(
            context = context,
            enabled = true,
            muteMediaOnTransientLoss = true,
            report = diagnostics::add,
            mediaFocusExternallyOwned = true,
        ).also(coordinators::add)
        val media = track()
        val phone = track()
        val assistant = track()

        coordinator.acquire(media, AudioChannel.MEDIA, mediaAttributes)
        assertTrue(CountingAudioManager.requestedGains.isEmpty())

        coordinator.acquire(phone, AudioChannel.PHONE, phoneAttributes)
        assertEquals(listOf(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT), CountingAudioManager.requestedGains)
        val stalePhoneListener = coordinator.listener

        coordinator.onExternalFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertEquals(listOf(0f), volumes(media))
        assertTrue(volumes(phone).isEmpty())

        coordinator.release(phone)
        assertEquals(1, CountingAudioManager.abandonCount)
        assertEquals(
            "Releasing PHONE while MEDIA remains must not request duplicate MEDIA focus",
            listOf(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT),
            CountingAudioManager.requestedGains,
        )
        assertTrue(diagnostics.any { it.contains("Audio: focus released channel=CALL activeTracks=1 externalMedia=true") })

        stalePhoneListener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertTrue(diagnostics.last().contains("dropped stale=true"))
        assertEquals(listOf(0f), volumes(media))

        coordinator.onExternalFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(listOf(0f, 1f), volumes(media))

        coordinator.acquire(assistant, AudioChannel.ASSISTANT, assistantAttributes)
        assertEquals(
            listOf(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK),
            CountingAudioManager.requestedGains,
        )
        coordinator.release(assistant)
        assertEquals(2, CountingAudioManager.abandonCount)
        assertEquals(
            listOf(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK),
            CountingAudioManager.requestedGains,
        )
    }

    @Test fun phoneFirstThenMediaThenPhoneReleaseAbandonsTransientWithoutRequestingMedia() {
        val coordinator = AudioFocusCoordinator(
            context = context,
            enabled = true,
            muteMediaOnTransientLoss = true,
            mediaFocusExternallyOwned = true,
        ).also(coordinators::add)
        val phone = track()
        val media = track()

        coordinator.acquire(phone, AudioChannel.PHONE, phoneAttributes)
        assertEquals(listOf(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT), CountingAudioManager.requestedGains)

        coordinator.acquire(media, AudioChannel.MEDIA, mediaAttributes)
        assertEquals(listOf(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT), CountingAudioManager.requestedGains)
        assertEquals(0, CountingAudioManager.abandonCount)

        coordinator.release(phone)
        assertEquals(1, CountingAudioManager.abandonCount)
        assertEquals(listOf(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT), CountingAudioManager.requestedGains)

        coordinator.onExternalFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertEquals(listOf(0f), volumes(media))
        coordinator.onExternalFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(listOf(0f, 1f), volumes(media))
    }

    @Test fun disabledMediaKeyFocusModeStillRequestsAndAbandonsMediaFocusItself() {
        val coordinator = AudioFocusCoordinator(
            context = context,
            enabled = true,
            muteMediaOnTransientLoss = true,
            mediaFocusExternallyOwned = false,
        ).also(coordinators::add)
        val media = track()

        coordinator.acquire(media, AudioChannel.MEDIA, mediaAttributes)
        assertEquals(listOf(AudioManager.AUDIOFOCUS_GAIN), CountingAudioManager.requestedGains)

        coordinator.release(media)
        assertEquals(1, CountingAudioManager.abandonCount)
    }

    private fun track(): AudioTrack = AudioTrack.Builder()
        .setAudioAttributes(mediaAttributes)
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

    private fun volumes(track: AudioTrack): List<Float> = VolumeTrackingAudioTrack.volumes[track].orEmpty()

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

        @Implementation(minSdk = Build.VERSION_CODES.O)
        override fun abandonAudioFocusRequest(focusRequest: android.media.AudioFocusRequest): Int {
            abandonCount += 1
            return super.abandonAudioFocusRequest(focusRequest)
        }

        @Implementation
        override fun abandonAudioFocus(listener: AudioManager.OnAudioFocusChangeListener?): Int {
            abandonCount += 1
            return super.abandonAudioFocus(listener)
        }

        companion object {
            val requestedGains = mutableListOf<Int>()
            var abandonCount = 0

            fun reset() {
                requestedGains.clear()
                abandonCount = 0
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
