package com.schaltli.android

import android.app.Activity
import android.content.Intent
import android.os.Handler
import android.os.Looper

/**
 * The app afresh, process and all: «Restart» on the device settings' main
 * page, and the test interface's /api/restart. [before] runs first - the
 * MQTT connection closed, so the new process is not met by the old one still
 * connected under the same id, which re-delivered the retained deploy and
 * made the phone call its own install busy (2026-10-14).
 */
fun restartApp(activity: Activity, before: () -> Unit = {}) {
    val intent = activity.packageManager.getLaunchIntentForPackage(activity.packageName) ?: return
    before()
    Handler(Looper.getMainLooper()).postDelayed({
        activity.startActivity(Intent.makeRestartActivityTask(intent.component))
        android.os.Process.killProcess(android.os.Process.myPid())
    }, 500)
}
