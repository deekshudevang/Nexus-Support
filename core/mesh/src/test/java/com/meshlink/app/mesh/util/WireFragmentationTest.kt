package com.meshlink.app.mesh.util

import com.meshlink.app.domain.model.MeshPacket
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WireFragmentationTest {

    @Test
    fun `payload fitting within MTU returns single unfragmented frame`() {
        val pkt = MeshPacket(
            messageId = "msg-short",
            senderId = "node-a",
            receiverId = "*",
            content = "OK",
            timestamp = 1_750_000_000_000L,
            type = MeshPacket.PacketType.CHAT
        ).toCompactBytes()
        val frames = WireFragmenter.fragment(pkt, maxFrameBytes = 180)
        assertEquals(1, frames.size)
        assertArrayEquals(pkt, frames.first())
    }

    @Test
    fun `out-of-order and duplicate fragments reassemble identically into valid MeshPacket`() {
        val originalPacket = MeshPacket(
            messageId = "550e8400-e29b-41d4-a716-446655440000",
            senderId = "node-a",
            receiverId = "node-b",
            content = "Medical checklist: " + "oxygen cylinder x2; ".repeat(25),
            timestamp = 1_750_000_123_000L,
            type = MeshPacket.PacketType.CHAT,
            senderName = "Medic 1"
        )
        val wireBytes = originalPacket.toCompactBytes()
        assertTrue(wireBytes.size > 180)

        val fragments = WireFragmenter.fragment(wireBytes, maxFrameBytes = 120, messageTag = 4242)
        assertTrue(fragments.size >= 4)
        assertTrue(fragments.all { it.size <= 120 && WireFragmenter.isFragmentFrame(it) })

        val reassembler = WireReassembler()
        // Reverse order + duplicate chunk #1
        assertEquals(WireReassembler.Result.Incomplete, reassembler.accept("ep-a", fragments.last()))
        assertEquals(WireReassembler.Result.Incomplete, reassembler.accept("ep-a", fragments[1]))
        assertEquals(WireReassembler.Result.Incomplete, reassembler.accept("ep-a", fragments[1]))
        for (i in (fragments.size - 2) downTo 1) {
            if (i != 1) {
                assertEquals(WireReassembler.Result.Incomplete, reassembler.accept("ep-a", fragments[i]))
            }
        }
        val finalRes = reassembler.accept("ep-a", fragments[0])
        assertTrue(finalRes is WireReassembler.Result.Complete)
        val reassembled = (finalRes as WireReassembler.Result.Complete).payload
        assertArrayEquals(wireBytes, reassembled)
        assertEquals(originalPacket, reassembled.toMeshPacket())
        assertEquals(0, reassembler.inFlightCount())
    }

    @Test
    fun `partial assembly expires on TTL and bounded capacity prevents OOM`() {
        var nowMs = 1_000L
        val reassembler = WireReassembler(clockMs = { nowMs }, maxInFlightMessages = 4, entryTtlMs = 5_000L)

        // Fill capacity with 5 incomplete distinct tags -> oldest evicted at max 4
        for (tag in 1..5) {
            val frags = WireFragmenter.fragment(ByteArray(300) { tag.toByte() }, maxFrameBytes = 120, messageTag = tag)
            assertEquals(WireReassembler.Result.Incomplete, reassembler.accept("ep-1", frags[0]))
        }
        assertEquals(4, reassembler.inFlightCount())

        // Advance clock beyond TTL -> sending another chunk purges stale assemblies first
        nowMs += 10_000L
        val fresh = WireFragmenter.fragment(ByteArray(300) { 0x77 }, maxFrameBytes = 120, messageTag = 99)
        assertEquals(WireReassembler.Result.Incomplete, reassembler.accept("ep-1", fresh[0]))
        assertEquals(1, reassembler.inFlightCount())

        // clearSource removes remaining partial state for disconnected endpoint
        reassembler.clearSource("ep-1")
        assertEquals(0, reassembler.inFlightCount())
    }

    @Test
    fun `corrupt header, mismatched totalFrags, and oversized reassembly are rejected`() {
        val reassembler = WireReassembler()
        assertTrue(reassembler.accept("ep-x", byteArrayOf(WIRE_MAGIC_BYTE, WIRE_FRAGMENT_V1_BYTE, 1)) is WireReassembler.Result.Rejected)

        val fA = WireFragmenter.fragment(ByteArray(250) { 0x11 }, maxFrameBytes = 120, messageTag = 77)
        val fB = WireFragmenter.fragment(ByteArray(400) { 0x22 }, maxFrameBytes = 120, messageTag = 77)
        assertEquals(WireReassembler.Result.Incomplete, reassembler.accept("ep-x", fA[0]))
        assertTrue(reassembler.accept("ep-x", fB[1]) is WireReassembler.Result.Rejected)

        // Two chunks whose summed payload exceeds MAX_PACKET_BYTES
        val giantHalf = ByteArray(MAX_PACKET_BYTES / 2 + 64) { 0x41 }
        val oversizeFrag0 = WireFragmenter.fragment(
            ByteArray(MAX_PACKET_BYTES) {
                0x41
            },
            maxFrameBytes = MAX_PACKET_BYTES / 2 + 20,
            messageTag = 88
        )
        assertEquals(2, oversizeFrag0.size)
        // Craft header with chunk exceeding MAX_PACKET_BYTES/2 + 64 on each half
        val crafted0 = oversizeFrag0[0].copyOf(WireFragmenter.HEADER_BYTES + giantHalf.size)
        val crafted1 = oversizeFrag0[1].copyOf(WireFragmenter.HEADER_BYTES + giantHalf.size)
        assertEquals(WireReassembler.Result.Incomplete, reassembler.accept("ep-y", crafted0))
        assertTrue(reassembler.accept("ep-y", crafted1) is WireReassembler.Result.Rejected)
    }
}
