package com.example.expenses.sms

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat

/**
 * Explain first, then ask. Google Play expects the app to say plainly why it reads SMS before
 * the system prompt appears, and people say yes far more often when they know.
 */
class SmsPermission(private val activity: ComponentActivity, private val onResult: (Boolean) -> Unit) {

    private val launcher = activity.registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted -> onResult(granted.values.all { it }) }

    fun request(includeInboxImport: Boolean) {
        val wanted = buildList {
            add(Manifest.permission.RECEIVE_SMS)
            if (includeInboxImport) add(Manifest.permission.READ_SMS)
        }
        if (wanted.all { ContextCompat.checkSelfPermission(activity, it) == PackageManager.PERMISSION_GRANTED }) {
            onResult(true)
            return
        }
        AlertDialog.Builder(activity)
            .setTitle("Track spending from your SMS")
            .setMessage(
                "The app reads payment messages from your mobile money and bank (such as M-PESA " +
                    "or MTN MoMo) to record your spending. Messages are read on this phone only " +
                    "and never uploaded. Other messages are ignored."
            )
            .setPositiveButton("Continue") { _, _ -> launcher.launch(wanted.toTypedArray()) }
            .setNegativeButton("Not now") { _, _ -> onResult(false) }
            .show()
    }
}
