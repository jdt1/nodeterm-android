package dev.nodeterm.android.net

/**
 * Binary terminal frames — mirror of the desktop's `src/main/remote/framing.ts`.
 *
 * 16-byte header, little-endian:
 *   [0] 0x74 ('t')   [1] version = 1   [2] opcode   [3] 0
 *   [4..8)  streamId  uint32 LE
 *   [8..12) seq high  uint32 LE
 *   [12..16) seq low  uint32 LE
 *   payload...
 */
object Framing {
    const val KIND: Byte = 0x74
    const val VERSION: Byte = 1
    const val HEADER_LEN = 16

    object Op {
        const val OUTPUT = 1
        const val SNAPSHOT_START = 2
        const val SNAPSHOT_CHUNK = 3
        const val SNAPSHOT_END = 4
        const val RESIZED = 5
        const val ERROR = 6
        const val INPUT = 7
        const val RESIZE = 8
        const val SUBSCRIBE = 9
        const val UNSUBSCRIBE = 10
        const val SNAPSHOT_REQUEST = 11
    }

    data class Frame(val opcode: Int, val streamId: Long, val seq: Long, val payload: ByteArray)

    fun decode(data: ByteArray): Frame? {
        if (data.size < HEADER_LEN) return null
        if (data[0] != KIND || data[1] != VERSION) return null
        val opcode = data[2].toInt() and 0xFF
        val streamId = readU32LE(data, 4)
        val seqHigh = readU32LE(data, 8)
        val seqLow = readU32LE(data, 12)
        val seq = (seqHigh shl 32) or seqLow
        return Frame(opcode, streamId, seq, data.copyOfRange(HEADER_LEN, data.size))
    }

    fun encode(opcode: Int, streamId: Long, seq: Long, payload: ByteArray = ByteArray(0)): ByteArray {
        val out = ByteArray(HEADER_LEN + payload.size)
        out[0] = KIND
        out[1] = VERSION
        out[2] = opcode.toByte()
        out[3] = 0
        writeU32LE(out, 4, streamId)
        writeU32LE(out, 8, seq ushr 32)
        writeU32LE(out, 12, seq and 0xFFFFFFFFL)
        System.arraycopy(payload, 0, out, HEADER_LEN, payload.size)
        return out
    }

    /** OP.Resize payload: cols, rows as 2 × uint16 LE. */
    fun resizePayload(cols: Int, rows: Int): ByteArray = byteArrayOf(
        (cols and 0xFF).toByte(), ((cols ushr 8) and 0xFF).toByte(),
        (rows and 0xFF).toByte(), ((rows ushr 8) and 0xFF).toByte()
    )

    fun readU32LE(b: ByteArray, off: Int): Long =
        (b[off].toLong() and 0xFF) or
            ((b[off + 1].toLong() and 0xFF) shl 8) or
            ((b[off + 2].toLong() and 0xFF) shl 16) or
            ((b[off + 3].toLong() and 0xFF) shl 24)

    fun writeU32LE(b: ByteArray, off: Int, v: Long) {
        b[off] = (v and 0xFF).toByte()
        b[off + 1] = ((v ushr 8) and 0xFF).toByte()
        b[off + 2] = ((v ushr 16) and 0xFF).toByte()
        b[off + 3] = ((v ushr 24) and 0xFF).toByte()
    }
}
