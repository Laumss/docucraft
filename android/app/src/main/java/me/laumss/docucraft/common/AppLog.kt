package me.laumss.docucraft.common

import android.util.Log
import me.laumss.docucraft.BuildConfig

object AppLog {
    fun d(tag: String, msg: String, error: Throwable? = null) {
        if (BuildConfig.DEBUG) Log.d(tag, msg, error)
    }
    fun i(tag: String, msg: String, error: Throwable? = null) {
        if (BuildConfig.DEBUG) Log.i(tag, msg, error)
    }
    fun w(tag: String, msg: String, error: Throwable? = null) {
        Log.w(tag, msg, error)
    }
    fun e(tag: String, msg: String, error: Throwable? = null) {
        Log.e(tag, msg, error)
    }
}
