package dev.ferride.host

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import dev.ferrastack.local.LocalChat as Wire
import dev.ferride.BuildConfig
import dev.ferride.workbench.LocalAssistant
import dev.ferride.workbench.ModelConnection

/** The only IPC endpoint used by Local Chat. Never send code to an unverified app or localhost port. */
internal class LomioConnection(private val context: Context, private val chat: LocalAssistant) :
    ModelConnection, ServiceConnection {
    private val name = Wire.packageOf("lomio", BuildConfig.DEBUG)
    private var remote: Messenger? = null
    private var bound = false
    private var serial = 0
    private var uid = -1
    private val handler = Handler(Looper.getMainLooper())
    private val timeout = Runnable { close("Lomio did not respond. Check the app and reconnect.") }
    private val reply = Messenger(Handler(Looper.getMainLooper()) { response ->
        if (bound && uid >= 0 && response.sendingUid == uid && response.arg1 == serial && response.arg2 == Wire.VERSION) {
            handler.removeCallbacks(timeout)
            if (response.what == Wire.PARTIAL) handler.postDelayed(timeout, 120_000L)
            chat.accept(response.what, response.data)
        }
        true
    })

    fun connect() {
        if (bound) return
        chat.connection = this
        if (!Wire.trusted(context, "lomio", BuildConfig.DEBUG)) {
            chat.disconnected(if (BuildConfig.DEBUG) "Install Lomio debug signed with the same debug key."
                else "Install a signed copy of Lomio to use Local Chat.")
            return
        }
        val intent = Intent().setClassName(name, Wire.SERVICE)
        bound = runCatching { context.bindService(intent, this, Context.BIND_AUTO_CREATE) }.getOrDefault(false)
        if (bound) handler.postDelayed(timeout, 20_000L) else close("Install or update Lomio to connect.")
    }

    override fun onServiceConnected(component: ComponentName, binder: IBinder) {
        if (!bound) return
        if (component.packageName != name || !Wire.trusted(context, "lomio", BuildConfig.DEBUG)) {
            return close("The installed app could not be verified.")
        }
        uid = runCatching { context.packageManager.getPackageUid(name, 0) }.getOrDefault(-1)
        remote = Messenger(binder)
        chat.refresh()
    }

    override fun onBindingDied(name: ComponentName) = close("Lomio was updated. Reconnect to continue.")
    override fun onNullBinding(name: ComponentName) = close("Update Lomio to use Local Chat.")
    override fun onServiceDisconnected(name: ComponentName) = close("Connection lost. Your unsent question is still here.")

    override fun post(operation: Int, data: Bundle) {
        val payload = data
        val endpoint = remote ?: return close("Reconnect to Lomio.")
        handler.removeCallbacks(timeout)
        handler.postDelayed(timeout, if (operation == Wire.STATUS) 15_000L else 180_000L)
        runCatching {
            endpoint.send(Message.obtain(null, operation, ++serial, Wire.VERSION).apply {
                this.data = payload
                replyTo = reply
            })
        }.onFailure { close("Could not reach Lomio. Reconnect and try again.") }
    }

    override fun stop() {
        handler.removeCallbacks(timeout)
        runCatching { remote?.send(Message.obtain(null, Wire.STOP, serial, Wire.VERSION).apply { replyTo = reply }) }
        serial++
    }

    fun close(error: String? = null) {
        handler.removeCallbacks(timeout)
        if (chat.connection === this) {
            chat.disconnected(error)
            chat.connection = null
        }
        serial++
        remote = null
        uid = -1
        if (bound) {
            bound = false
            runCatching { context.unbindService(this) }
        }
    }
}
