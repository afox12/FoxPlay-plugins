package dev.jdtech.mpv

import android.content.Context
import android.view.Surface
import androidx.annotation.Keep
import java.util.concurrent.CopyOnWriteArrayList

@Keep
class MPVLib private constructor(private var nativeInstance: Long) {

    private val observers = CopyOnWriteArrayList<EventObserver>()
    private val logObservers = CopyOnWriteArrayList<LogObserver>()

    private fun checkCreated() {
        check(nativeInstance != 0L) { "MPVLib instance is not created or already destroyed" }
    }

    private external fun nativeCreate(thiz: MPVLib, context: Context): Long
    private external fun nativeInit(instance: Long)
    private external fun nativeDestroy(instance: Long)
    private external fun nativeAttachSurface(instance: Long, surface: Surface)
    private external fun nativeDetachSurface(instance: Long)
    private external fun nativeCommand(instance: Long, cmd: Array<String>)
    private external fun nativeRequestLogMessages(instance: Long, level: String): Int
    private external fun nativeSetOptionString(instance: Long, name: String, value: String): Int
    private external fun nativeGetPropertyInt(instance: Long, property: String): Int?
    private external fun nativeSetPropertyInt(instance: Long, property: String, value: Int)
    private external fun nativeGetPropertyDouble(instance: Long, property: String): Double?
    private external fun nativeSetPropertyDouble(instance: Long, property: String, value: Double)
    private external fun nativeGetPropertyBoolean(instance: Long, property: String): Boolean?
    private external fun nativeSetPropertyBoolean(instance: Long, property: String, value: Boolean)
    private external fun nativeGetPropertyString(instance: Long, property: String): String?
    private external fun nativeSetPropertyString(instance: Long, property: String, value: String)
    private external fun nativeObserveProperty(instance: Long, property: String, format: Int)

    fun init() {
        checkCreated()
        nativeInit(nativeInstance)
    }

    fun destroy() {
        if (nativeInstance == 0L) return
        val handle = nativeInstance
        nativeInstance = 0L
        observers.clear()
        logObservers.clear()
        nativeDestroy(handle)
    }

    fun attachSurface(surface: Surface) {
        if (nativeInstance == 0L) return
        nativeAttachSurface(nativeInstance, surface)
    }

    fun detachSurface() {
        if (nativeInstance == 0L) return
        nativeDetachSurface(nativeInstance)
    }

    fun command(cmd: Array<String>) {
        if (nativeInstance == 0L) return
        nativeCommand(nativeInstance, cmd)
    }

    fun requestLogMessages(level: String): Int {
        if (nativeInstance == 0L) return -1
        return nativeRequestLogMessages(nativeInstance, level)
    }

    fun setOptionString(name: String, value: String): Int {
        if (nativeInstance == 0L) return -1
        return nativeSetOptionString(nativeInstance, name, value)
    }

    fun getPropertyInt(property: String): Int? {
        if (nativeInstance == 0L) return null
        return nativeGetPropertyInt(nativeInstance, property)
    }

    fun setPropertyInt(property: String, value: Int) {
        if (nativeInstance == 0L) return
        nativeSetPropertyInt(nativeInstance, property, value)
    }

    fun getPropertyDouble(property: String): Double? {
        if (nativeInstance == 0L) return null
        return nativeGetPropertyDouble(nativeInstance, property)
    }

    fun setPropertyDouble(property: String, value: Double) {
        if (nativeInstance == 0L) return
        nativeSetPropertyDouble(nativeInstance, property, value)
    }

    fun getPropertyBoolean(property: String): Boolean? {
        if (nativeInstance == 0L) return null
        return nativeGetPropertyBoolean(nativeInstance, property)
    }

    fun setPropertyBoolean(property: String, value: Boolean) {
        if (nativeInstance == 0L) return
        nativeSetPropertyBoolean(nativeInstance, property, value)
    }

    fun getPropertyString(property: String): String? {
        if (nativeInstance == 0L) return null
        return nativeGetPropertyString(nativeInstance, property)
    }

    fun setPropertyString(property: String, value: String) {
        if (nativeInstance == 0L) return
        nativeSetPropertyString(nativeInstance, property, value)
    }

    fun observeProperty(property: String, format: Int) {
        if (nativeInstance == 0L) return
        nativeObserveProperty(nativeInstance, property, format)
    }

    fun addObserver(observer: EventObserver) {
        observers.add(observer)
    }

    fun removeObserver(observer: EventObserver) {
        observers.remove(observer)
    }

    fun event(eventId: Int) {
        for (obs in observers) obs.event(eventId)
    }

    fun eventEndFile(reason: Int, error: Int) {
        for (obs in observers) obs.eventEndFile(reason, error)
    }

    fun eventProperty(property: String) {
        for (obs in observers) obs.eventProperty(property)
    }

    fun eventProperty(property: String, value: Long) {
        for (obs in observers) obs.eventProperty(property, value)
    }

    fun eventProperty(property: String, value: Double) {
        for (obs in observers) obs.eventProperty(property, value)
    }

    fun eventProperty(property: String, value: Boolean) {
        for (obs in observers) obs.eventProperty(property, value)
    }

    fun eventProperty(property: String, value: String) {
        for (obs in observers) obs.eventProperty(property, value)
    }

    fun addLogObserver(observer: LogObserver) {
        logObservers.add(observer)
    }

    fun removeLogObserver(observer: LogObserver) {
        logObservers.remove(observer)
    }

    fun logMessage(prefix: String, level: Int, text: String) {
        for (obs in logObservers) obs.logMessage(prefix, level, text)
    }

    @Keep
    interface EventObserver {
        fun event(eventId: Int) {}
        fun eventEndFile(reason: Int, error: Int) {}
        fun eventProperty(property: String) {}
        fun eventProperty(property: String, value: Long) {}
        fun eventProperty(property: String, value: Double) {}
        fun eventProperty(property: String, value: Boolean) {}
        fun eventProperty(property: String, value: String) {}
    }

    @Keep
    interface LogObserver {
        fun logMessage(prefix: String, level: Int, text: String) {}
    }

    object MpvFormat {
        const val MPV_FORMAT_NONE = 0
        const val MPV_FORMAT_STRING = 1
        const val MPV_FORMAT_OSD_STRING = 2
        const val MPV_FORMAT_FLAG = 3
        const val MPV_FORMAT_INT64 = 4
        const val MPV_FORMAT_DOUBLE = 5
        const val MPV_FORMAT_NODE = 6
        const val MPV_FORMAT_NODE_ARRAY = 7
        const val MPV_FORMAT_NODE_MAP = 8
        const val MPV_FORMAT_BYTE_ARRAY = 9
    }

    object MpvEvent {
        const val MPV_EVENT_NONE = 0
        const val MPV_EVENT_SHUTDOWN = 1
        const val MPV_EVENT_LOG_MESSAGE = 2
        const val MPV_EVENT_GET_PROPERTY_REPLY = 3
        const val MPV_EVENT_SET_PROPERTY_REPLY = 4
        const val MPV_EVENT_COMMAND_REPLY = 5
        const val MPV_EVENT_START_FILE = 6
        const val MPV_EVENT_END_FILE = 7
        const val MPV_EVENT_FILE_LOADED = 8
        const val MPV_EVENT_IDLE = 11
        const val MPV_EVENT_TICK = 14
        const val MPV_EVENT_CLIENT_MESSAGE = 16
        const val MPV_EVENT_VIDEO_RECONFIG = 17
        const val MPV_EVENT_AUDIO_RECONFIG = 18
        const val MPV_EVENT_SEEK = 20
        const val MPV_EVENT_PLAYBACK_RESTART = 21
        const val MPV_EVENT_PROPERTY_CHANGE = 22
        const val MPV_EVENT_QUEUE_OVERFLOW = 24
        const val MPV_EVENT_HOOK = 25
    }

    object MpvEndFileReason {
        const val MPV_END_FILE_REASON_EOF = 0
        const val MPV_END_FILE_REASON_STOP = 2
        const val MPV_END_FILE_REASON_QUIT = 3
        const val MPV_END_FILE_REASON_ERROR = 4
        const val MPV_END_FILE_REASON_REDIRECT = 5
    }

    companion object {
        @Volatile
        private var librariesLoaded = false

        @JvmStatic
        fun ensureLoaded(): Boolean {
            if (librariesLoaded) return true
            synchronized(this) {
                if (librariesLoaded) return true
                // Load MPV's isolated NDK r29 C++ runtime and FFmpeg/libmpv SONAME group in topological order
                System.loadLibrary("mpvcxx_shr")
                System.loadLibrary("mvutil")
                System.loadLibrary("mwresample")
                System.loadLibrary("mwscale")
                System.loadLibrary("mvcodec")
                System.loadLibrary("mvformat")
                System.loadLibrary("mvfilter")
                System.loadLibrary("mvdevice")
                System.loadLibrary("mpv")
                System.loadLibrary("mpvjni")
                librariesLoaded = true
                return true
            }
        }

        @JvmStatic
        fun create(context: Context): MPVLib {
            ensureLoaded()
            val instance = MPVLib(0L)
            val handle = instance.nativeCreate(instance, context.applicationContext)
            check(handle != 0L) { "Failed to create native mpv handle" }
            instance.nativeInstance = handle
            return instance
        }
    }
}
