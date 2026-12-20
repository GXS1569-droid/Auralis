package com.auralis.music.data.library

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings

object AudioPermission {
    fun requiredPermission(sdkInt: Int = Build.VERSION.SDK_INT): String =
        AudioMetadataMapper.resolveAudioPermission(sdkInt)

    fun isGranted(context: Context): Boolean =
        context.checkSelfPermission(requiredPermission()) == PackageManager.PERMISSION_GRANTED

    fun shouldShowRationale(context: Context): Boolean {
        val activity = context.findActivity() ?: return false
        return activity.shouldShowRequestPermissionRationale(requiredPermission())
    }

    fun shouldRequestNotificationPermission(context: Context): Boolean {
        if (!AudioMetadataMapper.requiresNotificationPermission(Build.VERSION.SDK_INT)) {
            return false
        }
        return context.checkSelfPermission(AudioPermissionNames.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
    }

    fun openAppSettings(context: Context): Boolean {
        return try {
            val intent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.packageName, null)
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    private tailrec fun Context.findActivity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }
}
