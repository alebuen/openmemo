package com.openmemo.glasses.protocol

import java.io.ByteArrayOutputStream

/**
 * TLV types used by the MemoMind One protocol (same as the official app):
 *   0x01 = Bytes
 *   0x02 = String (UTF-8)
 *   0x03 = Int32 (big-endian 4 bytes)
 *   0x04 = Timestamp (big-endian 4/8 bytes)
 *   0x05 = JSON (UTF-8 JSON string)
 *   0x06 = Status (1 byte)
 *   0x07 = Int16 (big-endian 2 bytes)
 *   0x08 = Int8 (1 byte)
 */
enum class TlvType(val code: Int) {
    BYTES(0x01),
    STRING(0x02),
    INT32(0x03),
    TIMESTAMP(0x04),
    JSON(0x05),
    STATUS(0x06),
    INT16(0x07),
    INT8(0x08);

    companion object {
        fun fromCode(code: Int): TlvType? = entries.firstOrNull { it.code == (code and 0xFF) }
    }
}

data class TlvField(
    val type: Int,
    val value: ByteArray
) {
    val length: Int get() = value.size

    fun asUtf8(): String = value.toString(Charsets.UTF_8)

    fun asUint8(): Int = if (value.isNotEmpty()) value[0].toInt() and 0xFF else 0

    fun asInt32Be(): Int {
        var acc = 0
        for (b in value) acc = (acc shl 8) or (b.toInt() and 0xFF)
        return acc
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TlvField) return false
        return type == other.type && value.contentEquals(other.value)
    }

    override fun hashCode(): Int = 31 * type + value.contentHashCode()

    override fun toString(): String {
        val label = TlvType.fromCode(type)?.name ?: "0x%02X".format(type)
        val preview = when (type) {
            TlvType.STRING.code, TlvType.JSON.code -> "\"${asUtf8().take(120)}\""
            TlvType.INT8.code, TlvType.STATUS.code -> asUint8().toString()
            else -> value.take(24).joinToString(" ") { "%02X".format(it) } +
                if (value.size > 24) " ...(${value.size}B)" else ""
        }
        return "Tlv($label, len=${value.size}, $preview)"
    }

    companion object {
        fun bytes(data: ByteArray) = TlvField(TlvType.BYTES.code, data)
        fun string(text: String) = TlvField(TlvType.STRING.code, text.toByteArray(Charsets.UTF_8))
        fun json(jsonText: String) = TlvField(TlvType.JSON.code, jsonText.toByteArray(Charsets.UTF_8))
        fun int8(v: Int) = TlvField(TlvType.INT8.code, byteArrayOf((v and 0xFF).toByte()))
        fun status(v: Int) = TlvField(TlvType.STATUS.code, byteArrayOf((v and 0xFF).toByte()))
        fun int16(v: Int) = TlvField(
            TlvType.INT16.code,
            byteArrayOf(((v shr 8) and 0xFF).toByte(), (v and 0xFF).toByte())
        )
        fun int32(v: Int) = TlvField(
            TlvType.INT32.code,
            byteArrayOf(
                ((v shr 24) and 0xFF).toByte(),
                ((v shr 16) and 0xFF).toByte(),
                ((v shr 8) and 0xFF).toByte(),
                (v and 0xFF).toByte()
            )
        )
    }
}

data class DataPackage(
    val serviceId: Int,
    val commandId: Int,
    val bodyFields: List<TlvField> = emptyList()
) {
    override fun toString(): String =
        "DataPackage(svc=0x%02X, cmd=0x%02X, fields=%s)".format(serviceId, commandId, bodyFields)
}

data class TransportFrame(
    val header: Int,
    val pkgLength: Int,
    val eventId: Int,
    val serviceId: Int,
    val commandId: Int,
    val bodySlice: ByteArray
) {
    val expectedBodyLength: Int get() = (pkgLength - TlvCodec.FRAME_OVERHEAD).coerceAtLeast(0)
    val isAckOnly: Boolean get() = bodySlice.isEmpty() && pkgLength == TlvCodec.FRAME_OVERHEAD
}

/**
 * Exact byte-for-byte MemoMind One SPP/BLE wire codec verified against the official MemoMind app:
 *   chunk splitter, frame encoder, checksum, packet parser and TLV parser.
 *
 * Transport frame layout (min 9 bytes):
 *   [0]      header     : 0xFA for first/only chunk, then 0x01..0xEF cycling via (prev % 0xEF) + 1
 *   [1..3]   pkgLength  : 3-byte big-endian uint24 = totalTlvBodyBytes.size + 9
 *   [4]      eventId    : 1-byte sequence/event ID
 *   [5]      serviceId  : 1-byte service ID
 *   [6]      commandId  : 1-byte command ID
 *   [7..N-3] bodySlice  : up to (mtu - 9) = 642 bytes of serialized TLV stream
 *   [N-2..N-1] checksum : 2-byte big-endian uint16 = sum(bytes[0..N-3] as unsigned) & 0xFFFF
 *
 * TLV field layout:
 *   [0]      type       : 1-byte TlvType code
 *   [1..3]   length     : 3-byte big-endian uint24
 *   [4..4+L] value      : L raw bytes
 */
object TlvCodec {
    const val HEADER_FIRST = 0xFA
    const val FRAME_OVERHEAD = 9
    const val DEFAULT_MTU = 651 // max body slice = 642 bytes
    const val MAX_BODY_SLICE = DEFAULT_MTU - FRAME_OVERHEAD

    fun computeChecksum(bytes: ByteArray, length: Int = bytes.size): Int {
        var sum = 0
        for (i in 0 until length) {
            sum += bytes[i].toInt() and 0xFF
        }
        return sum and 0xFFFF
    }

    fun encodeTlvBody(fields: List<TlvField>): ByteArray {
        val out = ByteArrayOutputStream()
        for (f in fields) {
            val len = f.value.size
            out.write(f.type and 0xFF)
            out.write((len shr 16) and 0xFF)
            out.write((len shr 8) and 0xFF)
            out.write(len and 0xFF)
            out.write(f.value)
        }
        return out.toByteArray()
    }

    fun decodeTlvBody(body: ByteArray): List<TlvField> {
        val fields = mutableListOf<TlvField>()
        var offset = 0
        while (offset < body.size) {
            if (offset + 4 > body.size) {
                throw IllegalArgumentException("Truncated TLV header at offset=$offset len=${body.size}")
            }
            val type = body[offset].toInt() and 0xFF
            val len = ((body[offset + 1].toInt() and 0xFF) shl 16) or
                ((body[offset + 2].toInt() and 0xFF) shl 8) or
                (body[offset + 3].toInt() and 0xFF)
            val end = offset + 4 + len
            if (len < 0 || end > body.size) {
                throw IllegalArgumentException("Invalid TLV length=$len at offset=$offset total=${body.size}")
            }
            fields.add(TlvField(type, body.copyOfRange(offset + 4, end)))
            offset = end
        }
        return fields
    }

    fun encodePackage(
        pkg: DataPackage,
        eventId: Int,
        mtu: Int = DEFAULT_MTU
    ): List<ByteArray> {
        val maxSlice = (mtu - FRAME_OVERHEAD).coerceAtLeast(16)
        val bodyBytes = encodeTlvBody(pkg.bodyFields)
        val totalPkgLen = bodyBytes.size + FRAME_OVERHEAD

        if (bodyBytes.isEmpty()) {
            return listOf(
                encodeSingleFrame(
                    header = HEADER_FIRST,
                    totalPkgLen = totalPkgLen,
                    eventId = eventId,
                    serviceId = pkg.serviceId,
                    commandId = pkg.commandId,
                    slice = ByteArray(0)
                )
            )
        }

        val frames = mutableListOf<ByteArray>()
        var offset = 0
        var header = HEADER_FIRST
        while (offset < bodyBytes.size) {
            val end = (offset + maxSlice).coerceAtMost(bodyBytes.size)
            val slice = bodyBytes.copyOfRange(offset, end)
            frames.add(
                encodeSingleFrame(
                    header = header,
                    totalPkgLen = totalPkgLen,
                    eventId = eventId,
                    serviceId = pkg.serviceId,
                    commandId = pkg.commandId,
                    slice = slice
                )
            )
            offset = end
            header = if (header == HEADER_FIRST) 1 else (header % 0xEF) + 1
        }
        return frames
    }

    fun encodeSingleFrame(
        header: Int,
        totalPkgLen: Int,
        eventId: Int,
        serviceId: Int,
        commandId: Int,
        slice: ByteArray
    ): ByteArray {
        val frame = ByteArray(FRAME_OVERHEAD + slice.size)
        frame[0] = (header and 0xFF).toByte()
        frame[1] = ((totalPkgLen shr 16) and 0xFF).toByte()
        frame[2] = ((totalPkgLen shr 8) and 0xFF).toByte()
        frame[3] = (totalPkgLen and 0xFF).toByte()
        frame[4] = (eventId and 0xFF).toByte()
        frame[5] = (serviceId and 0xFF).toByte()
        frame[6] = (commandId and 0xFF).toByte()
        if (slice.isNotEmpty()) {
            System.arraycopy(slice, 0, frame, 7, slice.size)
        }
        val crc = computeChecksum(frame, frame.size - 2)
        frame[frame.size - 2] = ((crc shr 8) and 0xFF).toByte()
        frame[frame.size - 1] = (crc and 0xFF).toByte()
        return frame
    }

    fun parseFrame(raw: ByteArray): TransportFrame? {
        if (raw.size < FRAME_OVERHEAD) return null
        val expectedCrc = ((raw[raw.size - 2].toInt() and 0xFF) shl 8) or (raw[raw.size - 1].toInt() and 0xFF)
        val actualCrc = computeChecksum(raw, raw.size - 2)
        if (expectedCrc != actualCrc) return null

        val header = raw[0].toInt() and 0xFF
        val pkgLength = ((raw[1].toInt() and 0xFF) shl 16) or
            ((raw[2].toInt() and 0xFF) shl 8) or
            (raw[3].toInt() and 0xFF)
        val eventId = raw[4].toInt() and 0xFF
        val serviceId = raw[5].toInt() and 0xFF
        val commandId = raw[6].toInt() and 0xFF
        val bodySlice = raw.copyOfRange(7, raw.size - 2)
        return TransportFrame(header, pkgLength, eventId, serviceId, commandId, bodySlice)
    }

    fun toHex(bytes: ByteArray, limit: Int = 64): String {
        val shown = bytes.take(limit).joinToString(" ") { "%02X".format(it) }
        return if (bytes.size > limit) "$shown ...(${bytes.size}B)" else shown
    }
}

/**
 * Stateful stream deframer & multi-chunk reassembler for Bluetooth SPP InputStream.
 * Handles consecutive packets in a single read and multi-packet reassembly across MTU chunks.
 */
class PacketStreamAssembler(
    private val maxSingleFrameBytes: Int = 512 // Cosonic RX chunk cap (0x1F7 + 9 = 512)
) {
    private val rxBuf = ByteArrayOutputStream()
    private data class InProgress(
        val serviceId: Int,
        val commandId: Int,
        val eventId: Int,
        val expectedBodyLen: Int,
        val body: ByteArrayOutputStream = ByteArrayOutputStream()
    )

    private val inProgress = LinkedHashMap<String, InProgress>()

    data class ReceivedEvent(
        val frame: TransportFrame,
        val fullPackage: DataPackage? // null if ACK-only or still accumulating fragments
    )

    fun feed(chunk: ByteArray): List<ReceivedEvent> {
        val results = mutableListOf<ReceivedEvent>()
        rxBuf.write(chunk)
        var data = rxBuf.toByteArray()
        var pos = 0

        while (data.size - pos >= TlvCodec.FRAME_OVERHEAD) {
            val header = data[pos].toInt() and 0xFF
            val pkgLen = ((data[pos + 1].toInt() and 0xFF) shl 16) or
                ((data[pos + 2].toInt() and 0xFF) shl 8) or
                (data[pos + 3].toInt() and 0xFF)

            if (pkgLen < TlvCodec.FRAME_OVERHEAD || pkgLen > 1024 * 1024) {
                // Re-sync one byte forward if stream was mid-garbage
                pos++
                continue
            }

            // Compute expected wire size of this chunk (capped for fragmented RX)
            val eventId = data[pos + 4].toInt() and 0xFF
            val svc = data[pos + 5].toInt() and 0xFF
            val cmd = data[pos + 6].toInt() and 0xFF
            val key = "$svc:$cmd:$eventId"
            val existing = inProgress[key]
            val remainingBody = if (existing != null) {
                (pkgLen - TlvCodec.FRAME_OVERHEAD) - existing.body.size()
            } else {
                pkgLen - TlvCodec.FRAME_OVERHEAD
            }
            val expectedFrameLen = if (remainingBody > maxSingleFrameBytes - TlvCodec.FRAME_OVERHEAD) {
                maxSingleFrameBytes
            } else {
                remainingBody + TlvCodec.FRAME_OVERHEAD
            }

            // First try exact expectedFrameLen; if checksum fails and full pkgLen fits, try pkgLen directly
            var frameBytes: ByteArray? = null
            var consumed = 0
            if (data.size - pos >= expectedFrameLen) {
                val cand = data.copyOfRange(pos, pos + expectedFrameLen)
                if (TlvCodec.parseFrame(cand) != null) {
                    frameBytes = cand
                    consumed = expectedFrameLen
                }
            }
            if (frameBytes == null && pkgLen != expectedFrameLen && data.size - pos >= pkgLen) {
                val cand = data.copyOfRange(pos, pos + pkgLen)
                if (TlvCodec.parseFrame(cand) != null) {
                    frameBytes = cand
                    consumed = pkgLen
                }
            }

            if (frameBytes == null) {
                if (data.size - pos < expectedFrameLen && data.size - pos < pkgLen) {
                    // Wait for more bytes
                    break
                }
                // Bad sync/CRC byte — advance 1 byte to resync
                pos++
                continue
            }

            pos += consumed
            val frame = TlvCodec.parseFrame(frameBytes) ?: continue
            if (frame.isAckOnly) {
                results.add(ReceivedEvent(frame, null))
                continue
            }

            val entry = inProgress.getOrPut(key) {
                InProgress(svc, cmd, eventId, frame.expectedBodyLength)
            }
            entry.body.write(frame.bodySlice)
            if (entry.body.size() >= entry.expectedBodyLen) {
                inProgress.remove(key)
                val fullBody = entry.body.toByteArray()
                val tlvs = runCatching { TlvCodec.decodeTlvBody(fullBody) }.getOrElse {
                    listOf(TlvField.bytes(fullBody))
                }
                results.add(ReceivedEvent(frame, DataPackage(svc, cmd, tlvs)))
            } else {
                results.add(ReceivedEvent(frame, null))
            }
        }

        rxBuf.reset()
        if (pos < data.size) {
            rxBuf.write(data, pos, data.size - pos)
        }
        // Cap in-progress map to prevent memory leaks on dropped fragments
        while (inProgress.size > 32) {
            val oldest = inProgress.keys.first()
            inProgress.remove(oldest)
        }
        return results
    }

    fun reset() {
        rxBuf.reset()
        inProgress.clear()
    }
}
