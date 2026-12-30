package com.nico.pixelprocam

/**
 * Lavora sui segmenti del file JPEG senza toccare i pixel (Kotlin puro, provabile anche su PC).
 *
 * Bitmap.compress() scrive un JPEG senza EXIF: ogni foto rielaborata perdeva data di scatto, modello, tempo, ISO e
 * obiettivo (tutti i dati nelle Ultra HDR, gran parte nelle altre). Qui il blocco EXIF originale della fotocamera
 * viene copiato per intero nel file nuovo e, se c'è una gain map Ultra HDR, viene corretto anche l'indice MPF.
 */
object JpegMetadataTools {

    private val EXIF_SIGNATURE = byteArrayOf(0x45, 0x78, 0x69, 0x66, 0x00, 0x00) // "Exif\0\0"
    private val MPF_SIGNATURE = byteArrayOf(0x4D, 0x50, 0x46, 0x00)              // "MPF\0"

    private const val TAG_IMAGE_WIDTH = 0x0100
    private const val TAG_IMAGE_LENGTH = 0x0101
    private const val TAG_ORIENTATION = 0x0112
    private const val TAG_EXIF_IFD = 0x8769
    private const val TAG_PIXEL_X = 0xA002
    private const val TAG_PIXEL_Y = 0xA003
    private const val TAG_MP_ENTRY = 0xB002

    private class Segment(val marker: Int, val start: Int, val payload: Int, val end: Int)

    /** Segmento APP1 EXIF completo (marker incluso) oppure null se il file non ne ha. */
    fun extractExifSegment(jpeg: ByteArray): ByteArray? {
        val seg = headerSegments(jpeg).firstOrNull { it.marker == 0xE1 && startsWith(jpeg, it.payload, EXIF_SIGNATURE) }
            ?: return null
        return jpeg.copyOfRange(seg.start, seg.end)
    }

    /**
     * Restituisce [processed] con dentro [exifSegment]. Se [pixelsAreUpright] l'orientamento diventa "normale" perché
     * la rotazione è già nei pixel. Ritorna null se qualcosa non torna: il chiamante tiene il file com'è.
     */
    fun withExif(
        processed: ByteArray,
        exifSegment: ByteArray,
        pixelsAreUpright: Boolean,
        width: Int,
        height: Int
    ): ByteArray? {
        return try {
            if (!isJpeg(processed) || exifSegment.size < 18) return null
            val segments = headerSegments(processed)
            if (segments.any { it.marker == 0xE1 && startsWith(processed, it.payload, EXIF_SIGNATURE) }) return null

            val exif = exifSegment.copyOf()
            if (!patchExif(exif, pixelsAreUpright, width, height)) return null

            // L'EXIF va subito dopo SOI: gli offset MPF sono relativi al segmento MPF, che scorre insieme alla gain map
            val out = ByteArray(processed.size + exif.size)
            System.arraycopy(processed, 0, out, 0, 2)
            System.arraycopy(exif, 0, out, 2, exif.size)
            System.arraycopy(processed, 2, out, 2 + exif.size, processed.size - 2)

            val mpf = segments.firstOrNull { it.marker == 0xE2 && startsWith(processed, it.payload, MPF_SIGNATURE) }
            if (mpf != null && !growPrimaryInMpf(out, mpf.payload + exif.size + MPF_SIGNATURE.size, exif.size)) return null
            out
        } catch (_: RuntimeException) {
            null
        }
    }

    /**
     * Dice a chi mostra la foto di specchiarla, sul posto e senza toccare i pixel. Falso se il file non ha l'indicazione
     * dell'orientamento: allora resta com'è.
     */
    fun mirror(jpeg: ByteArray): Boolean = try {
        val seg = headerSegments(jpeg).firstOrNull { it.marker == 0xE1 && startsWith(jpeg, it.payload, EXIF_SIGNATURE) }
        val tiff = (seg?.payload ?: 0) + EXIF_SIGNATURE.size
        val little = if (seg == null) null else isLittleEndian(jpeg, tiff)
        var done = false
        if (little != null) {
            val ifd0 = tiff + u32(jpeg, tiff + 4, little).toInt()
            for (i in 0 until u16(jpeg, ifd0, little)) {
                val e = ifd0 + 2 + i * 12
                if (u16(jpeg, e, little) != TAG_ORIENTATION) continue
                // 1-2, 3-4, 5-6 e 7-8 sono le stesse posizioni, una dritta e una a specchio
                val now = u16(jpeg, e + 8, little)
                if (now in 1..8) {
                    putNumber(jpeg, e, if (now % 2 == 1) now + 1 else now - 1, little)
                    done = true
                }
            }
        }
        done
    } catch (_: RuntimeException) {
        false
    }

    private fun isJpeg(b: ByteArray): Boolean = b.size > 4 && u8(b, 0) == 0xFF && u8(b, 1) == 0xD8

    private fun headerSegments(b: ByteArray): List<Segment> {
        val found = ArrayList<Segment>()
        if (!isJpeg(b)) return found
        var pos = 2
        while (pos + 4 <= b.size) {
            if (u8(b, pos) != 0xFF) break
            var m = pos
            while (m < b.size && u8(b, m) == 0xFF) m++
            if (m + 2 >= b.size) break
            val marker = u8(b, m)
            if (marker == 0xDA || marker == 0xD9) break
            val len = (u8(b, m + 1) shl 8) or u8(b, m + 2)
            val end = m + 1 + len
            if (len < 2 || end > b.size) break
            found.add(Segment(marker, pos, m + 3, end))
            pos = end
        }
        return found
    }

    private fun patchExif(exif: ByteArray, upright: Boolean, width: Int, height: Int): Boolean {
        val tiff = 4 + EXIF_SIGNATURE.size
        val little = isLittleEndian(exif, tiff) ?: return false
        val ifd0 = tiff + u32(exif, tiff + 4, little).toInt()
        val count = u16(exif, ifd0, little)
        var exifIfd = -1
        for (i in 0 until count) {
            val e = ifd0 + 2 + i * 12
            when (u16(exif, e, little)) {
                TAG_ORIENTATION -> if (upright) putNumber(exif, e, 1, little)
                TAG_IMAGE_WIDTH -> putNumber(exif, e, width, little)
                TAG_IMAGE_LENGTH -> putNumber(exif, e, height, little)
                TAG_EXIF_IFD -> exifIfd = tiff + u32(exif, e + 8, little).toInt()
            }
        }
        // La miniatura incorporata mostra la foto prima dell'elaborazione (e non ruotata): si scollega
        put32(exif, ifd0 + 2 + count * 12, 0L, little)

        if (exifIfd > 0 && exifIfd + 2 <= exif.size) {
            val n = u16(exif, exifIfd, little)
            for (i in 0 until n) {
                val e = exifIfd + 2 + i * 12
                if (e + 12 > exif.size) break
                when (u16(exif, e, little)) {
                    TAG_PIXEL_X -> putNumber(exif, e, width, little)
                    TAG_PIXEL_Y -> putNumber(exif, e, height, little)
                }
            }
        }
        return true
    }

    /** La prima immagine dell'indice MPF è cresciuta di [delta] byte: aggiorna la sua dimensione. */
    private fun growPrimaryInMpf(b: ByteArray, tiff: Int, delta: Int): Boolean {
        val little = isLittleEndian(b, tiff) ?: return false
        val ifd = tiff + u32(b, tiff + 4, little).toInt()
        val count = u16(b, ifd, little)
        for (i in 0 until count) {
            val e = ifd + 2 + i * 12
            if (u16(b, e, little) != TAG_MP_ENTRY) continue
            val primarySize = tiff + u32(b, e + 8, little).toInt() + 4
            put32(b, primarySize, u32(b, primarySize, little) + delta, little)
            return true
        }
        return false
    }

    private fun isLittleEndian(b: ByteArray, tiff: Int): Boolean? = when {
        u8(b, tiff) == 0x49 && u8(b, tiff + 1) == 0x49 -> true
        u8(b, tiff) == 0x4D && u8(b, tiff + 1) == 0x4D -> false
        else -> null
    }

    private fun putNumber(b: ByteArray, entry: Int, value: Int, little: Boolean) {
        when (u16(b, entry + 2, little)) {
            3 -> put16(b, entry + 8, value, little)
            4 -> put32(b, entry + 8, value.toLong(), little)
        }
    }

    private fun u8(b: ByteArray, i: Int): Int = b[i].toInt() and 0xFF

    private fun u16(b: ByteArray, i: Int, little: Boolean): Int =
        if (little) u8(b, i) or (u8(b, i + 1) shl 8) else (u8(b, i) shl 8) or u8(b, i + 1)

    private fun u32(b: ByteArray, i: Int, little: Boolean): Long {
        val hi = u16(b, if (little) i + 2 else i, little).toLong()
        val lo = u16(b, if (little) i else i + 2, little).toLong()
        return (hi shl 16) or lo
    }

    private fun put16(b: ByteArray, i: Int, v: Int, little: Boolean) {
        b[if (little) i else i + 1] = (v and 0xFF).toByte()
        b[if (little) i + 1 else i] = ((v shr 8) and 0xFF).toByte()
    }

    private fun put32(b: ByteArray, i: Int, v: Long, little: Boolean) {
        put16(b, if (little) i else i + 2, (v and 0xFFFF).toInt(), little)
        put16(b, if (little) i + 2 else i, ((v shr 16) and 0xFFFF).toInt(), little)
    }

    private fun startsWith(b: ByteArray, offset: Int, prefix: ByteArray): Boolean {
        if (offset + prefix.size > b.size) return false
        for (i in prefix.indices) if (b[offset + i] != prefix[i]) return false
        return true
    }
}
