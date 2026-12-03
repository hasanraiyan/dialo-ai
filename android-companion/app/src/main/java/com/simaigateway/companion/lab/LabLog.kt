package com.simaigateway.companion.lab

import android.util.Log

/** Tiny shared log for the Audio Lab; the activity registers a sink to show lines on screen. */
object LabLog {
    @Volatile var sink: ((String) -> Unit)? = null

    fun add(msg: String) {
        Log.i("AudioLab", msg)
        sink?.invoke(msg)
    }
}
