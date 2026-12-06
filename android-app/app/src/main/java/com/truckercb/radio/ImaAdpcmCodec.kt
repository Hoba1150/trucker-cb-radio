package com.truckercb.radio

/**
 * Standard 4:1 IMA-ADPCM codec for ultra-lightweight 8 kHz voice streaming (32 kbps = 4 KB/s).
 * Includes predictor + stepIndex in every packet so packet loss never corrupts subsequent frames.
 */
object ImaAdpcmCodec {

    private val INDEX_TABLE = intArrayOf(
        -1, -1, -1, -1, 2, 4, 6, 8,
        -1, -1, -1, -1, 2, 4, 6, 8
    )

    private val STEP_TABLE = intArrayOf(
        7, 8, 9, 10, 11, 12, 13, 14, 16, 17,
        19, 21, 23, 25, 28, 31, 34, 37, 41, 45,
        50, 55, 60, 66, 73, 80, 88, 97, 107, 118,
        130, 143, 157, 173, 190, 209, 230, 253, 279, 307,
        337, 371, 408, 449, 494, 544, 598, 658, 724, 796,
        876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066,
        2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358,
        5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899,
        15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767
    )

    fun encode(pcm: ShortArray, count: Int, state: IntArray): ByteArray {
        var predictor = state[0]
        var index = state[1].coerceIn(0, 88)
        val outLen = 3 + (count + 1) / 2
        val out = ByteArray(outLen)

        // Header: 2-byte predictor (little-endian) + 1-byte stepIndex
        out[0] = (predictor and 0xFF).toByte()
        out[1] = ((predictor ushr 8) and 0xFF).toByte()
        out[2] = index.toByte()

        var outPos = 3
        var highNibble = false
        var packed = 0

        for (i in 0 until count) {
            val sample = pcm[i].toInt()
            var diff = sample - predictor
            var sign = 0
            if (diff < 0) {
                sign = 8
                diff = -diff
            }

            val step = STEP_TABLE[index]
            var delta = 0
            var vpdiff = step ushr 3

            if (diff >= step) {
                delta = delta or 4
                diff -= step
                vpdiff += step
            }
            if (diff >= (step ushr 1)) {
                delta = delta or 2
                diff -= (step ushr 1)
                vpdiff += (step ushr 1)
            }
            if (diff >= (step ushr 2)) {
                delta = delta or 1
                vpdiff += (step ushr 2)
            }

            predictor += if (sign != 0) -vpdiff else vpdiff
            predictor = predictor.coerceIn(-32768, 32767)

            val nibble = delta or sign
            index = (index + INDEX_TABLE[nibble]).coerceIn(0, 88)

            if (!highNibble) {
                packed = nibble and 0x0F
                highNibble = true
            } else {
                out[outPos++] = (packed or ((nibble and 0x0F) shl 4)).toByte()
                highNibble = false
            }
        }
        if (highNibble && outPos < out.size) {
            out[outPos] = packed.toByte()
        }

        state[0] = predictor
        state[1] = index
        return out
    }

    fun decode(packet: ByteArray, offset: Int, length: Int): ShortArray {
        if (length <= 3) return ShortArray(0)
        var predictor = ((packet[offset + 1].toInt() shl 8) or (packet[offset].toInt() and 0xFF)).toShort().toInt()
        var index = (packet[offset + 2].toInt() and 0xFF).coerceIn(0, 88)

        val dataBytes = length - 3
        val out = ShortArray(dataBytes * 2)
        var outIdx = 0

        for (i in 0 until dataBytes) {
            val b = packet[offset + 3 + i].toInt() and 0xFF
            for (shift in 0..4 step 4) {
                val nibble = (b ushr shift) and 0x0F
                val step = STEP_TABLE[index]
                var vpdiff = step ushr 3
                if ((nibble and 4) != 0) vpdiff += step
                if ((nibble and 2) != 0) vpdiff += (step ushr 1)
                if ((nibble and 1) != 0) vpdiff += (step ushr 2)

                predictor += if ((nibble and 8) != 0) -vpdiff else vpdiff
                predictor = predictor.coerceIn(-32768, 32767)
                index = (index + INDEX_TABLE[nibble]).coerceIn(0, 88)
                out[outIdx++] = predictor.toShort()
            }
        }
        return out
    }
}
