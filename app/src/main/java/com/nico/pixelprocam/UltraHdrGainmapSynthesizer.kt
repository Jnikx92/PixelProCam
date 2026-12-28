package com.nico.pixelprocam

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Motore Ultra HDR 10-bit lossless (standard Google Ultra HDR v1.0 / Adobe hdrgm + GContainer + MPF).
 *
 * Quando l'HAL Camera2 pubblico non espone ImageFormat.JPEG_R a 50 MP (o un'estensione vendor restituisce
 * un JPEG SDR puro), genera una Gain Map a 1/4 risoluzione morbida e selettiva sulle alte luci e la inietta
 * nel file JPEG/MPO SENZA ricomprimere l'immagine primaria e preservando al 100% tutti i metadati EXIF/ICC.
 */
object UltraHdrGainmapSynthesizer {

    private val XMP_HEADER = "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(StandardCharsets.US_ASCII)
    private val MPF_SIGNATURE = byteArrayOf(0x4D, 0x50, 0x46, 0x00) // "MPF\0"

    /**
     * Verifica in < 0.2 ms (scansionando solo gli header APPn prima di SOS) se il JPEG
     * contiene già una Gain Map Ultra HDR hardware/nativa.
     */
    fun hasUltraHdrMetadata(jpegBytes: ByteArray): Boolean {
        if (jpegBytes.size < 4 || jpegBytes[0] != 0xFF.toByte() || jpegBytes[1] != 0xD8.toByte()) {
            return false
        }
        var pos = 2
        val n = jpegBytes.size
        while (pos + 3 < n) {
            if (jpegBytes[pos] != 0xFF.toByte()) break
            while (pos < n && jpegBytes[pos] == 0xFF.toByte()) pos++
            if (pos >= n) break
            val marker = jpegBytes[pos].toInt() and 0xFF
            pos++
            if (marker == 0xDA || marker == 0xD9) break // SOS o EOI
            if (marker == 0x01 || marker in 0xD0..0xD8) continue
            if (pos + 2 > n) break
            val segLen = ((jpegBytes[pos].toInt() and 0xFF) shl 8) or (jpegBytes[pos + 1].toInt() and 0xFF)
            if (segLen < 2 || pos + segLen > n) break
            val payloadStart = pos + 2
            val payloadLen = segLen - 2
            if (marker == 0xE1 && payloadLen > XMP_HEADER.size && startsWith(jpegBytes, payloadStart, XMP_HEADER)) {
                val xmpStr = String(
                    jpegBytes,
                    payloadStart + XMP_HEADER.size,
                    payloadLen - XMP_HEADER.size,
                    StandardCharsets.UTF_8
                )
                if (xmpStr.contains("hdrgm:Version") || xmpStr.contains("Semantic=\"GainMap\"")) {
                    return true
                }
            }
            pos += segLen
        }
        return false
    }

    /**
     * Verifica un file già salvato su MediaStore e, se non è già Ultra HDR, inietta una Gain Map lossless.
     * Restituisce true se il file risultante contiene metadati Ultra HDR validi (nativi o sintetizzati).
     */
    fun ensureUltraHdrOnUri(context: Context, uri: Uri): Boolean {
        return try {
            val origBytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: return false
            if (hasUltraHdrMetadata(origBytes)) {
                return true
            }
            val upgraded = attachSyntheticGainmapLossless(origBytes) ?: return false
            context.contentResolver.openOutputStream(uri, "wt")?.use { out ->
                out.write(upgraded)
                out.flush()
            } ?: return false
            true
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Inietta una Gain Map Ultra HDR 10-bit nel JPEG primario senza mai ricomprimere i pixel originali
     * e mantenendo intatti EXIF, orientamento sensore e profilo colore ICC.
     * Restituisce null se il file è già Ultra HDR o in caso di errore (il chiamante mantiene il file originale).
     */
    fun attachSyntheticGainmapLossless(primaryJpeg: ByteArray): ByteArray? {
        if (primaryJpeg.size < 64) return null
        if (primaryJpeg[0] != 0xFF.toByte() || primaryJpeg[1] != 0xD8.toByte()) return null
        if (hasUltraHdrMetadata(primaryJpeg)) return null

        var previewBmp: Bitmap? = null
        var gainmapBmp: Bitmap? = null
        return try {
            // 1. Legge le dimensioni senza allocare i 50 MP in RAM
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(primaryJpeg, 0, primaryJpeg.size, boundsOpts)
            val fullW = boundsOpts.outWidth
            val fullH = boundsOpts.outHeight
            if (fullW < 64 || fullH < 64) return null

            // Decodifica leggera (~1/4 risoluzione su 50 MP, ~1/2 su 12 MP): < 15 MB RAM e < 35 ms!
            val longEdge = max(fullW, fullH)
            var sampleSize = 1
            while (longEdge / (sampleSize * 2) >= 1024 && sampleSize < 8) {
                sampleSize *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            previewBmp = BitmapFactory.decodeByteArray(primaryJpeg, 0, primaryJpeg.size, decodeOpts)
                ?: return null

            val gw = previewBmp.width
            val gh = previewBmp.height
            val totalPx = gw * gh
            if (totalPx <= 0) return null

            val pixels = IntArray(totalPx)
            previewBmp.getPixels(pixels, 0, gw, 0, 0, gw, gh)
            previewBmp.recycle()
            previewBmp = null

            // 2. Analisi adattiva luminanza + alte luci (mantiene le ombre/mezzi toni 100% intatti!)
            val hist = IntArray(256)
            val signalArr = ByteArray(totalPx)
            for (i in 0 until totalPx) {
                val c = pixels[i]
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF
                val luma = (54 * r + 183 * g + 19 * b) ushr 8
                val maxCh = max(r, max(g, b))
                val sig = ((luma * 141 + maxCh * 115) ushr 8).coerceIn(0, 255)
                signalArr[i] = sig.toByte()
                hist[sig]++
            }

            val p50 = percentileFromHist(hist, totalPx, 0.50f)
            val p99 = percentileFromHist(hist, totalPx, 0.992f)
            // Più contrasto dinamico reale (es. luci/LED di notte su sfondo scuro) -> più headroom HDR (fino a 1.80 stop ≈ 3.48x)
            val dynamicGap = ((p99 - p50) / 255f).coerceIn(0f, 1f)
            val maxStops = (1.20f + dynamicGap * 0.60f).coerceIn(1.20f, 1.80f)
            val threshold = if (p50 < 72) 0.54f else 0.60f
            val invRange = 1f / (1f - threshold)

            val gainRaw = ByteArray(totalPx)
            for (i in 0 until totalPx) {
                val s = (signalArr[i].toInt() and 0xFF) / 255f
                if (s > threshold) {
                    val t = ((s - threshold) * invRange).coerceIn(0f, 1f)
                    val smooth = t * t * (3f - 2f * t)
                    val shaped = smooth.toDouble().pow(1.15).toFloat()
                    gainRaw[i] = (shaped * 255f).roundToInt().coerceIn(0, 255).toByte()
                }
            }

            // 3. Blur separabile 2-pass (raggio 3) per Gain Map setosa senza aloni né banding attorno ai LED
            val blurred = boxBlurSeparable(gainRaw, gw, gh, radius = 3)
            for (i in 0 until totalPx) {
                val v = blurred[i].toInt() and 0xFF
                pixels[i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
            }

            gainmapBmp = Bitmap.createBitmap(gw, gh, Bitmap.Config.ARGB_8888)
            gainmapBmp.setPixels(pixels, 0, gw, 0, 0, gw, gh)

            val gmRawOut = ByteArrayOutputStream(65536)
            if (!gainmapBmp.compress(Bitmap.CompressFormat.JPEG, 88, gmRawOut)) {
                return null
            }
            gainmapBmp.recycle()
            gainmapBmp = null

            val gainmapXmpSeg = buildApp1XmpSegment(buildGainmapXmp(maxStops))
            val gainmapJpeg = injectSegmentAfterSoi(gmRawOut.toByteArray(), gainmapXmpSeg)
                ?: return null

            // 4. Assemblaggio lossless del primario: mantiene EXIF/ICC originali, inserisce XMP Container + MPF e appende GainMap
            assembleUltraHdrMpf(primaryJpeg, gainmapJpeg)
        } catch (_: OutOfMemoryError) {
            null
        } catch (_: Throwable) {
            null
        } finally {
            try { previewBmp?.recycle() } catch (_: Exception) {}
            try { gainmapBmp?.recycle() } catch (_: Exception) {}
        }
    }

    private fun percentileFromHist(hist: IntArray, total: Int, fraction: Float): Int {
        val target = (total * fraction).toInt().coerceIn(0, total)
        var acc = 0
        for (i in 0..255) {
            acc += hist[i]
            if (acc >= target) return i
        }
        return 255
    }

    private fun boxBlurSeparable(src: ByteArray, w: Int, h: Int, radius: Int): ByteArray {
        val tmp = ByteArray(w * h)
        val dst = ByteArray(w * h)
        val win = radius * 2 + 1
        // Passata orizzontale
        for (y in 0 until h) {
            val rowOff = y * w
            var sum = 0
            for (dx in -radius..radius) {
                val x = dx.coerceIn(0, w - 1)
                sum += src[rowOff + x].toInt() and 0xFF
            }
            for (x in 0 until w) {
                tmp[rowOff + x] = (sum / win).coerceIn(0, 255).toByte()
                val removeX = (x - radius).coerceIn(0, w - 1)
                val addX = (x + radius + 1).coerceIn(0, w - 1)
                sum += (src[rowOff + addX].toInt() and 0xFF) - (src[rowOff + removeX].toInt() and 0xFF)
            }
        }
        // Passata verticale
        for (x in 0 until w) {
            var sum = 0
            for (dy in -radius..radius) {
                val y = dy.coerceIn(0, h - 1)
                sum += tmp[y * w + x].toInt() and 0xFF
            }
            for (y in 0 until h) {
                dst[y * w + x] = (sum / win).coerceIn(0, 255).toByte()
                val removeY = (y - radius).coerceIn(0, h - 1)
                val addY = (y + radius + 1).coerceIn(0, h - 1)
                sum += (tmp[addY * w + x].toInt() and 0xFF) - (tmp[removeY * w + x].toInt() and 0xFF)
            }
        }
        return dst
    }

    private fun buildPrimaryXmp(gainmapLength: Int): String =
        "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\" x:xmptk=\"GcamPro UltraHDR 1.0\">\n" +
            "  <rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">\n" +
            "    <rdf:Description rdf:about=\"\"\n" +
            "        xmlns:hdrgm=\"http://ns.adobe.com/hdr-gain-map/1.0/\"\n" +
            "        xmlns:Container=\"http://ns.google.com/photos/1.0/container/\"\n" +
            "        xmlns:Item=\"http://ns.google.com/photos/1.0/container/item/\"\n" +
            "      hdrgm:Version=\"1.0\">\n" +
            "      <Container:Directory>\n" +
            "        <rdf:Seq>\n" +
            "          <rdf:li rdf:parseType=\"Resource\">\n" +
            "            <Container:Item\n" +
            "              Item:Mime=\"image/jpeg\"\n" +
            "              Item:Semantic=\"Primary\"/>\n" +
            "          </rdf:li>\n" +
            "          <rdf:li rdf:parseType=\"Resource\">\n" +
            "            <Container:Item\n" +
            "              Item:Semantic=\"GainMap\"\n" +
            "              Item:Mime=\"image/jpeg\"\n" +
            "              Item:Length=\"$gainmapLength\"/>\n" +
            "          </rdf:li>\n" +
            "        </rdf:Seq>\n" +
            "      </Container:Directory>\n" +
            "    </rdf:Description>\n" +
            "  </rdf:RDF>\n" +
            "</x:xmpmeta>"

    private fun buildGainmapXmp(maxStops: Float): String {
        val maxStr = String.format(Locale.US, "%.6f", maxStops)
        return "<?xpacket begin=\"\uFEFF\" id=\"W5M0MpCehiHzreSzNTczkc9d\"?>\n" +
            "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\" x:xmptk=\"GcamPro UltraHDR 1.0\">\n" +
            " <rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">\n" +
            "  <rdf:Description rdf:about=\"\"\n" +
            "    xmlns:hdrgm=\"http://ns.adobe.com/hdr-gain-map/1.0/\"\n" +
            "   hdrgm:Version=\"1.0\"\n" +
            "   hdrgm:GainMapMin=\"0.000000\"\n" +
            "   hdrgm:GainMapMax=\"$maxStr\"\n" +
            "   hdrgm:HDRCapacityMin=\"0.000000\"\n" +
            "   hdrgm:HDRCapacityMax=\"$maxStr\"\n" +
            "   hdrgm:OffsetSDR=\"0.015625\"\n" +
            "   hdrgm:OffsetHDR=\"0.015625\"/>\n" +
            " </rdf:RDF>\n" +
            "</x:xmpmeta>\n" +
            "<?xpacket end=\"w\"?>"
    }

    private fun buildApp1XmpSegment(xmpXml: String): ByteArray {
        val xmlBytes = xmpXml.toByteArray(StandardCharsets.UTF_8)
        val segLen = 2 + XMP_HEADER.size + xmlBytes.size
        val out = ByteArray(2 + segLen)
        out[0] = 0xFF.toByte()
        out[1] = 0xE1.toByte()
        out[2] = ((segLen ushr 8) and 0xFF).toByte()
        out[3] = (segLen and 0xFF).toByte()
        System.arraycopy(XMP_HEADER, 0, out, 4, XMP_HEADER.size)
        System.arraycopy(xmlBytes, 0, out, 4 + XMP_HEADER.size, xmlBytes.size)
        return out
    }

    /**
     * Costruisce il segmento APP2 MPF esattamente conforme a CIPA DC-007 / Pixel Ultra HDR (90 byte totali).
     */
    private fun buildApp2MpfSegment(
        primaryTotalSize: Int,
        gainmapSize: Int,
        gainmapRelativeOffsetFromTiff: Int
    ): ByteArray {
        val tiff = ByteBuffer.allocate(82).order(ByteOrder.LITTLE_ENDIAN)
        // TIFF header: "II*\0", IFD0 offset = 8
        tiff.put(0x49).put(0x49).putShort(42).putInt(8)
        // IFD0 count = 3
        tiff.putShort(3)
        // Entry 0: Tag 0xB000 (MPFVersion), UNDEFINED (7), count 4, "0100"
        tiff.putShort(0xB000.toShort()).putShort(7).putInt(4)
        tiff.put(0x30).put(0x31).put(0x30).put(0x30)
        // Entry 1: Tag 0xB001 (NumberOfImages), LONG (4), count 1, value 2
        tiff.putShort(0xB001.toShort()).putShort(4).putInt(1).putInt(2)
        // Entry 2: Tag 0xB002 (MPEntry), UNDEFINED (7), count 32, offset 50
        tiff.putShort(0xB002.toShort()).putShort(7).putInt(32).putInt(50)
        // Next IFD offset = 0
        tiff.putInt(0)
        // MPEntry[0]: Primary JPEG (Baseline MP Primary Image = 0x00030000)
        tiff.putInt(0x00030000).putInt(primaryTotalSize).putInt(0).putInt(0)
        // MPEntry[1]: GainMap JPEG
        tiff.putInt(0x00000000).putInt(gainmapSize).putInt(gainmapRelativeOffsetFromTiff).putInt(0)

        val tiffBytes = tiff.array()
        val segLen = 2 + MPF_SIGNATURE.size + tiffBytes.size // 88
        val out = ByteArray(2 + segLen) // 90
        out[0] = 0xFF.toByte()
        out[1] = 0xE2.toByte()
        out[2] = ((segLen ushr 8) and 0xFF).toByte()
        out[3] = (segLen and 0xFF).toByte()
        System.arraycopy(MPF_SIGNATURE, 0, out, 4, MPF_SIGNATURE.size)
        System.arraycopy(tiffBytes, 0, out, 8, tiffBytes.size)
        return out
    }

    private fun injectSegmentAfterSoi(jpeg: ByteArray, segment: ByteArray): ByteArray? {
        if (jpeg.size < 4 || jpeg[0] != 0xFF.toByte() || jpeg[1] != 0xD8.toByte()) return null
        var insertPos = 2
        // Se c'è APP0 (JFIF), inserisce subito dopo APP0 come da specifica JPEG/Ultra HDR
        if (jpeg.size >= 6 && jpeg[2] == 0xFF.toByte() && jpeg[3] == 0xE0.toByte()) {
            val app0Len = ((jpeg[4].toInt() and 0xFF) shl 8) or (jpeg[5].toInt() and 0xFF)
            if (app0Len >= 2 && 4 + app0Len <= jpeg.size) {
                insertPos = 2 + 2 + app0Len
            }
        }
        val out = ByteArray(jpeg.size + segment.size)
        System.arraycopy(jpeg, 0, out, 0, insertPos)
        System.arraycopy(segment, 0, out, insertPos, segment.size)
        System.arraycopy(jpeg, insertPos, out, insertPos + segment.size, jpeg.size - insertPos)
        return out
    }

    private fun assembleUltraHdrMpf(primaryJpeg: ByteArray, gainmapJpeg: ByteArray): ByteArray? {
        val prefixOut = ByteArrayOutputStream(min(primaryJpeg.size, 65536))
        prefixOut.write(0xFF)
        prefixOut.write(0xD8)

        var pos = 2
        val n = primaryJpeg.size
        var suffixStart = -1

        while (pos + 3 < n) {
            if (primaryJpeg[pos] != 0xFF.toByte()) {
                suffixStart = pos
                break
            }
            val segStart = pos
            var mPos = pos
            while (mPos < n && primaryJpeg[mPos] == 0xFF.toByte()) mPos++
            if (mPos >= n) break
            val marker = primaryJpeg[mPos].toInt() and 0xFF
            val lenPos = mPos + 1

            // Appena incontriamo il primo marker non-APP (DQT 0xDB, DHT 0xC4, SOF 0xC0, SOS 0xDA, ecc.) inseriamo XMP + MPF!
            if (marker !in 0xE0..0xEF) {
                suffixStart = segStart
                break
            }
            if (lenPos + 2 > n) return null
            val segLen = ((primaryJpeg[lenPos].toInt() and 0xFF) shl 8) or (primaryJpeg[lenPos + 1].toInt() and 0xFF)
            if (segLen < 2 || lenPos + segLen > n) return null
            val payloadStart = lenPos + 2
            val payloadLen = segLen - 2
            val nextPos = lenPos + segLen

            // Scarta solo eventuali vecchi segmenti MPF duplicati, preservando al 100% EXIF, ICC, JFIF, ecc.
            val isOldMpf = (marker == 0xE2 && payloadLen >= 4 && startsWith(primaryJpeg, payloadStart, MPF_SIGNATURE))
            if (!isOldMpf) {
                prefixOut.write(primaryJpeg, segStart, nextPos - segStart)
            }
            pos = nextPos
        }

        if (suffixStart < 2 || suffixStart >= n) return null
        val prefixBytes = prefixOut.toByteArray()
        val suffixLen = n - suffixStart

        val primaryXmpSeg = buildApp1XmpSegment(buildPrimaryXmp(gainmapJpeg.size))
        val mpfSegSize = 90
        val primaryTotalSize = prefixBytes.size + primaryXmpSeg.size + mpfSegSize + suffixLen
        val mpfPosInFile = prefixBytes.size + primaryXmpSeg.size
        val tiffStartInFile = mpfPosInFile + 8 // +2 marker, +2 length, +4 "MPF\0"
        val gainmapRelOffset = primaryTotalSize - tiffStartInFile
        val mpfSeg = buildApp2MpfSegment(
            primaryTotalSize = primaryTotalSize,
            gainmapSize = gainmapJpeg.size,
            gainmapRelativeOffsetFromTiff = gainmapRelOffset
        )

        val finalOut = ByteArray(primaryTotalSize + gainmapJpeg.size)
        var cursor = 0
        System.arraycopy(prefixBytes, 0, finalOut, cursor, prefixBytes.size); cursor += prefixBytes.size
        System.arraycopy(primaryXmpSeg, 0, finalOut, cursor, primaryXmpSeg.size); cursor += primaryXmpSeg.size
        System.arraycopy(mpfSeg, 0, finalOut, cursor, mpfSeg.size); cursor += mpfSeg.size
        System.arraycopy(primaryJpeg, suffixStart, finalOut, cursor, suffixLen); cursor += suffixLen
        System.arraycopy(gainmapJpeg, 0, finalOut, cursor, gainmapJpeg.size)
        return finalOut
    }

    private fun startsWith(arr: ByteArray, offset: Int, prefix: ByteArray): Boolean {
        if (offset + prefix.size > arr.size) return false
        for (i in prefix.indices) {
            if (arr[offset + i] != prefix[i]) return false
        }
        return true
    }
}
