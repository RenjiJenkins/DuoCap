package app.duocap.capture

import android.media.AudioDeviceInfo
import android.media.AudioManager

/** Finds a USB audio input such as the DJI Mic Mini receiver plugged into the USB-C port. */
object UsbMics {
    private val USB_TYPES = setOf(AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET)

    fun find(am: AudioManager): AudioDeviceInfo? =
        am.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type in USB_TYPES }

    fun name(d: AudioDeviceInfo?): String =
        d?.productName?.toString()?.takeIf { it.isNotBlank() } ?: "USB receiver"
}
