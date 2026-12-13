package dev.iptiv.player.timeshift

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.IOException

/** Lets the player read a [LiveBuffer]: `timeshift://live/<n>.ts?offset=<bytes>`. */
class TimeshiftDataSource(private val buffer: () -> LiveBuffer?) : BaseDataSource(/* isNetwork = */ false) {
    private var uri: Uri? = null
    private var reader: LiveBuffer.Reader? = null
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        val source = buffer() ?: throw IOException("No live buffer")
        val offset = dataSpec.uri.getQueryParameter("offset")?.toLongOrNull() ?: 0L
        transferInitializing(dataSpec)
        reader = source.reader(offset + dataSpec.position)
        opened = true
        transferStarted(dataSpec)
        return C.LENGTH_UNSET.toLong()
    }

    override fun read(target: ByteArray, offset: Int, length: Int): Int {
        val read = reader?.read(target, offset, length) ?: return C.RESULT_END_OF_INPUT
        if (read < 0) return C.RESULT_END_OF_INPUT
        bytesTransferred(read)
        return read
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        reader?.close()
        reader = null
        uri = null
        if (opened) {
            opened = false
            transferEnded()
        }
    }

    companion object {
        const val SCHEME = "timeshift"
    }
}

/** Sends `timeshift:` URIs to the live buffer, `file:` URIs (recordings) to [file] and everything else to [network]. */
class RoutingDataSource(
    private val network: DataSource,
    private val timeshift: DataSource,
    private val file: DataSource,
) : DataSource {
    private var current: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        network.addTransferListener(transferListener)
        timeshift.addTransferListener(transferListener)
        file.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val chosen = when (dataSpec.uri.scheme) {
            TimeshiftDataSource.SCHEME -> timeshift
            "file" -> file
            else -> network
        }
        current = chosen
        return chosen.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        current?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT

    override fun getUri(): Uri? = current?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = current?.responseHeaders ?: emptyMap()

    override fun close() {
        current?.close()
        current = null
    }
}
