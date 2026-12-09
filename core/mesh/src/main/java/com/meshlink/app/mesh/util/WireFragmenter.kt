package com.meshlink.app.mesh.util

import timber.log.Timber
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger

/**
 * Splits oversized binary payloads into MTU-sized fragments prefixed with `[0x4E, 0xF1]` and
 * deterministically reassembles them with bounded memory, out-of-order tolerance, duplicate
 * idempotency, and TTL expiration.
 *
 * Fragment wire header layout (10 bytes):
 * `[magic(1)=0x4E][frameType(1)=0xF1][msgTag(4)][fragIndex(2)][totalFrags(2)] + chunkBytes`
 */
object WireFragmenter {
    const val HEADER_BYTES = 10
    const val DEFAULT_BLE_MTU_BYTES = 180
    const val MAX_FRAGMENT_COUNT = 512
    private val nextTag = AtomicInteger(1)

    fun isFragmentFrame(bytes: ByteArray): Boolean =
        bytes.size >= 2 && bytes[0] == WIRE_MAGIC_BYTE && bytes[1] == WIRE_FRAGMENT_V1_BYTE

    fun nextMessageTag(): Int = nextTag.getAndIncrement()

    /**
     * Fragments [payload] into frames whose total size (including the 10-byte header) never
     * exceeds [maxFrameBytes]. Returns a single-element list containing [payload] untouched
     * if [payload].size <= [maxFrameBytes], or emptyList() if [payload] is empty or exceeds [MAX_PACKET_BYTES].
     */
    fun fragment(
        payload: ByteArray,
        maxFrameBytes: Int = DEFAULT_BLE_MTU_BYTES,
        messageTag: Int = nextMessageTag(),
    ): List<ByteArray> {
        if (payload.isEmpty() || payload.size > MAX_PACKET_BYTES) return emptyList()
        if (maxFrameBytes <= HEADER_BYTES) return emptyList()
        if (payload.size <= maxFrameBytes) return listOf(payload)

        val maxChunk = maxFrameBytes - HEADER_BYTES
        val totalFrags = (payload.size + maxChunk - 1) / maxChunk
        if (totalFrags > MAX_FRAGMENT_COUNT) return emptyList()

        return List(totalFrags) { idx ->
            val start = idx * maxChunk
            val end = minOf(payload.size, start + maxChunk)
            val chunkLen = end - start
            val buf = ByteBuffer.allocate(HEADER_BYTES + chunkLen)
            buf.put(WIRE_MAGIC_BYTE)
            buf.put(WIRE_FRAGMENT_V1_BYTE)
            buf.putInt(messageTag)
            buf.putShort(idx.toShort())
            buf.putShort(totalFrags.toShort())
            buf.put(payload, start, chunkLen)
            buf.array()
        }
    }
}

class WireReassembler(
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val maxInFlightMessages: Int = 64,
    private val entryTtlMs: Long = 30_000L,
) {
    sealed interface Result {
        data object Incomplete : Result
        data class Complete(val payload: ByteArray) : Result
        data class Rejected(val reason: String) : Result
    }

    private data class AssemblyKey(val sourceKey: String, val messageTag: Int)

    private class InFlightAssembly(
        val totalFrags: Int,
        val createdAtMs: Long,
        val chunks: Array<ByteArray?> = arrayOfNulls(totalFrags),
        var receivedCount: Int = 0,
        var totalPayloadBytes: Int = 0,
    )

    private val lock = Any()
    private val inFlight = LinkedHashMap<AssemblyKey, InFlightAssembly>()

    fun clearSource(sourceKey: String) {
        synchronized(lock) {
            val it = inFlight.entries.iterator()
            while (it.hasNext()) {
                if (it.next().key.sourceKey == sourceKey) it.remove()
            }
        }
    }

    fun clearAll() {
        synchronized(lock) { inFlight.clear() }
    }

    fun inFlightCount(): Int = synchronized(lock) { inFlight.size }

    fun accept(sourceKey: String, frame: ByteArray): Result {
        if (frame.size <= WireFragmenter.HEADER_BYTES) {
            return Result.Rejected("Truncated fragment header (${frame.size} bytes)")
        }
        if (frame[0] != WIRE_MAGIC_BYTE || frame[1] != WIRE_FRAGMENT_V1_BYTE) {
            return Result.Rejected("Invalid fragment frame magic")
        }

        val buf = ByteBuffer.wrap(frame, 2, WireFragmenter.HEADER_BYTES - 2)
        val msgTag = buf.int
        val fragIndex = buf.short.toInt() and 0xFFFF
        val totalFrags = buf.short.toInt() and 0xFFFF

        if (totalFrags < 2 || totalFrags > WireFragmenter.MAX_FRAGMENT_COUNT) {
            return Result.Rejected("Invalid fragment count total=$totalFrags")
        }
        if (fragIndex >= totalFrags) {
            return Result.Rejected("Fragment index $fragIndex out of bounds for total=$totalFrags")
        }

        val chunkLen = frame.size - WireFragmenter.HEADER_BYTES
        val chunk = frame.copyOfRange(WireFragmenter.HEADER_BYTES, frame.size)
        val key = AssemblyKey(sourceKey, msgTag)
        val now = clockMs()

        synchronized(lock) {
            // Evict expired partial assemblies first
            val expiredIt = inFlight.entries.iterator()
            while (expiredIt.hasNext()) {
                if (now - expiredIt.next().value.createdAtMs > entryTtlMs) {
                    expiredIt.remove()
                }
            }

            var assembly = inFlight[key]
            if (assembly == null) {
                if (inFlight.size >= maxInFlightMessages) {
                    val oldestKey = inFlight.keys.firstOrNull()
                    if (oldestKey != null) {
                        inFlight.remove(oldestKey)
                        Timber.w("WireReassembler: evicted oldest partial fragment assembly $oldestKey at capacity")
                    }
                }
                assembly = InFlightAssembly(totalFrags = totalFrags, createdAtMs = now)
                inFlight[key] = assembly
            } else if (assembly.totalFrags != totalFrags) {
                inFlight.remove(key)
                return Result.Rejected("Mismatched totalFrags ($totalFrags != ${assembly.totalFrags})")
            }

            if (assembly.chunks[fragIndex] != null) {
                // Duplicate fragment is idempotent unless already completed & removed
                return Result.Incomplete
            }

            val projectedTotal = assembly.totalPayloadBytes + chunkLen
            if (projectedTotal > MAX_PACKET_BYTES) {
                inFlight.remove(key)
                return Result.Rejected("Reassembled packet exceeds MAX_PACKET_BYTES ($projectedTotal > $MAX_PACKET_BYTES)")
            }

            assembly.chunks[fragIndex] = chunk
            assembly.totalPayloadBytes = projectedTotal
            assembly.receivedCount++

            if (assembly.receivedCount < assembly.totalFrags) {
                return Result.Incomplete
            }

            inFlight.remove(key)
            val fullPayload = ByteArray(assembly.totalPayloadBytes)
            var offset = 0
            for (part in assembly.chunks) {
                if (part == null) return Result.Rejected("Missing chunk during assembly")
                System.arraycopy(part, 0, fullPayload, offset, part.size)
                offset += part.size
            }
            return Result.Complete(fullPayload)
        }
    }
}
