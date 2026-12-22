package com.smartcam.assistant

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.util.Log
import android.util.Range
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.core.Camera

/** The Pro settings the user has chosen. */
class ProState {
    var awbMode: Int = CameraMetadata.CONTROL_AWB_MODE_AUTO
    var manualExposure = false
    var iso = 100
    var exposureNs = 16_000_000L          // about 1/60 s
    var manualFocus = false
    var focusDiopters = 0f                // 0 = far away, bigger = closer
    var aeLock = false
}

/**
 * Talks to the phone's camera for Pro settings. It first asks the phone what it supports,
 * so we never offer a control the phone can't do.
 */
class ProControls(camera: Camera) {

    private val control = Camera2CameraControl.from(camera.cameraControl)
    private val info = Camera2CameraInfo.from(camera.cameraInfo)

    val awbModes: Set<Int> =
        info.getCameraCharacteristic(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES)?.toSet() ?: emptySet()
    private val afModes: Set<Int> =
        info.getCameraCharacteristic(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)?.toSet() ?: emptySet()
    private val capabilities: Set<Int> =
        info.getCameraCharacteristic(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.toSet() ?: emptySet()

    val isoRange: Range<Int>? = info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
    val exposureRange: Range<Long>? = info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
    val minFocusDistance: Float = info.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
    private val aeLockAvailable: Boolean = info.getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE) == true

    val manualExposureSupported: Boolean =
        capabilities.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) &&
            isoRange != null && exposureRange != null
    val manualFocusSupported: Boolean =
        minFocusDistance > 0f && afModes.contains(CameraMetadata.CONTROL_AF_MODE_OFF)
    val aeLockSupported: Boolean = aeLockAvailable

    /** Sends the chosen settings to the camera. Settings that were switched off are removed. */
    fun apply(state: ProState) {
        try {
            control.clearCaptureRequestOptions()
            val b = CaptureRequestOptions.Builder()
            var any = false
            if (state.awbMode != CameraMetadata.CONTROL_AWB_MODE_AUTO && awbModes.contains(state.awbMode)) {
                b.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, state.awbMode)
                any = true
            }
            if (state.manualExposure && manualExposureSupported) {
                b.setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
                b.setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, state.iso)
                b.setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, state.exposureNs)
                any = true
            } else if (state.aeLock && aeLockSupported) {
                b.setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, true)
                any = true
            }
            if (state.manualFocus && manualFocusSupported) {
                b.setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
                b.setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, state.focusDiopters)
                any = true
            }
            if (any) control.setCaptureRequestOptions(b.build())
        } catch (e: Exception) {
            Log.e("SmartCam", "Pro settings failed", e)
        }
    }

    /** Puts everything back to the phone's automatic behaviour. */
    fun reset() {
        try {
            control.clearCaptureRequestOptions()
        } catch (e: Exception) {
            Log.e("SmartCam", "Pro reset failed", e)
        }
    }
}
