package com.example.obdscan.obd

import kotlinx.coroutines.channels.Channel

/** What the session needs from a connection: send text, receive text. Implemented by Bluetooth and by the demo car. */
interface ObdTransport {
    val incoming: Channel<String>
    fun write(text: String)
}
