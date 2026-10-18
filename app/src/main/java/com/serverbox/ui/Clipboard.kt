package com.serverbox.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.widget.Toast

/** Copies the public tunnel address and confirms with a toast on older Android versions. */
fun copyTunnelAddress(context: Context, address: String, message: String = "Dirección copiada") {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText("playit.gg", address))
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }
}
