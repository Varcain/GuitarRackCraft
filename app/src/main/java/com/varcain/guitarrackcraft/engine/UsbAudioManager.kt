/*
 * Copyright (C) 2026 Kamil Lulko <kamil.lulko@gmail.com>
 *
 * This file is part of Guitar RackCraft.
 *
 * Guitar RackCraft is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Guitar RackCraft is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with Guitar RackCraft. If not, see <https://www.gnu.org/licenses/>.
 */

package com.varcain.guitarrackcraft.engine

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConfiguration
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.pow

data class UsbAudioDeviceInfo(
    val deviceId: Int,
    val vendorId: Int,
    val productId: Int,
    val key: String,
    val name: String,
    val hasPermission: Boolean
)

data class OpenedUsbDevice(
    val deviceId: Int,
    val key: String,
    val fd: Int,
    val rawDescriptors: ByteArray
)

/**
 * Manages Android UsbManager enumeration, permissions, persistent interface claims,
 * and ordered release (streaming first, control last) for Direct USB Audio (UAC).
 */
object UsbAudioManager {
    private const val TAG = "UsbAudioManager"
    private const val USB_SUBCLASS_AUDIO_CONTROL = 1
    private const val USB_SUBCLASS_AUDIO_STREAMING = 2

    private val lock = Any()

    private val _usbDevices = MutableStateFlow<List<UsbAudioDeviceInfo>>(emptyList())
    val usbDevices: StateFlow<List<UsbAudioDeviceInfo>> = _usbDevices.asStateFlow()

    private var activeConnection: UsbDeviceConnection? = null
    private var activeDeviceId: Int = -1
    private var activeDeviceKey: String = ""
    private var activeRawDescriptors: ByteArray? = null
    private var claimedControlInterfaces: List<UsbInterface> = emptyList()
    private var claimedStreamingInterfaces: List<UsbInterface> = emptyList()

    private var hotplugReceiver: BroadcastReceiver? = null
    private var hotplugContext: Context? = null
    private var permissionReceiver: BroadcastReceiver? = null
    private var permissionContext: Context? = null
    private var pendingPermissionDeviceId: Int = -1

    private fun permissionAction(context: Context): String =
        "${context.packageName}.USB_AUDIO_PERMISSION"

    private fun deviceKey(device: UsbDevice): String =
        "%04x:%04x".format(device.vendorId, device.productId)

    private fun deviceDisplayName(device: UsbDevice): String {
        val product = device.productName?.trim().orEmpty()
        val mfr = device.manufacturerName?.trim().orEmpty()
        return when {
            product.isNotEmpty() && mfr.isNotEmpty() && !product.startsWith(mfr, ignoreCase = true) ->
                "$mfr $product"
            product.isNotEmpty() -> product
            mfr.isNotEmpty() -> "$mfr USB Audio"
            else -> "USB Audio (${deviceKey(device)})"
        }
    }

    /**
     * Find a configuration on [device] that exposes a full-duplex USB Audio Class
     * interface set (at least one audio iso IN data endpoint with maxPacketSize > 4
     * to exclude feedback-only endpoints, and at least one audio iso OUT endpoint).
     */
    private fun findFullDuplexAudioConfig(device: UsbDevice): UsbConfiguration? {
        for (c in 0 until device.configurationCount) {
            val cfg = device.getConfiguration(c)
            var hasIsoIn = false
            var hasIsoOut = false
            for (i in 0 until cfg.interfaceCount) {
                val iface = cfg.getInterface(i)
                if (iface.interfaceClass != UsbConstants.USB_CLASS_AUDIO) continue
                if (iface.interfaceSubclass != USB_SUBCLASS_AUDIO_STREAMING) continue
                for (e in 0 until iface.endpointCount) {
                    val ep = iface.getEndpoint(e)
                    if (ep.type != UsbConstants.USB_ENDPOINT_XFER_ISOC) continue
                    if (ep.direction == UsbConstants.USB_DIR_IN && ep.maxPacketSize > 4) {
                        hasIsoIn = true
                    } else if (ep.direction == UsbConstants.USB_DIR_OUT) {
                        hasIsoOut = true
                    }
                }
            }
            if (hasIsoIn && hasIsoOut) {
                return cfg
            }
        }
        return null
    }

    fun refreshDevices(context: Context): List<UsbAudioDeviceInfo> {
        val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager
            ?: return emptyList()
        val list = usbManager.deviceList.values
            .filter { findFullDuplexAudioConfig(it) != null }
            .sortedBy { it.deviceId }
            .map { dev ->
                UsbAudioDeviceInfo(
                    deviceId = dev.deviceId,
                    vendorId = dev.vendorId,
                    productId = dev.productId,
                    key = deviceKey(dev),
                    name = deviceDisplayName(dev),
                    hasPermission = usbManager.hasPermission(dev)
                )
            }
        _usbDevices.value = list
        return list
    }

    fun findTargetDevice(context: Context, preferredKey: String): UsbDevice? {
        val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager
            ?: return null
        val audioDevs = usbManager.deviceList.values
            .filter { findFullDuplexAudioConfig(it) != null }
            .sortedBy { it.deviceId }
        if (audioDevs.isEmpty()) return null
        if (preferredKey.isNotEmpty()) {
            audioDevs.firstOrNull { deviceKey(it) == preferredKey }?.let { return it }
        }
        return audioDevs.first()
    }

    fun hasPermission(context: Context, device: UsbDevice): Boolean {
        val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager
            ?: return false
        return usbManager.hasPermission(device)
    }

    fun isActiveDevice(deviceId: Int): Boolean = synchronized(lock) {
        activeConnection != null && activeDeviceId == deviceId
    }

    fun hasActiveDevice(): Boolean = synchronized(lock) {
        activeConnection != null
    }

    /**
     * Request Android USB permission for [device]. Invokes [onResult] once resolved.
     */
    fun requestPermission(
        context: Context,
        device: UsbDevice,
        onResult: (Boolean) -> Unit
    ) {
        val appCtx = context.applicationContext
        val usbManager = appCtx.getSystemService(Context.USB_SERVICE) as? UsbManager
        if (usbManager == null) {
            onResult(false)
            return
        }
        if (usbManager.hasPermission(device)) {
            refreshDevices(appCtx)
            onResult(true)
            return
        }

        synchronized(lock) {
            if (pendingPermissionDeviceId == device.deviceId) {
                Log.d(TAG, "Permission request already pending for deviceId=${device.deviceId}")
                return
            }
            unregisterPermissionReceiverLocked()
            pendingPermissionDeviceId = device.deviceId

            val action = permissionAction(appCtx)
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context, intent: Intent) {
                    if (intent.action != action) return
                    val respDev = extractUsbDevice(intent)
                    if (respDev != null && respDev.deviceId != device.deviceId) return
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    Log.i(TAG, "USB permission result for ${deviceDisplayName(device)}: granted=$granted")
                    synchronized(lock) {
                        pendingPermissionDeviceId = -1
                        unregisterPermissionReceiverLocked()
                    }
                    refreshDevices(appCtx)
                    onResult(granted)
                }
            }
            permissionReceiver = receiver
            permissionContext = appCtx
            ContextCompat.registerReceiver(
                appCtx,
                receiver,
                IntentFilter(action),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )

            val permIntent = Intent(action).setPackage(appCtx.packageName)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val pendingIntent = PendingIntent.getBroadcast(appCtx, 0, permIntent, flags)
            Log.i(TAG, "Requesting USB permission for ${deviceDisplayName(device)} (${deviceKey(device)})")
            usbManager.requestPermission(device, pendingIntent)
        }
    }

    /**
     * Open and claim all Audio Control (subclass 1) and Audio Streaming (subclass 2)
     * interfaces on [device], or reuse existing claims if [device] is already active.
     *
     * Caller MUST keep the returned connection open (via this manager) until
     * AudioEngine.stop() has returned.
     */
    fun openOrReuseDevice(context: Context, device: UsbDevice): OpenedUsbDevice? = synchronized(lock) {
        val connExisting = activeConnection
        val descExisting = activeRawDescriptors
        if (connExisting != null && descExisting != null && activeDeviceId == device.deviceId) {
            Log.i(TAG, "Reusing active USB connection fd=${connExisting.fileDescriptor} for ${deviceDisplayName(device)}")
            return OpenedUsbDevice(device.deviceId, activeDeviceKey, connExisting.fileDescriptor, descExisting)
        }

        // Switching to a different USB device: release previous connection first.
        if (connExisting != null) {
            closeActiveDeviceLocked()
        }

        val usbManager = context.applicationContext.getSystemService(Context.USB_SERVICE) as? UsbManager
            ?: return null
        if (!usbManager.hasPermission(device)) {
            Log.w(TAG, "openOrReuseDevice: missing USB permission for ${deviceDisplayName(device)}")
            return null
        }

        val audioConfig = findFullDuplexAudioConfig(device)
        if (audioConfig == null) {
            Log.w(TAG, "openOrReuseDevice: device ${deviceDisplayName(device)} is not full-duplex UAC")
            return null
        }

        val conn = usbManager.openDevice(device)
        if (conn == null) {
            Log.e(TAG, "openOrReuseDevice: UsbManager.openDevice returned null")
            return null
        }
        val rawDesc = conn.rawDescriptors
        if (rawDesc == null || rawDesc.isEmpty()) {
            Log.e(TAG, "openOrReuseDevice: empty rawDescriptors")
            conn.close()
            return null
        }

        // Deduplicate interfaces by interface ID within the audio configuration,
        // claiming only Audio Control (1) and Audio Streaming (2).
        val uniqueById = LinkedHashMap<Int, UsbInterface>()
        for (i in 0 until audioConfig.interfaceCount) {
            val iface = audioConfig.getInterface(i)
            if (iface.interfaceClass != UsbConstants.USB_CLASS_AUDIO) continue
            if (iface.interfaceSubclass != USB_SUBCLASS_AUDIO_CONTROL &&
                iface.interfaceSubclass != USB_SUBCLASS_AUDIO_STREAMING) continue
            uniqueById.putIfAbsent(iface.id, iface)
        }

        val controlIfaces = mutableListOf<UsbInterface>()
        val streamingIfaces = mutableListOf<UsbInterface>()
        var allClaimed = true
        for (iface in uniqueById.values) {
            if (!conn.claimInterface(iface, true)) {
                Log.e(TAG, "Failed to claim USB interface id=${iface.id} subclass=${iface.interfaceSubclass}")
                allClaimed = false
                break
            }
            if (iface.interfaceSubclass == USB_SUBCLASS_AUDIO_CONTROL) {
                controlIfaces.add(iface)
            } else {
                streamingIfaces.add(iface)
            }
        }

        if (!allClaimed || streamingIfaces.isEmpty()) {
            // Release streaming first, control last before closing.
            streamingIfaces.forEach { runCatching { conn.releaseInterface(it) } }
            controlIfaces.forEach { runCatching { conn.releaseInterface(it) } }
            conn.close()
            return null
        }

        activeConnection = conn
        activeDeviceId = device.deviceId
        activeDeviceKey = deviceKey(device)
        activeRawDescriptors = rawDesc
        claimedStreamingInterfaces = streamingIfaces
        claimedControlInterfaces = controlIfaces

        Log.i(TAG, "Opened USB device ${deviceDisplayName(device)} fd=${conn.fileDescriptor} " +
            "(AC=${controlIfaces.map { it.id }}, AS=${streamingIfaces.map { it.id }}, descLen=${rawDesc.size})")
        return OpenedUsbDevice(device.deviceId, activeDeviceKey, conn.fileDescriptor, rawDesc)
    }

    /**
     * Release all claimed interfaces (Audio Streaming FIRST, Audio Control LAST so AOSP's
     * built-in USBDEVFS_CONNECT lets snd-usb-audio cleanly re-probe all PCM streams) and close fd.
     *
     * MUST only be called after AudioEngine.stop() has returned.
     */
    fun closeActiveDevice() = synchronized(lock) {
        closeActiveDeviceLocked()
    }

    private fun closeActiveDeviceLocked() {
        val conn = activeConnection ?: return
        Log.i(TAG, "Closing active USB device id=$activeDeviceId fd=${conn.fileDescriptor} " +
            "(releasing AS=${claimedStreamingInterfaces.map { it.id }} then AC=${claimedControlInterfaces.map { it.id }})")
        claimedStreamingInterfaces.forEach { iface ->
            runCatching { conn.releaseInterface(iface) }
                .onFailure { Log.w(TAG, "releaseInterface(AS ${iface.id}) failed: ${it.message}") }
        }
        claimedControlInterfaces.forEach { iface ->
            runCatching { conn.releaseInterface(iface) }
                .onFailure { Log.w(TAG, "releaseInterface(AC ${iface.id}) failed: ${it.message}") }
        }
        runCatching { conn.close() }
        activeConnection = null
        activeDeviceId = -1
        activeDeviceKey = ""
        activeRawDescriptors = null
        claimedStreamingInterfaces = emptyList()
        claimedControlInterfaces = emptyList()
    }

    fun registerHotplugReceiver(
        context: Context,
        onAttached: (UsbDevice) -> Unit,
        onActiveDetached: () -> Unit
    ) {
        val appCtx = context.applicationContext
        synchronized(lock) {
            unregisterHotplugReceiverLocked()
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context, intent: Intent) {
                    val dev = extractUsbDevice(intent)
                    when (intent.action) {
                        UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                            refreshDevices(appCtx)
                            if (dev != null && findFullDuplexAudioConfig(dev) != null) {
                                Log.i(TAG, "USB audio device attached: ${deviceDisplayName(dev)}")
                                onAttached(dev)
                            }
                        }
                        UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                            val wasActive = dev != null && isActiveDevice(dev.deviceId)
                            refreshDevices(appCtx)
                            if (wasActive) {
                                Log.w(TAG, "Active USB audio device detached: ${dev?.let { deviceDisplayName(it) }}")
                                onActiveDetached()
                            }
                        }
                    }
                }
            }
            val filter = IntentFilter().apply {
                addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            }
            hotplugReceiver = receiver
            hotplugContext = appCtx
            ContextCompat.registerReceiver(appCtx, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        }
        refreshDevices(appCtx)
    }

    fun unregisterHotplugReceiver() = synchronized(lock) {
        unregisterHotplugReceiverLocked()
        unregisterPermissionReceiverLocked()
        pendingPermissionDeviceId = -1
    }

    private fun unregisterHotplugReceiverLocked() {
        val r = hotplugReceiver ?: return
        val ctx = hotplugContext
        hotplugReceiver = null
        hotplugContext = null
        if (ctx != null) {
            runCatching { ctx.unregisterReceiver(r) }
        }
    }

    private fun unregisterPermissionReceiverLocked() {
        val r = permissionReceiver ?: return
        val ctx = permissionContext
        permissionReceiver = null
        permissionContext = null
        if (ctx != null) {
            runCatching { ctx.unregisterReceiver(r) }
        }
    }

    @Suppress("DEPRECATION")
    private fun extractUsbDevice(intent: Intent): UsbDevice? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        } else {
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
        }
    }

    /**
     * Map Android's STREAM_MUSIC media volume (0..max + mute) to a perceptual linear gain (0..1)
     * so hardware volume buttons control Direct USB Audio output naturally.
     */
    fun computeSystemMediaGain(context: Context): Float {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return 1.0f
        if (am.isStreamMute(AudioManager.STREAM_MUSIC)) return 0.0f
        val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        if (maxVol <= 0) return 1.0f
        val minVol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            am.getStreamMinVolume(AudioManager.STREAM_MUSIC)
        } else {
            0
        }
        val vol = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        if (vol <= minVol) return 0.0f
        if (vol >= maxVol) return 1.0f

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val gainFromDb = runCatching {
                val db = am.getStreamVolumeDb(
                    AudioManager.STREAM_MUSIC, vol, AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                )
                val maxDb = am.getStreamVolumeDb(
                    AudioManager.STREAM_MUSIC, maxVol, AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                )
                if (db.isFinite() && maxDb.isFinite() && db < maxDb) {
                    10.0.pow((db - maxDb) / 20.0).toFloat().coerceIn(0f, 1f)
                } else {
                    null
                }
            }.getOrNull()
            if (gainFromDb != null) return gainFromDb
        }

        val norm = (vol - minVol).toDouble() / (maxVol - minVol).toDouble()
        return 10.0.pow(((norm - 1.0) * 45.0) / 20.0).toFloat().coerceIn(0f, 1f)
    }

    fun syncSystemMediaVolume(context: Context) {
        AudioEngine.setUsbOutputGain(computeSystemMediaGain(context))
    }
}
