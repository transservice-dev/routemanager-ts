package ru.transservice.routemanager.utils

import android.content.Context
import android.util.Log

object Probe {
    const val TAG = "Probe"

    fun run(ctx: Context?) {
        Log.d(TAG,"Вызов utils.Probe")
        ctx?.toastLong("Вызов utils.Probe")
    }
}