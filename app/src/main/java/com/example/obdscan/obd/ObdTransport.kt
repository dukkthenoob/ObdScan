package com.example.obdscan.obd

import kotlinx.coroutines.channels.Channel

/** What the session needs from a connection: send text, receive text. Implemented by Bluetooth and by the demo car. */
interface ObdTransport {
    // var, not val: a transport that can reconnect (BleTransport) replaces this with a fresh,
    // empty channel on every (re)connect, so stale bytes queued before a drop can never bleed
    // into the first replies after reconnecting.
    var incoming: Channel<String>
    fun write(text: String)
}
