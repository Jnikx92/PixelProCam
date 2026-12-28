package com.nico.pixelprocam

import android.os.Build
import android.util.SizeF
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

enum class Pixel11DeviceFamily {
    PIXEL_8,
    PIXEL_8A,
    PIXEL_8_PRO,
    PIXEL_9A,
    PIXEL_9_PRO,
    PIXEL_9_PRO_XL,
    PIXEL_10,
    PIXEL_10_PRO,
    PIXEL_10_PRO_XL,
    PIXEL_11,
    PIXEL_11_PRO,
    PIXEL_11_PRO_XL,
    ONEPLUS_13R,
    ONEPLUS_ACE_5,
    XIAOMI_13T_PRO,
    AUTO_HARDWARE
}

data class PixelLensSpec(
    val shortName: String,
    val displayName: String,
    val nominalZoom: Float,
    val focal35mmEq: Int,
    val aperture: Float,
    val megapixelsLabel: String,
    val maxMegapixels: Int,
    val hasOis: Boolean,
    val hasAutofocus: Boolean,
    val supportsMacro: Boolean,
    val maxVideoFps: Int,
    val sensorName: String = ""
)

data class Pixel11LensProfile(
    val family: Pixel11DeviceFamily,
    val modelDisplayName: String,
    val ultrawide: PixelLensSpec,
    val wide: PixelLensSpec,
    val telephoto: PixelLensSpec?,
    val front: PixelLensSpec,
    val rearHighResMpValue: Int,
    val rearHighResLabel: String,
    val frontMpLabel: String,
    val macroOnWideLens: Boolean,
    val nativeSuperZoomMax: Float,
    val midTelePresetZoom: Float? = null,
    val supports8kVideo: Boolean = true,
    val frontSupports4kVideo: Boolean = true,
    val macroSpec: PixelLensSpec? = null,
    val rearStandardMpValue: Int = 12,
    val rearStandardLabel: String = "12 MP"
) {
    val hasTelephoto: Boolean get() = telephoto != null
    val rearLensCount: Int get() = if (hasTelephoto) 3 else 2
}

object Pixel11LensCatalog {

    // Google Pixel 8 (shiba) — Doppia posteriore: 50 MP Wide OIS + 12 MP UW 0.5x AF/Macro + 10.5 MP Front
    private val pixel8Profile = Pixel11LensProfile(
        family = Pixel11DeviceFamily.PIXEL_8,
        modelDisplayName = "Pixel 8",
        ultrawide = PixelLensSpec(
            shortName = "UW",
            displayName = "Ultra-grandangolare (0.5x)",
            nominalZoom = 0.5f,
            focal35mmEq = 12,
            aperture = 2.2f,
            megapixelsLabel = "12 MP",
            maxMegapixels = 12,
            hasOis = false,
            hasAutofocus = true,
            supportsMacro = true,
            maxVideoFps = 60
        ),
        wide = PixelLensSpec(
            shortName = "1x",
            displayName = "Grandangolo principale (1x)",
            nominalZoom = 1.0f,
            focal35mmEq = 25,
            aperture = 1.68f,
            megapixelsLabel = "50 MP",
            maxMegapixels = 50,
            hasOis = true,
            hasAutofocus = true,
            supportsMacro = false,
            maxVideoFps = 60
        ),
        telephoto = null,
        front = PixelLensSpec(
            shortName = "Front",
            displayName = "Selfie (10.5 MP)",
            nominalZoom = 0.7f,
            focal35mmEq = 20,
            aperture = 2.2f,
            megapixelsLabel = "10.5 MP",
            maxMegapixels = 11,
            hasOis = false,
            hasAutofocus = false,
            supportsMacro = false,
            maxVideoFps = 60
        ),
        rearHighResMpValue = 50,
        rearHighResLabel = "50 MP",
        frontMpLabel = "10.5 MP",
        macroOnWideLens = false,
        nativeSuperZoomMax = 30.0f
    )

    // Google Pixel 8a (akita: GKV4X Global/EU, G6GPR US, G8HHN mmWave, G576D JP) — Tensor G3
    // Main: 64 MP Sony IMX787 (Quad Bayer 16 MP nativi, 1/1.73", 26mm, f/1.89, OIS, Quad PD AF, 4K60)
    // UW: 13 MP Sony IMX712 (0.5x, 120°, 14mm, f/2.2, FF, max 4K30) | Front: 13 MP Sony IMX712 (96.5°, f/2.2, FF, max 4K30)
    private val pixel8aProfile = Pixel11LensProfile(
        family = Pixel11DeviceFamily.PIXEL_8A,
        modelDisplayName = "Pixel 8a",
        ultrawide = PixelLensSpec(
            shortName = "UW",
            displayName = "Ultra-grandangolare (0.5x)",
            nominalZoom = 0.5f,
            focal35mmEq = 14,
            aperture = 2.2f,
            megapixelsLabel = "13 MP",
            maxMegapixels = 13,
            hasOis = false,
            hasAutofocus = false,
            supportsMacro = false,
            maxVideoFps = 30,
            sensorName = "Sony IMX712 120°"
        ),
        wide = PixelLensSpec(
            shortName = "1x",
            displayName = "Grandangolo principale (1x)",
            nominalZoom = 1.0f,
            focal35mmEq = 26,
            aperture = 1.89f,
            megapixelsLabel = "64 MP",
            maxMegapixels = 64,
            hasOis = true,
            hasAutofocus = true,
            supportsMacro = true,
            maxVideoFps = 60,
            sensorName = "Sony IMX787"
        ),
        telephoto = null,
        front = PixelLensSpec(
            shortName = "Front",
            displayName = "Selfie (13 MP FF)",
            nominalZoom = 0.7f,
            focal35mmEq = 20,
            aperture = 2.2f,
            megapixelsLabel = "13 MP",
            maxMegapixels = 13,
            hasOis = false,
            hasAutofocus = false,
            supportsMacro = false,
            maxVideoFps = 30,
            sensorName = "Sony IMX712"
        ),
        rearHighResMpValue = 64,
        rearHighResLabel = "64 MP",
        frontMpLabel = "13 MP",
        macroOnWideLens = true,
        nativeSuperZoomMax = 16.0f,
        supports8kVideo = false,
        frontSupports4kVideo = true,
        rearStandardMpValue = 16,
        rearStandardLabel = "16 MP"
    )

    // Google Pixel 8 Pro (husky) — Tripla posteriore: 50 MP Wide OIS + 48 MP UW 0.5x AF/Macro + 48 MP 5x OIS + 10.5 MP Front AF
    private val pixel8ProProfile = Pixel11LensProfile(
        family = Pixel11DeviceFamily.PIXEL_8_PRO,
        modelDisplayName = "Pixel 8 Pro",
        ultrawide = PixelLensSpec(
            shortName = "UW",
            displayName = "Ultra-grandangolare (0.5x)",
            nominalZoom = 0.5f,
            focal35mmEq = 12,
            aperture = 1.95f,
            megapixelsLabel = "48 MP",
            maxMegapixels = 48,
            hasOis = false,
            hasAutofocus = true,
            supportsMacro = true,
            maxVideoFps = 60
        ),
        wide = PixelLensSpec(
            shortName = "1x",
            displayName = "Grandangolo principale (1x)",
            nominalZoom = 1.0f,
            focal35mmEq = 25,
            aperture = 1.68f,
            megapixelsLabel = "50 MP",
            maxMegapixels = 50,
            hasOis = true,
            hasAutofocus = true,
            supportsMacro = false,
            maxVideoFps = 60
        ),
        telephoto = PixelLensSpec(
            shortName = "5x",
            displayName = "Teleobiettivo (5x)",
            nominalZoom = 5.0f,
            focal35mmEq = 113,
            aperture = 2.8f,
            megapixelsLabel = "48 MP",
            maxMegapixels = 48,
            hasOis = true,
            hasAutofocus = true,
            supportsMacro = false,
            maxVideoFps = 60
        ),
        front = PixelLensSpec(
            shortName = "Front",
            displayName = "Selfie (10.5 MP AF)",
            nominalZoom = 0.7f,
            focal35mmEq = 20,
            aperture = 2.2f,
            megapixelsLabel = "10.5 MP",
            maxMegapixels = 11,
            hasOis = false,
            hasAutofocus = true,
            supportsMacro = false,
            maxVideoFps = 60
        ),
        rearHighResMpValue = 50,
        rearHighResLabel = "50 MP",
        frontMpLabel = "10.5 MP",
        macroOnWideLens = false,
        nativeSuperZoomMax = 120.0f
    )

    // Google Pixel 9a (tegu) — Doppia posteriore: 48 MP Wide OIS/Macro + 13 MP UW 0.5x FF + 13 MP Front (4K30)
    private val pixel9aProfile = Pixel11LensProfile(
        family = Pixel11DeviceFamily.PIXEL_9A,
        modelDisplayName = "Pixel 9a",
        ultrawide = PixelLensSpec(
            shortName = "UW",
            displayName = "Ultra-grandangolare (0.5x)",
            nominalZoom = 0.5f,
            focal35mmEq = 14,
            aperture = 2.2f,
            megapixelsLabel = "13 MP",
            maxMegapixels = 13,
            hasOis = false,
            hasAutofocus = false,
            supportsMacro = false,
            maxVideoFps = 30
        ),
        wide = PixelLensSpec(
            shortName = "1x",
            displayName = "Grandangolo principale (1x)",
            nominalZoom = 1.0f,
            focal35mmEq = 25,
            aperture = 1.7f,
            megapixelsLabel = "48 MP",
            maxMegapixels = 48,
            hasOis = true,
            hasAutofocus = true,
            supportsMacro = true,
            maxVideoFps = 60
        ),
        telephoto = null,
        front = PixelLensSpec(
            shortName = "Front",
            displayName = "Selfie (13 MP)",
            nominalZoom = 0.7f,
            focal35mmEq = 20,
            aperture = 2.2f,
            megapixelsLabel = "13 MP",
            maxMegapixels = 13,
            hasOis = false,
            hasAutofocus = false,
            supportsMacro = false,
            maxVideoFps = 30
        ),
        rearHighResMpValue = 48,
        rearHighResLabel = "48 MP",
        frontMpLabel = "13 MP",
        macroOnWideLens = true,
        nativeSuperZoomMax = 30.0f
    )

    // Google Pixel 9 Pro (caiman) & Pixel 9 Pro XL (komodo) — Tripla Pro + 42 MP Front AF
    private fun buildPixel9ProProfile(isXl: Boolean): Pixel11LensProfile = Pixel11LensProfile(
        family = if (isXl) Pixel11DeviceFamily.PIXEL_9_PRO_XL else Pixel11DeviceFamily.PIXEL_9_PRO,
        modelDisplayName = if (isXl) "Pixel 9 Pro XL" else "Pixel 9 Pro",
        ultrawide = PixelLensSpec(
            shortName = "UW",
            displayName = "Ultra-grandangolare (0.5x)",
            nominalZoom = 0.5f,
            focal35mmEq = 13,
            aperture = 1.7f,
            megapixelsLabel = "48 MP",
            maxMegapixels = 48,
            hasOis = false,
            hasAutofocus = true,
            supportsMacro = true,
            maxVideoFps = 60
        ),
        wide = PixelLensSpec(
            shortName = "1x",
            displayName = "Grandangolo principale (1x)",
            nominalZoom = 1.0f,
            focal35mmEq = 24,
            aperture = 1.68f,
            megapixelsLabel = "50 MP",
            maxMegapixels = 50,
            hasOis = true,
            hasAutofocus = true,
            supportsMacro = false,
            maxVideoFps = 60
        ),
        telephoto = PixelLensSpec(
            shortName = "5x",
            displayName = "Teleobiettivo (5x)",
            nominalZoom = 5.0f,
            focal35mmEq = 113,
            aperture = 2.8f,
            megapixelsLabel = "48 MP",
            maxMegapixels = 48,
            hasOis = true,
            hasAutofocus = true,
            supportsMacro = false,
            maxVideoFps = 60
        ),
        front = PixelLensSpec(
            shortName = "Front",
            displayName = "Selfie (42 MP AF)",
            nominalZoom = 0.7f,
            focal35mmEq = 18,
            aperture = 2.2f,
            megapixelsLabel = "42 MP",
            maxMegapixels = 42,
            hasOis = false,
            hasAutofocus = true,
            supportsMacro = false,
            maxVideoFps = 60
        ),
        rearHighResMpValue = 50,
        rearHighResLabel = "50 MP",
        frontMpLabel = "42 MP",
        macroOnWideLens = false,
        nativeSuperZoomMax = 120.0f
    )

    // Google Pixel 10 (frankel) — Tripla posteriore: 48 MP Wide OIS/Macro + 13 MP UW 0.6x FF + 10.8 MP 5x OIS + 10.5 MP Front AF
    private val pixel10BaseProfile = Pixel11LensProfile(
        family = Pixel11DeviceFamily.PIXEL_10,
        modelDisplayName = "Pixel 10",
        ultrawide = PixelLensSpec(
            shortName = "UW",
            displayName = "Ultra-grandangolare (0.6x)",
            nominalZoom = 0.6f,
            focal35mmEq = 14,
            aperture = 2.2f,
            megapixelsLabel = "13 MP",
            maxMegapixels = 13,
            hasOis = false,
            hasAutofocus = false,
            supportsMacro = false,
            maxVideoFps = 30
        ),
        wide = PixelLensSpec(
            shortName = "1x",
            displayName = "Grandangolo principale (1x)",
            nominalZoom = 1.0f,
            focal35mmEq = 24,
            aperture = 1.7f,
            megapixelsLabel = "48 MP",
            maxMegapixels = 48,
            hasOis = true,
            hasAutofocus = true,
            supportsMacro = true,
            maxVideoFps = 60
        ),
        telephoto = PixelLensSpec(
            shortName = "5x",
            displayName = "Teleobiettivo (5x)",
            nominalZoom = 5.0f,
            focal35mmEq = 105,
            aperture = 3.1f,
            megapixelsLabel = "10.8 MP",
            maxMegapixels = 11,
            hasOis = true,
            hasAutofocus = true,
            supportsMacro = false,
            maxVideoFps = 60
        ),
        front = PixelLensSpec(
            shortName = "Front",
            displayName = "Selfie (10.5 MP AF)",
            nominalZoom = 0.7f,
            focal35mmEq = 20,
            aperture = 2.2f,
            megapixelsLabel = "10.5 MP",
            maxMegapixels = 11,
            hasOis = false,
            hasAutofocus = true,
            supportsMacro = false,
            maxVideoFps = 60
        ),
        rearHighResMpValue = 48,
        rearHighResLabel = "48 MP",
        frontMpLabel = "10.5 MP",
        macroOnWideLens = true,
        nativeSuperZoomMax = 120.0f
    )

    // Google Pixel 10 Pro (blazer) & Pixel 10 Pro XL (mustang) — Tripla Pro + 42 MP Front AF
    private fun buildPixel10ProProfile(isXl: Boolean): Pixel11LensProfile = Pixel11LensProfile(
        family = if (isXl) Pixel11DeviceFamily.PIXEL_10_PRO_XL else Pixel11DeviceFamily.PIXEL_10_PRO,
        modelDisplayName = if (isXl) "Pixel 10 Pro XL" else "Pixel 10 Pro",
        ultrawide = PixelLensSpec(
            shortName = "UW",
            displayName = "Ultra-grandangolare (0.5x)",
            nominalZoom = 0.5f,
            focal35mmEq = 13,
            aperture = 1.7f,
            megapixelsLabel = "48 MP",
            maxMegapixels = 48,
            hasOis = false,
            hasAutofocus = true,
            supportsMacro = true,
            maxVideoFps = 60
        ),
        wide = PixelLensSpec(
            shortName = "1x",
            displayName = "Grandangolo principale (1x)",
            nominalZoom = 1.0f,
            focal35mmEq = 24,
            aperture = 1.68f,
            megapixelsLabel = "50 MP",
            maxMegapixels = 50,
            hasOis = true,
            hasAutofocus = true,
            supportsMacro = false,
            maxVideoFps = 60
        ),
        telephoto = PixelLensSpec(
            shortName = "5x",
            displayName = "Teleobiettivo (5x)",
            nominalZoom = 5.0f,
            focal35mmEq = 110,
            aperture = 2.8f,
            megapixelsLabel = "48 MP",
            maxMegapixels = 48,
            hasOis = true,
            hasAutofocus = true,
            supportsMacro = false,
            maxVideoFps = 60
        ),
        front = PixelLensSpec(
            shortName = "Front",
            displayName = "Selfie (42 MP AF)",
            nominalZoom = 0.7f,
            focal35mmEq = 18,
            aperture = 2.2f,
            megapixelsLabel = "42 MP",
            maxMegapixels = 42,
            hasOis = false,
            hasAutofocus = true,
            supportsMacro = false,
            maxVideoFps = 60
        ),
        rearHighResMpValue = 50,
        rearHighResLabel = "50 MP",
        frontMpLabel = "42 MP",
        macroOnWideLens = false,
        nativeSuperZoomMax = 120.0f
    )

    // Google Pixel 11 — Tripla posteriore: 48 MP Wide OIS/Macro + 13 MP UW 0.6x FF + 10.8 MP 5x OIS + 10.5 MP Front AF
    private val pixel11BaseProfile = Pixel11LensProfile(
        family = Pixel11DeviceFamily.PIXEL_11,
        modelDisplayName = "Pixel 11",
        ultrawide = PixelLensSpec(
            shortName = "UW",
            displayName = "Ultra-grandangolare (0.6x)",
            nominalZoom = 0.6f,
            focal35mmEq = 14,
            aperture = 2.2f,
            megapixelsLabel = "13 MP",
            maxMegapixels = 13,
            hasOis = false,
            hasAutofocus = false,
            supportsMacro = false,
            maxVideoFps = 30
        ),
        wide = PixelLensSpec(
            shortName = "1x",
            displayName = "Grandangolo principale (1x)",
            nominalZoom = 1.0f,
            focal35mmEq = 24,
            aperture = 1.7f,
            megapixelsLabel = "48 MP",
            maxMegapixels = 48,
            hasOis = true,
            hasAutofocus = true,
            supportsMacro = true,
            maxVideoFps = 60
        ),
        telephoto = PixelLensSpec(
            shortName = "5x",
            displayName = "Teleobiettivo (5x)",
            nominalZoom = 5.0f,
            focal35mmEq = 105,
            aperture = 3.1f,
            megapixelsLabel = "10.8 MP",
            maxMegapixels = 11,
            hasOis = true,
            hasAutofocus = true,
            supportsMacro = false,
            maxVideoFps = 60
        ),
        front = PixelLensSpec(
            shortName = "Front",
            displayName = "Selfie (10.5 MP AF)",
            nominalZoom = 0.7f,
            focal35mmEq = 20,
            aperture = 2.2f,
            megapixelsLabel = "10.5 MP",
            maxMegapixels = 11,
            hasOis = false,
            hasAutofocus = true,
            supportsMacro = false,
            maxVideoFps = 60
        ),
        rearHighResMpValue = 48,
        rearHighResLabel = "48 MP",
        frontMpLabel = "10.5 MP",
        macroOnWideLens = true,
        nativeSuperZoomMax = 120.0f
    )

    // Google Pixel 11 Pro & Pixel 11 Pro XL — Tripla Pro + 42 MP Front AF
    private fun buildPixel11ProProfile(isXl: Boolean): Pixel11LensProfile = Pixel11LensProfile(
        family = if (isXl) Pixel11DeviceFamily.PIXEL_11_PRO_XL else Pixel11DeviceFamily.PIXEL_11_PRO,
        modelDisplayName = if (isXl) "Pixel 11 Pro XL" else "Pixel 11 Pro",
        ultrawide = PixelLensSpec(
            shortName = "UW",
            displayName = "Ultra-grandangolare (0.5x)",
            nominalZoom = 0.5f,
            focal35mmEq = 13,
            aperture = 1.7f,
            megapixelsLabel = "48 MP",
            maxMegapixels = 48,
            hasOis = false,
            hasAutofocus = true,
            supportsMacro = true,
            maxVideoFps = 60
        ),
        wide = PixelLensSpec(
            shortName = "1x",
            displayName = "Grandangolo principale (1x)",
            nominalZoom = 1.0f,
            focal35mmEq = 24,
            aperture = 1.68f,
            megapixelsLabel = "50 MP",
            maxMegapixels = 50,
            hasOis = true,
            hasAutofocus = true,
            supportsMacro = false,
            maxVideoFps = 60
        ),
        telephoto = PixelLensSpec(
            shortName = "5x",
            displayName = "Teleobiettivo (5x)",
            nominalZoom = 5.0f,
            focal35mmEq = 106,
            aperture = 2.8f,
            megapixelsLabel = "48 MP",
            maxMegapixels = 48,
            hasOis = true,
            hasAutofocus = true,
            supportsMacro = false,
            maxVideoFps = 60
        ),
        front = PixelLensSpec(
            shortName = "Front",
            displayName = "Selfie (42 MP AF)",
            nominalZoom = 0.7f,
            focal35mmEq = 18,
            aperture = 2.2f,
            megapixelsLabel = "42 MP",
            maxMegapixels = 42,
            hasOis = false,
            hasAutofocus = true,
            supportsMacro = false,
            maxVideoFps = 60
        ),
        rearHighResMpValue = 50,
        rearHighResLabel = "50 MP",
        frontMpLabel = "42 MP",
        macroOnWideLens = false,
        nativeSuperZoomMax = 120.0f
    )

    // OnePlus 13R (giulia: CPH2645 Global/EU, CPH2647 NA, CPH2691 IN)
    // Main: 50 MP Sony LYT-700 24mm f/1.8 OIS AF | Tele: 50 MP Samsung JN5 (S5KJN5) 47mm 2x f/2.0 AF (EIS)
    // UW: 8 MP 16mm 112° f/2.2 FF (EIS) | Front: 16 MP 26mm 82° f/2.4 FF (EIS, max 1080p30)
    private val onePlus13RProfile = Pixel11LensProfile(
        family = Pixel11DeviceFamily.ONEPLUS_13R,
        modelDisplayName = "OnePlus 13R",
        ultrawide = PixelLensSpec(
            shortName = "UW",
            displayName = "Ultra-grandangolare (0.6x)",
            nominalZoom = 0.6f,
            focal35mmEq = 16,
            aperture = 2.2f,
            megapixelsLabel = "8 MP",
            maxMegapixels = 8,
            hasOis = false,
            hasAutofocus = false,
            supportsMacro = false,
            maxVideoFps = 30,
            sensorName = "8 MP 112°"
        ),
        wide = PixelLensSpec(
            shortName = "1x",
            displayName = "Grandangolo principale (1x)",
            nominalZoom = 1.0f,
            focal35mmEq = 24,
            aperture = 1.8f,
            megapixelsLabel = "50 MP",
            maxMegapixels = 50,
            hasOis = true,
            hasAutofocus = true,
            supportsMacro = true,
            maxVideoFps = 60,
            sensorName = "Sony LYT-700"
        ),
        telephoto = PixelLensSpec(
            shortName = "2x",
            displayName = "Teleobiettivo 2x (JN5)",
            nominalZoom = 2.0f,
            focal35mmEq = 47,
            aperture = 2.0f,
            megapixelsLabel = "50 MP",
            maxMegapixels = 50,
            hasOis = false,
            hasAutofocus = true,
            supportsMacro = false,
            maxVideoFps = 60,
            sensorName = "Samsung JN5"
        ),
        front = PixelLensSpec(
            shortName = "Front",
            displayName = "Selfie (16 MP FF)",
            nominalZoom = 0.7f,
            focal35mmEq = 26,
            aperture = 2.4f,
            megapixelsLabel = "16 MP",
            maxMegapixels = 16,
            hasOis = false,
            hasAutofocus = false,
            supportsMacro = false,
            maxVideoFps = 30,
            sensorName = "16 MP 82°"
        ),
        rearHighResMpValue = 50,
        rearHighResLabel = "50 MP",
        frontMpLabel = "16 MP",
        macroOnWideLens = true,
        nativeSuperZoomMax = 20.0f,
        midTelePresetZoom = 4.0f,
        supports8kVideo = false,
        frontSupports4kVideo = false
    )

    // OnePlus Ace 5 (Cina PKG110 / giuliac — anche se flashato con firmware OnePlus 13R / OxygenOS 16!)
    // Main: 50 MP Sony IMX906 24mm f/1.8 OIS AF | UW: 8 MP 16mm 112° f/2.2 FF | Macro: 2 MP f/2.4 FF (sostituisce il tele 2x del 13R)
    // Front: 16 MP f/2.4 FF (max 1080p30). Nessun teleobiettivo fisico: il 2x è crop in-sensor del 50 MP IMX906.
    private val onePlusAce5Profile = Pixel11LensProfile(
        family = Pixel11DeviceFamily.ONEPLUS_ACE_5,
        modelDisplayName = "OnePlus Ace 5",
        ultrawide = PixelLensSpec(
            shortName = "UW",
            displayName = "Ultra-grandangolare (0.6x)",
            nominalZoom = 0.6f,
            focal35mmEq = 16,
            aperture = 2.2f,
            megapixelsLabel = "8 MP",
            maxMegapixels = 8,
            hasOis = false,
            hasAutofocus = false,
            supportsMacro = false,
            maxVideoFps = 30,
            sensorName = "8 MP 112°"
        ),
        wide = PixelLensSpec(
            shortName = "1x",
            displayName = "Grandangolo principale (1x)",
            nominalZoom = 1.0f,
            focal35mmEq = 24,
            aperture = 1.8f,
            megapixelsLabel = "50 MP",
            maxMegapixels = 50,
            hasOis = true,
            hasAutofocus = true,
            supportsMacro = true,
            maxVideoFps = 60,
            sensorName = "Sony IMX906"
        ),
        telephoto = null,
        front = PixelLensSpec(
            shortName = "Front",
            displayName = "Selfie (16 MP FF)",
            nominalZoom = 0.7f,
            focal35mmEq = 26,
            aperture = 2.4f,
            megapixelsLabel = "16 MP",
            maxMegapixels = 16,
            hasOis = false,
            hasAutofocus = false,
            supportsMacro = false,
            maxVideoFps = 30,
            sensorName = "16 MP"
        ),
        rearHighResMpValue = 50,
        rearHighResLabel = "50 MP",
        frontMpLabel = "16 MP",
        macroOnWideLens = true,
        nativeSuperZoomMax = 20.0f,
        midTelePresetZoom = null,
        supports8kVideo = false,
        frontSupports4kVideo = false,
        macroSpec = PixelLensSpec(
            shortName = "Mac",
            displayName = "Macro dedicata (2 MP)",
            nominalZoom = 1.0f,
            focal35mmEq = 22,
            aperture = 2.4f,
            megapixelsLabel = "2 MP",
            maxMegapixels = 2,
            hasOis = false,
            hasAutofocus = false,
            supportsMacro = true,
            maxVideoFps = 30,
            sensorName = "2 MP Macro"
        )
    )

    // Xiaomi 13T Pro (corot: 23078PND5G Global/EU, 23088PND5R Japan SIM Free, A301XM SoftBank) — Leica Vario-Summicron
    // Main: 50 MP Sony IMX707 1/1.28" 24mm f/1.9 OIS PDAF (8K24 / 4K60) | Tele 2x: 50 MP OmniVision OV50D 50mm f/1.9 PDAF (EIS)
    // UW: 12 MP OmniVision OV13B 15mm 120° f/2.2 FF (EIS, max 30fps) | Front: 20 MP Sony IMX596 26mm f/2.2 FF (max 1080p30)
    private val xiaomi13TProProfile = Pixel11LensProfile(
        family = Pixel11DeviceFamily.XIAOMI_13T_PRO,
        modelDisplayName = "Xiaomi 13T Pro",
        ultrawide = PixelLensSpec(
            shortName = "UW",
            displayName = "Ultra-grandangolare Leica (0.6x)",
            nominalZoom = 0.6f,
            focal35mmEq = 15,
            aperture = 2.2f,
            megapixelsLabel = "12 MP",
            maxMegapixels = 12,
            hasOis = false,
            hasAutofocus = false,
            supportsMacro = false,
            maxVideoFps = 30,
            sensorName = "OmniVision OV13B"
        ),
        wide = PixelLensSpec(
            shortName = "1x",
            displayName = "Grandangolo Leica (1x)",
            nominalZoom = 1.0f,
            focal35mmEq = 24,
            aperture = 1.9f,
            megapixelsLabel = "50 MP",
            maxMegapixels = 50,
            hasOis = true,
            hasAutofocus = true,
            supportsMacro = true,
            maxVideoFps = 60,
            sensorName = "Sony IMX707"
        ),
        telephoto = PixelLensSpec(
            shortName = "2x",
            displayName = "Teleobiettivo Leica 2x (50mm)",
            nominalZoom = 2.0f,
            focal35mmEq = 50,
            aperture = 1.9f,
            megapixelsLabel = "50 MP",
            maxMegapixels = 50,
            hasOis = false,
            hasAutofocus = true,
            supportsMacro = false,
            maxVideoFps = 60,
            sensorName = "OmniVision OV50D"
        ),
        front = PixelLensSpec(
            shortName = "Front",
            displayName = "Selfie (20 MP FF)",
            nominalZoom = 0.7f,
            focal35mmEq = 26,
            aperture = 2.2f,
            megapixelsLabel = "20 MP",
            maxMegapixels = 20,
            hasOis = false,
            hasAutofocus = false,
            supportsMacro = false,
            maxVideoFps = 30,
            sensorName = "Sony IMX596"
        ),
        rearHighResMpValue = 50,
        rearHighResLabel = "50 MP",
        frontMpLabel = "20 MP",
        macroOnWideLens = true,
        nativeSuperZoomMax = 20.0f,
        midTelePresetZoom = 5.0f,
        supports8kVideo = true,
        frontSupports4kVideo = false
    )

    fun resolve(
        uwHasAutofocus: Boolean?,
        uwMaxMp: Int?,
        frontMaxMp: Int?,
        measuredUwZoomRatio: Float?,
        hasTelephotoSensor: Boolean? = null,
        hasUwSensor: Boolean = false,
        hasDedicatedMacroSensor: Boolean = false,
        teleMaxMp: Int? = null
    ): Pixel11LensProfile {
        val modelLower = Build.MODEL.orEmpty().lowercase(Locale.US)
        val deviceLower = Build.DEVICE.orEmpty().lowercase(Locale.US)
        val productLower = Build.PRODUCT.orEmpty().lowercase(Locale.US)
        val brandLower = "${Build.BRAND.orEmpty()} ${Build.MANUFACTURER.orEmpty()}".lowercase(Locale.US)
        val combined = "$modelLower $deviceLower $productLower"

        val isPixel11ProXl = combined.contains("pixel 11 pro xl")
        val isPixel11Pro = !isPixel11ProXl && combined.contains("pixel 11 pro")
        val isPixel11 = !isPixel11ProXl && !isPixel11Pro && combined.contains("pixel 11") && !combined.contains("pixel 11a")

        val isPixel10ProXl = combined.contains("pixel 10 pro xl") || deviceLower == "mustang" || productLower.contains("mustang")
        val isPixel10Pro = !isPixel10ProXl && (combined.contains("pixel 10 pro") || deviceLower == "blazer" || productLower.contains("blazer"))
        val isPixel10 = !isPixel10ProXl && !isPixel10Pro && (
            (combined.contains("pixel 10") && !combined.contains("pixel 10a")) ||
                deviceLower == "frankel" ||
                productLower.contains("frankel")
            )

        val isPixel9ProXl = combined.contains("pixel 9 pro xl") || deviceLower == "komodo" || productLower.contains("komodo")
        val isPixel9Pro = !isPixel9ProXl && (combined.contains("pixel 9 pro") || deviceLower == "caiman" || productLower.contains("caiman"))
        val isPixel9a = combined.contains("pixel 9a") ||
            deviceLower == "tegu" ||
            productLower.contains("tegu") ||
            modelLower == "gtf7p" ||
            modelLower == "gxq96"

        val isPixel8Pro = combined.contains("pixel 8 pro") || deviceLower == "husky" || productLower.contains("husky")
        val isPixel8a = combined.contains("pixel 8a") ||
            deviceLower == "akita" ||
            productLower.contains("akita") ||
            modelLower == "gkv4x" ||
            modelLower == "g6gpr" ||
            modelLower == "g8hhn" ||
            modelLower == "g576d"
        val isPixel8 = !isPixel8Pro && !isPixel8a && (
            combined.contains("pixel 8") ||
                deviceLower == "shiba" ||
                productLower.contains("shiba")
            )

        // OnePlus Ace 5 (Cina PKG110 / giuliac, esclude Ace 5 Pro / PKR110)
        val isAce5Pro = combined.contains("ace 5 pro") ||
            combined.contains("ace5 pro") ||
            combined.contains("pkr110") ||
            combined.contains("ace 5 ultra") ||
            combined.contains("ace 5 racing")
        val isOnePlusAce5Explicit = !isAce5Pro && (
            combined.contains("oneplus ace 5") ||
                combined.contains("oneplus ace5") ||
                combined.contains("pkg110") ||
                deviceLower == "giuliac"
            )

        // OnePlus 13R (giulia: CPH2645 / CPH2647 / CPH2691)
        // IMPORTANTE: un OnePlus Ace 5 flashato con firmware 13R (OxygenOS 16) riporta Build.MODEL/DEVICE del 13R!
        // Lo distinguiamo dai sensori REALI letti via Camera2: se espone una Macro 2 MP oppure manca il tele >= 8 MP
        // pur avendo UW esposta, attiviamo automaticamente il profilo hardware reale dell'Ace 5.
        val isOnePlus13RBuild = !isAce5Pro && (
            combined.contains("oneplus 13r") ||
                combined.contains("cph2645") ||
                combined.contains("cph2647") ||
                combined.contains("cph2691") ||
                deviceLower == "op5d3bl1" ||
                deviceLower == "giulia"
            )
        val isConvertedAce5On13RFirmware = isOnePlus13RBuild && (
            hasDedicatedMacroSensor ||
                (teleMaxMp != null && teleMaxMp <= 4) ||
                (hasUwSensor && hasTelephotoSensor == false)
            )

        // Xiaomi 13T Pro (corot: 23078PND5G Global/EU, 23088PND5R JP SIM Free, A301XM SoftBank)
        // Esclude Redmi K60 Ultra (condivide codename corot in Cina con model 23078RKD5C ma ha sensori diversi)
        // ed esclude Xiaomi 14T Pro (rothko) e 13T base (aristotle).
        val isRedmiK60Ultra = combined.contains("23078rkd5c") ||
            combined.contains("k60 ultra") ||
            combined.contains("k60u") ||
            modelLower.contains("redmi") ||
            brandLower.contains("redmi")
        val isXiaomi13TPro = !isRedmiK60Ultra &&
            !combined.contains("14t pro") &&
            !combined.contains("rothko") &&
            !combined.contains("aristotle") && (
                combined.contains("13t pro") ||
                    combined.contains("23078pnd5g") ||
                    combined.contains("23088pnd5r") ||
                    combined.contains("a301xm") ||
                    ((deviceLower == "corot" || productLower.startsWith("corot")) &&
                        (brandLower.contains("xiaomi") || modelLower.contains("23078pnd") || modelLower.contains("23088pnd")))
                )

        val baseProfile = when {
            isXiaomi13TPro -> xiaomi13TProProfile
            isOnePlusAce5Explicit -> onePlusAce5Profile
            isConvertedAce5On13RFirmware -> onePlusAce5Profile.copy(
                modelDisplayName = "OnePlus Ace 5 (FW 13R)"
            )
            isOnePlus13RBuild -> onePlus13RProfile
            isPixel11ProXl -> buildPixel11ProProfile(isXl = true)
            isPixel11Pro -> buildPixel11ProProfile(isXl = false)
            isPixel11 -> pixel11BaseProfile
            isPixel10ProXl -> buildPixel10ProProfile(isXl = true)
            isPixel10Pro -> buildPixel10ProProfile(isXl = false)
            isPixel10 -> pixel10BaseProfile
            isPixel9ProXl -> buildPixel9ProProfile(isXl = true)
            isPixel9Pro -> buildPixel9ProProfile(isXl = false)
            isPixel9a -> pixel9aProfile
            isPixel8Pro -> pixel8ProProfile
            isPixel8a -> pixel8aProfile
            isPixel8 -> pixel8Profile
            // Fallback intelligente per dispositivi doppia-fotocamera senza teleobiettivo fisico
            hasTelephotoSensor == false -> {
                val dualTemplate = if (uwHasAutofocus == false) pixel9aProfile else pixel8Profile
                dualTemplate.copy(
                    family = Pixel11DeviceFamily.AUTO_HARDWARE,
                    modelDisplayName = Build.MODEL.orEmpty().ifBlank { "Pixel" }
                )
            }
            // Fallback intelligente per tripla fotocamera
            (uwHasAutofocus == false && (uwMaxMp == null || uwMaxMp <= 16)) ||
                (frontMaxMp != null && frontMaxMp in 8..16 && (measuredUwZoomRatio ?: 0.5f) >= 0.56f) -> {
                pixel10BaseProfile.copy(
                    family = Pixel11DeviceFamily.AUTO_HARDWARE,
                    modelDisplayName = Build.MODEL.orEmpty().ifBlank { "Pixel" }
                )
            }
            else -> buildPixel11ProProfile(isXl = true).copy(
                family = Pixel11DeviceFamily.AUTO_HARDWARE,
                modelDisplayName = Build.MODEL.orEmpty().ifBlank { "Pixel Pro" }
            )
        }

        // Affina il profilo con i dati fisici reali misurati da Camera2 se in modalità AUTO_HARDWARE
        val refinedMacroOnWide = if (baseProfile.family == Pixel11DeviceFamily.AUTO_HARDWARE) {
            uwHasAutofocus == false
        } else {
            baseProfile.macroOnWideLens
        }

        val refinedUwZoom = if (baseProfile.family == Pixel11DeviceFamily.AUTO_HARDWARE &&
            measuredUwZoomRatio != null && measuredUwZoomRatio in 0.45f..0.72f
        ) {
            (measuredUwZoomRatio * 10f).roundToInt() / 10f
        } else {
            baseProfile.ultrawide.nominalZoom
        }

        return baseProfile.copy(
            ultrawide = baseProfile.ultrawide.copy(nominalZoom = refinedUwZoom),
            macroOnWideLens = refinedMacroOnWide
        )
    }

    fun compute35mmEquivalentMm(focalMm: Float, sensorSize: SizeF?): Int {
        if (focalMm <= 0f) return 24
        if (sensorSize != null && sensorSize.width > 0.5f && sensorSize.height > 0.5f) {
            val diagMm = kotlin.math.hypot(sensorSize.width.toDouble(), sensorSize.height.toDouble()).toFloat()
            if (diagMm > 1.0f) {
                // Diagonale full-frame 35mm = 43.2666 mm
                val eq = (focalMm * (43.2666f / diagMm)).roundToInt()
                if (eq in 8..300) return eq
            }
        }
        // Stima fallback da focale fisica su sensori smartphone Pixel
        return when {
            focalMm < 3.6f -> 14
            focalMm > 11.0f -> 105
            else -> 24
        }
    }

    fun formatZoomPillLabel(ratio: Float, includeX: Boolean): String {
        val roundedTenth = (ratio * 10f).roundToInt() / 10f
        val base = if (abs(roundedTenth - roundedTenth.roundToInt()) < 0.05f) {
            "${roundedTenth.roundToInt()}"
        } else {
            String.format(Locale.US, "%.1f", roundedTenth)
        }
        return if (includeX) "${base}x" else base
    }
}
