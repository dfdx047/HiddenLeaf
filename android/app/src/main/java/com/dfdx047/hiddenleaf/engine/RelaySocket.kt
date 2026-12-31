// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 DFD (dfdx047)
// Additional terms under GPLv3 Section 7(b) apply to DFD (dfdx047) contributions; see NOTICE.

package com.dfdx047.hiddenleaf.engine

import android.util.Log
import java.io.BufferedInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * The online room's relay (online/worker, HiddenLeafRelay): one WebSocket to the room at the rooms service, for players whose phones
 * cannot reach each other directly. Binary messages only: what the engine sends goes out as one message, what comes in is handed to
 * [onMessage] on the reader's thread. A small client of its own (RFC 6455: the handshake, masked frames out, ping answered), as Android
 * has none built in. Ported from Dragon Rage (engine/RelaySocket.kt there).
 */
class RelaySocket private constructor(
    private val socket: java.net.Socket,
    private val input: InputStream,
    private val output: OutputStream,
    private val onMessage: (ByteArray) -> Unit,
) {
    private val random = SecureRandom()
    @Volatile var open = true
        private set

    /** What goes out, sent by [writer]: the caller never waits for the network. */
    private val outbox = ArrayBlockingQueue<ByteArray>(OUTBOX)
    private val closing = ByteArray(0)

    private val reader = Thread({ readLoop() }, "online-relay").apply { isDaemon = true; start() }
    private val writer = Thread({ writeLoop() }, "online-relay-out").apply { isDaemon = true; start() }

    /** Queued; with the line stuck the oldest gives way (the lockstep sends again what is not acknowledged). */
    fun send(data: ByteArray): Boolean {
        if (!open) return false
        if (!outbox.offer(data)) {
            outbox.poll()
            outbox.offer(data)
        }
        return true
    }

    fun close() {
        if (!open) return
        outbox.clear()
        outbox.offer(closing)
    }

    /** Also says something every [KEEP_ALIVE_S] seconds of silence: a phone's network drops an idle connection. */
    private fun writeLoop() {
        try {
            while (open) {
                val item = outbox.poll(KEEP_ALIVE_S, TimeUnit.SECONDS)
                when {
                    item == null -> frame(0x9, ByteArray(0))
                    item === closing -> { frame(0x8, ByteArray(0)); break }
                    else -> frame(0x2, item)
                }
            }
        } catch (e: InterruptedException) {
        }
        open = false
        runCatching { socket.close() }
    }

    @Synchronized
    private fun frame(opcode: Int, data: ByteArray): Boolean {
        if (!open) return false
        return try {
            val head = ByteArray(14)
            var n = 0
            head[n++] = (0x80 or opcode).toByte()
            when {
                data.size < 126 -> head[n++] = (0x80 or data.size).toByte()
                data.size < 65536 -> {
                    head[n++] = (0x80 or 126).toByte(); head[n++] = (data.size shr 8).toByte(); head[n++] = data.size.toByte()
                }
                else -> return false
            }
            val mask = ByteArray(4).also { random.nextBytes(it) }
            System.arraycopy(mask, 0, head, n, 4); n += 4
            val body = ByteArray(data.size) { (data[it].toInt() xor mask[it and 3].toInt()).toByte() }
            output.write(head, 0, n)
            output.write(body)
            output.flush()
            true
        } catch (e: Exception) {
            open = false
            false
        }
    }

    private fun readFully(buf: ByteArray, len: Int) {
        var at = 0
        while (at < len) {
            val r = input.read(buf, at, len - at)
            if (r < 0) throw java.io.EOFException()
            at += r
        }
    }

    private fun readLoop() {
        val head = ByteArray(8)
        try {
            while (open) {
                readFully(head, 2)
                val opcode = head[0].toInt() and 0x0F
                var len = (head[1].toInt() and 0x7F).toLong()
                val masked = head[1].toInt() and 0x80 != 0
                if (len == 126L) { readFully(head, 2); len = ((head[0].toInt() and 0xFF) shl 8 or (head[1].toInt() and 0xFF)).toLong() }
                else if (len == 127L) { readFully(head, 8); len = 0; for (i in 0 until 8) len = len shl 8 or (head[i].toLong() and 0xFF) }
                if (len > 1 shl 20) throw java.io.IOException("message too large")
                val mask = ByteArray(4)
                if (masked) readFully(mask, 4)
                val data = ByteArray(len.toInt())
                readFully(data, data.size)
                if (masked) for (i in data.indices) data[i] = (data[i].toInt() xor mask[i and 3].toInt()).toByte()
                when (opcode) {
                    0x2 -> onMessage(data)
                    0x9 -> frame(0xA, data) // ping: pong
                    0x8 -> { open = false }
                }
            }
        } catch (e: Exception) {
            if (open) Log.w("un5", "online relay: closed: $e")
        }
        open = false
        runCatching { socket.close() }
    }

    companion object {
        private const val OUTBOX = 256
        private const val KEEP_ALIVE_S = 15L

        /** Opens the WebSocket at [url] ("https://..." or local "http://..."); null when it could not. Blocks for the handshake. */
        fun connect(url: String, onMessage: (ByteArray) -> Unit): RelaySocket? = try {
            val u = URI(url)
            val isTls = u.scheme.equals("https", ignoreCase = true) || u.scheme.equals("wss", ignoreCase = true)
            val port = if (u.port > 0) u.port else if (isTls) 443 else 80
            val s: java.net.Socket = if (isTls) {
                (SSLSocketFactory.getDefault().createSocket() as SSLSocket).apply {
                    connect(java.net.InetSocketAddress(u.host, port), 10_000)
                    soTimeout = 15_000
                    tcpNoDelay = true
                    sslParameters = sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                    startHandshake()
                }
            } else {
                java.net.Socket().apply {
                    connect(java.net.InetSocketAddress(u.host, port), 10_000)
                    soTimeout = 15_000
                    tcpNoDelay = true
                }
            }
            val out = s.outputStream
            val input = BufferedInputStream(s.inputStream)
            val key = Base64.getEncoder().encodeToString(ByteArray(16).also { SecureRandom().nextBytes(it) })
            val path = (u.rawPath ?: "/") + (u.rawQuery?.let { "?$it" } ?: "")
            out.write(("GET $path HTTP/1.1\r\nHost: ${u.host}\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                "Sec-WebSocket-Key: $key\r\nSec-WebSocket-Version: 13\r\nUser-Agent: HiddenLeaf-Android\r\n\r\n").toByteArray())
            out.flush()
            val status = StringBuilder()
            var last4 = 0
            while (true) { // the answer's header, up to its empty line
                val c = input.read()
                if (c < 0) break
                if (status.length < 4096) status.append(c.toChar())
                last4 = (last4 shl 8) or c
                if (last4 == 0x0D0A0D0A) break
            }
            if (!status.startsWith("HTTP/1.1 101")) {
                Log.w("un5", "online relay: refused: ${status.lineSequence().firstOrNull()}")
                runCatching { s.close() }
                null
            } else {
                // (from here the reader waits as long as it takes: a match on the direct line leaves the relay quiet, and the
                // writer's pings keep the connection alive)
                s.soTimeout = 0
                RelaySocket(s, input, out, onMessage)
            }
        } catch (e: Exception) {
            Log.w("un5", "online relay: could not connect: $e")
            null
        }
    }
}
