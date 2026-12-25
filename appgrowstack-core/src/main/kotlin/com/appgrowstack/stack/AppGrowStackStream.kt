package com.appgrowstack.stack

import java.io.Closeable
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.atomic.AtomicBoolean

public interface AppGrowStackStream : Closeable {
    public fun connect(): Int

    public fun read(): ByteArray?
}

internal class SentAppGrowStackStream(send: () -> AppGrowStackResponse) : AppGrowStackStream {
    private val response by lazy(send)
    private val isRead = AtomicBoolean(false)

    override fun connect(): Int = response.status

    override fun read(): ByteArray? = if (isRead.compareAndSet(false, true)) response.body else null

    override fun close() {}
}

internal class UrlConnectionAppGrowStackStream(private val request: AppGrowStackRequest, timeoutMillis: Int) : AppGrowStackStream {
    private val buffer = ByteArray(BUFFER_BYTES)
    private val closed = AtomicBoolean(false)
    private val connection = (URI(request.url).toURL().openConnection() as HttpURLConnection).apply {
        requestMethod = request.method
        connectTimeout = timeoutMillis
        readTimeout = timeoutMillis
        useCaches = false
        request.headers.forEach { (name, value) -> setRequestProperty(name, value) }
        setRequestProperty("Accept-Encoding", "identity")
    }

    override fun connect(): Int {
        requireOpen()
        if (request.body != null) {
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(request.body.size)
            connection.outputStream.use { it.write(request.body) }
        }
        val status = connection.responseCode
        if (closed.get()) connection.disconnect()
        requireOpen()
        return status
    }

    override fun read(): ByteArray? {
        requireOpen()
        val count = connection.inputStream.read(buffer)
        return if (count < 0) null else buffer.copyOf(count)
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) connection.disconnect()
    }

    private fun requireOpen() {
        if (closed.get()) throw IOException("closed")
    }

    private companion object {
        const val BUFFER_BYTES = 8_192
    }
}
