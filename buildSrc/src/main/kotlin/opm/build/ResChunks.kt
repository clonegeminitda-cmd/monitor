package opm.build

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Little-endian growable buffer used by the binary XML / resource table writers. */
class LeBuffer {
    private val out = ByteArrayOutputStream()
    val size: Int get() = out.size()

    fun u8(v: Int) = apply { out.write(v and 0xFF) }
    fun u16(v: Int) = apply { u8(v); u8(v ushr 8) }
    fun u32(v: Int) = apply { u16(v and 0xFFFF); u16(v ushr 16) }
    fun bytes(b: ByteArray) = apply { out.write(b) }
    fun pad4() = apply { while (out.size() % 4 != 0) u8(0) }
    fun toByteArray(): ByteArray = out.toByteArray()
}

/** Patches a little-endian u32 at [offset]. */
fun ByteArray.putU32(offset: Int, v: Int) {
    ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).putInt(offset, v)
}

/**
 * ResStringPool encoder (UTF-16 variant; every Android version accepts it).
 * Layout: ResChunk_header(type=0x0001, headerSize=28) + stringCount, styleCount, flags,
 * stringsStart, stylesStart, offsets[], string data.
 */
object StringPool {
    fun encode(strings: List<String>): ByteArray {
        val data = LeBuffer()
        val offsets = IntArray(strings.size)
        strings.forEachIndexed { i, s ->
            offsets[i] = data.size
            require(s.length < 0x7FFF) { "string too long" }
            data.u16(s.length)
            s.forEach { c -> data.u16(c.code) }
            data.u16(0)
        }
        data.pad4()
        val headerSize = 28
        val stringsStart = headerSize + strings.size * 4
        val body = data.toByteArray()
        val total = stringsStart + body.size
        val b = LeBuffer()
        b.u16(0x0001).u16(headerSize).u32(total)
        b.u32(strings.size).u32(0).u32(0).u32(stringsStart).u32(0)
        offsets.forEach { b.u32(it) }
        b.bytes(body)
        return b.toByteArray()
    }
}
