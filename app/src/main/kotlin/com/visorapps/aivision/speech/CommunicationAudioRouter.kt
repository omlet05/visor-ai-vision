package com.visorapps.aivision.speech

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Thread-safe, ref-counted Android 12+ (`API 31+`) communication audio router using
 * [AudioManager.MODE_IN_COMMUNICATION] and [AudioManager.setCommunicationDevice] so live glasses
 * audio can route through Bluetooth HFP/SCO call audio (bypassing Meta `LIVESTREAM` A2DP mute)
 * with automatic fallback to the built-in phone speaker whenever BT SCO is unavailable or refused.
 */
class CommunicationAudioRouter(context: Context) {

    enum class Target {
        BLUETOOTH_HFP_WITH_SPEAKER_FALLBACK,
        PHONE_SPEAKER,
    }

    class RouteLease internal constructor(
        val requestedTarget: Target,
        val actualDevice: AudioDeviceInfo?,
        val routedToBluetooth: Boolean,
        val fellBackToSpeaker: Boolean,
        val deviceLabel: String,
        private val onRelease: (RouteLease) -> Unit,
    ) : AutoCloseable {
        private val released = AtomicBoolean(false)

        fun release() {
            if (released.compareAndSet(false, true)) {
                onRelease(this)
            }
        }

        override fun close() = release()
    }

    private val audioManager: AudioManager? =
        context.applicationContext.getSystemService(AudioManager::class.java)

    private val lock = Any()
    private val activeLeases = LinkedHashSet<RouteLease>()
    private var previousMode: Int = AudioManager.MODE_NORMAL
    private var modeAcquired: Boolean = false

    fun acquire(target: Target): RouteLease = synchronized(lock) {
        val manager = audioManager
        if (manager == null) {
            return RouteLease(
                requestedTarget = target,
                actualDevice = null,
                routedToBluetooth = false,
                fellBackToSpeaker = target == Target.BLUETOOTH_HFP_WITH_SPEAKER_FALLBACK,
                deviceLabel = DEFAULT_SPEAKER_LABEL,
                onRelease = {},
            )
        }

        if (!modeAcquired) {
            previousMode = runCatching { manager.mode }.getOrDefault(AudioManager.MODE_NORMAL)
            runCatching { manager.mode = AudioManager.MODE_IN_COMMUNICATION }
            modeAcquired = true
        }

        val available = runCatching { manager.availableCommunicationDevices }.getOrDefault(emptyList())
        val btDevice = findBluetoothCommDevice(available)
        val speakerDevice = findSpeakerCommDevice(available) ?: findBuiltinSpeaker(manager)

        val actualDevice: AudioDeviceInfo?
        val routedToBluetooth: Boolean
        val fellBackToSpeaker: Boolean

        when (target) {
            Target.BLUETOOTH_HFP_WITH_SPEAKER_FALLBACK -> {
                val btSelected = btDevice != null && runCatching {
                    manager.setCommunicationDevice(btDevice)
                }.getOrDefault(false)

                if (btSelected) {
                    actualDevice = btDevice
                    routedToBluetooth = true
                    fellBackToSpeaker = false
                    Log.i(
                        TAG,
                        "Communication route acquired: Bluetooth HFP=${deviceName(btDevice, DEFAULT_BT_LABEL)} (type=${btDevice.type})",
                    )
                } else {
                    if (speakerDevice != null) {
                        runCatching { manager.setCommunicationDevice(speakerDevice) }
                    }
                    actualDevice = speakerDevice
                    routedToBluetooth = false
                    fellBackToSpeaker = true
                    Log.w(
                        TAG,
                        "Bluetooth HFP/SCO unavailable or refused; falling back to Phone Speaker=${deviceName(speakerDevice, DEFAULT_SPEAKER_LABEL)}",
                    )
                }
            }

            Target.PHONE_SPEAKER -> {
                if (speakerDevice != null) {
                    runCatching { manager.setCommunicationDevice(speakerDevice) }
                }
                actualDevice = speakerDevice
                routedToBluetooth = false
                fellBackToSpeaker = false
                Log.i(
                    TAG,
                    "Communication route acquired: Phone Speaker=${deviceName(speakerDevice, DEFAULT_SPEAKER_LABEL)}",
                )
            }
        }

        val label = deviceName(
            actualDevice,
            if (routedToBluetooth) DEFAULT_BT_LABEL else DEFAULT_SPEAKER_LABEL,
        )
        val lease = RouteLease(
            requestedTarget = target,
            actualDevice = actualDevice,
            routedToBluetooth = routedToBluetooth,
            fellBackToSpeaker = fellBackToSpeaker,
            deviceLabel = label,
            onRelease = ::releaseLease,
        )
        activeLeases.add(lease)
        lease
    }

    /**
     * Idempotently clears the active communication device and restores [AudioManager.MODE_NORMAL]
     * so Android is never left stuck in [AudioManager.MODE_IN_COMMUNICATION].
     */
    fun releaseAll() {
        synchronized(lock) {
            activeLeases.clear()
            restoreAudioModeLocked()
        }
    }

    private fun releaseLease(lease: RouteLease) {
        synchronized(lock) {
            activeLeases.remove(lease)
            if (activeLeases.isEmpty()) {
                restoreAudioModeLocked()
            } else {
                // Re-apply the most recent remaining lease's target device cleanly.
                val remaining = activeLeases.lastOrNull()
                remaining?.actualDevice?.let { dev ->
                    runCatching { audioManager?.setCommunicationDevice(dev) }
                }
            }
        }
    }

    private fun restoreAudioModeLocked() {
        val manager = audioManager
        if (manager != null) {
            runCatching { manager.clearCommunicationDevice() }
            if (modeAcquired) {
                val restoreMode = if (previousMode == AudioManager.MODE_IN_COMMUNICATION) {
                    AudioManager.MODE_NORMAL
                } else {
                    previousMode
                }
                runCatching { manager.mode = restoreMode }
            } else {
                runCatching {
                    if (manager.mode == AudioManager.MODE_IN_COMMUNICATION) {
                        manager.mode = AudioManager.MODE_NORMAL
                    }
                }
            }
        }
        modeAcquired = false
        previousMode = AudioManager.MODE_NORMAL
        Log.i(TAG, "Communication audio route released (restored MODE_NORMAL)")
    }

    private fun findBluetoothCommDevice(devices: List<AudioDeviceInfo>): AudioDeviceInfo? {
        var bleHeadset: AudioDeviceInfo? = null
        for (device in devices) {
            val type = device.type
            if (type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
                return device
            } else if (type == AudioDeviceInfo.TYPE_BLE_HEADSET && bleHeadset == null) {
                bleHeadset = device
            }
        }
        return bleHeadset
    }

    private fun findSpeakerCommDevice(devices: List<AudioDeviceInfo>): AudioDeviceInfo? =
        devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }

    private fun deviceName(device: AudioDeviceInfo?, fallback: String): String =
        device?.productName?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: fallback

    companion object {
        private const val TAG = "CommAudioRouter"
        private const val DEFAULT_BT_LABEL = "Bluetooth HFP"
        private const val DEFAULT_SPEAKER_LABEL = "Phone Speaker"

        fun findBuiltinSpeaker(audioManager: AudioManager?): AudioDeviceInfo? {
            val outputs = runCatching {
                audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            }.getOrNull() ?: return null
            return outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        }
    }
}
