package com.meshlink.app.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.meshlink.app.R
import com.meshlink.app.crypto.session.HandshakeManager

/**
 * Hard-to-miss Peer Verification modal supporting both Short Authentication String (SAS)
 * and offline scannable QR verification payload (`meshlink://v1?id=...&sas=...&fp=...`).
 */
@Composable
fun VerifyPeerDialog(
    peerName: String,
    peerId: String,
    sasCode: String,
    keyFingerprint: String,
    onDismiss: () -> Unit,
    onConfirmVerified: () -> Unit
) {
    val context = LocalContext.current
    val qrPayload = remember(peerId, sasCode, keyFingerprint) {
        HandshakeManager.buildVerificationQrPayload(peerId, sasCode, keyFingerprint)
    }
    val qrMatrix = remember(qrPayload) {
        QrV4LowMatrix.encode(qrPayload)
    }

    var enteredCode by remember(peerId) { mutableStateOf("") }
    var mismatchError by remember(peerId) { mutableStateOf<String?>(null) }
    var copiedNotice by remember(peerId) { mutableStateOf(false) }
    val mismatchErrorText = stringResource(R.string.verify_mismatch_error)

    val formattedSas = remember(sasCode) {
        val clean = sasCode.filter { it.isDigit() }
        if (clean.length == 6) "${clean.substring(0, 3)} ${clean.substring(3, 6)}" else sasCode
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Default.QrCode2,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
        },
        title = {
            Text(
                text = stringResource(R.string.verify_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = stringResource(R.string.verify_banner_msg, peerName, peerId.take(10)),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }

                // Scannable QR Code with crisp white quiet zone
                val qrCd = stringResource(R.string.verify_qr_cd, peerName)
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Color.White,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Box(
                        modifier = Modifier
                            .padding(12.dp)
                            .semantics {
                                contentDescription = qrCd
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Canvas(modifier = Modifier.size(120.dp)) {
                            val n = qrMatrix.size
                            val cell = size.width / n
                            drawRect(color = Color.White, size = size)
                            for (r in 0 until n) {
                                for (c in 0 until n) {
                                    if (qrMatrix[r][c]) {
                                        drawRect(
                                            color = Color.Black,
                                            topLeft = Offset(c * cell, r * cell),
                                            size = Size(cell + 0.35f, cell + 0.35f)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // 6-digit SAS display + SHA-256 fingerprint
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.verify_sas_heading),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = formattedSas,
                            style = MaterialTheme.typography.headlineMedium,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        if (keyFingerprint.isNotBlank()) {
                            Text(
                                text = stringResource(R.string.verify_key_fingerprint, keyFingerprint),
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center
                            )
                        }
                        Spacer(modifier = Modifier.height(2.dp))
                        val clipLabel = stringResource(R.string.verify_clipboard_label)
                        OutlinedButton(
                            onClick = {
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                clipboard?.setPrimaryClip(ClipData.newPlainText(clipLabel, qrPayload))
                                copiedNotice = true
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                if (copiedNotice) {
                                    stringResource(R.string.verify_copied_uri)
                                } else {
                                    stringResource(R.string.verify_copy_code)
                                }
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = enteredCode,
                    onValueChange = {
                        enteredCode = it
                        mismatchError = null
                    },
                    label = { Text(stringResource(R.string.verify_input_label)) },
                    placeholder = { Text(stringResource(R.string.verify_input_placeholder, formattedSas)) },
                    isError = mismatchError != null,
                    supportingText = mismatchError?.let { msg -> { Text(msg, color = MaterialTheme.colorScheme.error) } },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val trimmed = enteredCode.trim()
                    if (trimmed.isNotEmpty() && !HandshakeManager.matchesVerificationInput(
                            input = trimmed,
                            expectedSas = sasCode,
                            expectedDeviceId = peerId,
                            expectedFingerprint = keyFingerprint
                        )
                    ) {
                        mismatchError = mismatchErrorText
                    } else {
                        onConfirmVerified()
                    }
                },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
                Icon(Icons.Default.VerifiedUser, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.verify_confirm_btn))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
                Text(stringResource(R.string.common_cancel))
            }
        },
        containerColor = MaterialTheme.colorScheme.surface,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurface
    )
}

/**
 * Pure-Kotlin ISO-18004 QR Version 4-L (33x33, single 80+20 Reed-Solomon block) byte encoder.
 * Encodes up to 78 UTF-8 bytes deterministically without third-party QR dependencies.
 */
internal object QrV4LowMatrix {
    private const val SIZE = 33
    private const val DATA_CODEWORDS = 80
    private const val EC_CODEWORDS = 20

    // Version 4-L, Mask 0: EC=01, Mask=000 -> format bits 111011111000100
    private const val FORMAT_BITS = 0b111011111000100

    private val GF_EXP = IntArray(512)
    private val GF_LOG = IntArray(256)

    init {
        var x = 1
        for (i in 0 until 255) {
            GF_EXP[i] = x
            GF_LOG[x] = i
            x = x shl 1
            if ((x and 0x100) != 0) x = x xor 0x11D
        }
        for (i in 255 until 512) {
            GF_EXP[i] = GF_EXP[i - 255]
        }
    }

    fun encode(text: String): Array<BooleanArray> {
        val raw = text.toByteArray(Charsets.UTF_8).let {
            if (it.size > 78) it.copyOf(78) else it
        }
        val bits = ArrayList<Int>(DATA_CODEWORDS * 8)
        fun pushBits(value: Int, count: Int) {
            for (shift in (count - 1) downTo 0) {
                bits.add((value ushr shift) and 1)
            }
        }

        // Mode 0100 (Byte), Char count (8 bits for V1-V9)
        pushBits(0b0100, 4)
        pushBits(raw.size, 8)
        for (b in raw) {
            pushBits(b.toInt() and 0xFF, 8)
        }
        val maxBits = DATA_CODEWORDS * 8
        val termLen = minOf(4, maxBits - bits.size)
        pushBits(0, termLen)
        while (bits.size % 8 != 0) bits.add(0)

        val data = IntArray(DATA_CODEWORDS)
        var byteIdx = 0
        var i = 0
        while (i < bits.size && byteIdx < DATA_CODEWORDS) {
            var v = 0
            for (k in 0 until 8) v = (v shl 1) or bits[i + k]
            data[byteIdx++] = v
            i += 8
        }
        var padToggle = true
        while (byteIdx < DATA_CODEWORDS) {
            data[byteIdx++] = if (padToggle) 0xEC else 0x11
            padToggle = !padToggle
        }

        val ec = reedSolomon(data, EC_CODEWORDS)
        val fullBytes = IntArray(DATA_CODEWORDS + EC_CODEWORDS)
        System.arraycopy(data, 0, fullBytes, 0, DATA_CODEWORDS)
        System.arraycopy(ec, 0, fullBytes, DATA_CODEWORDS, EC_CODEWORDS)

        val grid = Array(SIZE) { BooleanArray(SIZE) }
        val reserved = Array(SIZE) { BooleanArray(SIZE) }

        fun placeFinder(r0: Int, c0: Int) {
            for (r in -1..7) {
                for (c in -1..7) {
                    val rr = r0 + r
                    val cc = c0 + c
                    if (rr !in 0 until SIZE || cc !in 0 until SIZE) continue
                    reserved[rr][cc] = true
                    grid[rr][cc] = r in 0..6 && c in 0..6 && (
                        r == 0 || r == 6 || c == 0 || c == 6 || (r in 2..4 && c in 2..4)
                        )
                }
            }
        }
        placeFinder(0, 0)
        placeFinder(0, SIZE - 7)
        placeFinder(SIZE - 7, 0)

        // Version 4 alignment pattern at (26, 26)
        for (r in -2..2) {
            for (c in -2..2) {
                val rr = 26 + r
                val cc = 26 + c
                reserved[rr][cc] = true
                grid[rr][cc] = kotlin.math.max(kotlin.math.abs(r), kotlin.math.abs(c)) != 1
            }
        }

        // Timing patterns
        for (p in 8 until SIZE - 8) {
            val dark = (p % 2 == 0)
            reserved[6][p] = true
            grid[6][p] = dark
            reserved[p][6] = true
            grid[p][6] = dark
        }

        // Dark module & reserve format strips
        reserved[SIZE - 8][8] = true
        grid[SIZE - 8][8] = true
        for (k in 0..8) {
            if (k != 6) {
                reserved[8][k] = true
                reserved[k][8] = true
            }
        }
        for (k in 0..7) {
            reserved[8][SIZE - 1 - k] = true
            reserved[SIZE - 1 - k][8] = true
        }

        // Zig-zag bit placement with Mask 0 ((r + c) % 2 == 0)
        val totalBits = fullBytes.size * 8
        var bitCursor = 0
        var col = SIZE - 1
        var upward = true
        while (col > 0) {
            if (col == 6) col--
            val rows = if (upward) (SIZE - 1 downTo 0) else (0 until SIZE)
            for (row in rows) {
                for (dx in 0..1) {
                    val cc = col - dx
                    if (!reserved[row][cc]) {
                        val rawBit = if (bitCursor < totalBits) {
                            (fullBytes[bitCursor ushr 3] ushr (7 - (bitCursor and 7))) and 1
                        } else {
                            0
                        }
                        bitCursor++
                        val masked = if ((row + cc) % 2 == 0) rawBit xor 1 else rawBit
                        grid[row][cc] = (masked == 1)
                    }
                }
            }
            col -= 2
            upward = !upward
        }

        // Write 15-bit Format Information around finders
        for (k in 0..5) {
            val b = ((FORMAT_BITS ushr (14 - k)) and 1) == 1
            grid[8][k] = b
            grid[SIZE - 1 - k][8] = b
        }
        val b6 = ((FORMAT_BITS ushr 8) and 1) == 1
        grid[8][7] = b6
        grid[SIZE - 7][8] = b6
        val b7 = ((FORMAT_BITS ushr 7) and 1) == 1
        grid[8][8] = b7
        grid[8][SIZE - 8] = b7
        val b8 = ((FORMAT_BITS ushr 6) and 1) == 1
        grid[7][8] = b8
        grid[8][SIZE - 7] = b8
        for (k in 9..14) {
            val b = ((FORMAT_BITS ushr (14 - k)) and 1) == 1
            grid[14 - k][8] = b
            grid[8][SIZE - 15 + k] = b
        }
        return grid
    }

    private fun reedSolomon(data: IntArray, ecCount: Int): IntArray {
        var gen = intArrayOf(1)
        for (i in 0 until ecCount) {
            val factor = intArrayOf(1, GF_EXP[i])
            val next = IntArray(gen.size + 1)
            for (a in gen.indices) {
                for (b in factor.indices) {
                    next[a + b] = next[a + b] xor gfMul(gen[a], factor[b])
                }
            }
            gen = next
        }
        val ec = IntArray(ecCount)
        for (d in data) {
            val factor = d xor ec[0]
            System.arraycopy(ec, 1, ec, 0, ecCount - 1)
            ec[ecCount - 1] = 0
            if (factor != 0) {
                for (j in 0 until ecCount) {
                    ec[j] = ec[j] xor gfMul(gen[j + 1], factor)
                }
            }
        }
        return ec
    }

    private fun gfMul(a: Int, b: Int): Int {
        if (a == 0 || b == 0) return 0
        return GF_EXP[(GF_LOG[a] + GF_LOG[b]) % 255]
    }
}
