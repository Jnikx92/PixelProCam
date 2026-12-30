## Novità v6.21 (`versionCode = 135`)

Prima versione pubblicata con la schermata nuova: riunisce le prove dalla 6.17 alla 6.21.

- **Schermata "punta e scatta"** (`StageGeometry`, `ControlViews`): Material 3 Expressive con un tocco di vetro. In basso, a portata di pollice, galleria, Condividi, scatto, Zoom+ e cambio di fotocamera, poi Stili, Foto/Video e impostazioni. Passando da 4:3 a 16:9 o ai video l'immagine cresce verso l'alto e i tasti restano dove sono, dietro e davanti.
- **Stili** (`LiquidGlass`): vetri che scorrono davanti al mirino con lo stile già applicato dal vivo. Si applicano solo toccandoli; il nome scelto sta sempre in mezzo, e nei video e in 16:9 la riga sta dentro il vetro senza toccarne il bordo.
- **Impostazioni** (`SettingsSheet`): un vetro che si apre dentro l'immagine e combacia con i suoi bordi, dalla rotella o dalla freccetta in fondo. Si chiudono solo a mano. Nella pagina Altro le righe si dividono lo spazio e lasciano libera la zona del foro della fotocamera.
- **Zoom**: mentre il dito è appoggiato la fotocamera tiene un po' più di campo e si anticipa meno se il dito frena; le immagini da confrontare si rileggono senza fermare il mirino. Zoom+ lavora solo in su e in giù, con le frecce che lo dicono.
- **Frontale**: Foto, Ritratto e Notturna, Video e Video Notturno; niente Macro. Al buio il flash lo fa lo schermo.
- **Video HDR** (HDR10+, HLG o HDR10, il primo che il telefono accetta), da accendere nelle impostazioni. Con uno stile scelto il video è normale.
- **Dalla schermata di blocco** si scatta subito; per vedere e condividere le foto si sblocca.
- **Logo nuovo** (sorgenti in `logo/`). Fino al 6 gennaio 2027 l'icona ha il cappello di Natale, poi cambia da sola (`SeasonIcon`).
- **Diagnostica** solo nell'app di prova, non nella versione del Play Store.
- **Controlli**: 78 test automatici; "Prova veloce della schermata" (`schermata.yml`) tocca e fotografa ogni stato su un telefono emulato; "Prova del file per il Play Store" (`finale.yml`) installa proprio l'AAB da caricare e lo prova.

## Novità v6.16 (`versionCode = 130`)

- **Video con la frontale: 1× e 1,4×**, come nella Fotocamera Pixel (`FrontZoom`). 1× è tutto il campo della lente, e si apre così; 1,4× lo ingrandisce davvero 1,4 volte, come misurato in una registrazione della Fotocamera Pixel. In Foto e Ritratto restano 0,7× e 1×. Passando tra Foto e Video si riparte da 1×.
- **Video Notturno solo con le lenti posteriori**: sulla frontale non c'è più, né tra le modalità né nei comandi rapidi. Tornando dietro lo si ritrova, se c'era.
- **Comando Notturna dei controlli rapidi**: uscendo da Video Notturno restava acceso, e in Foto spegneva lo scatto automatico al buio.

## Novità v6.15 (`versionCode = 129`)

Zoom coerente su tutte le fotocamere e in tutte le modalità. Punto di partenza: una registrazione dello schermo sul Pixel 11 Pro XL, passando più volte tra frontale, posteriore, Foto e Video.

- **Pulsanti dello zoom che sparivano**: cambiando fotocamera o modalità con il cursore ancora aperto due animazioni si contendevano la barra, e una la lasciava trasparente finché non si riapriva l'app. Ora la muove una sola (`syncLensBar`).
- **Zoom fluido anche con Ultra HDR acceso**: CameraX rifiuta "Ultra HDR + effetto", l'app ripiegava sul mirino classico e restava lì, a scatti, su tutte le fotocamere fino alla chiusura. Il mirino fluido non tocca la foto: ora si chiede direttamente il formato della foto e le due cose vanno insieme. Se una fotocamera rifiuta, si rinuncia solo per quella.
- **Frontale**: 0,7× e 1× sia in Foto sia nei video, dove prima gli stessi ingrandimenti si chiamavano 1× e 1,4×. Passando tra Foto e Video l'inquadratura resta quella scelta. Notturna e Macro servono alle lenti posteriori: sulla frontale non ci sono più, e tornando dietro si ritrova la modalità di prima.
- **Zoom fluido anche in Macro e in Notturna**. Quando la Notturna la gestisce il telefono, può non dire con quale zoom riprende ogni immagine: allora lo si riconosce guardandola (`ZoomGuess`), chiedendo alla fotocamera uno zoom alla volta (`ZoomSteps`).
- **Passaggi tra modalità e fotocamere**: niente più mirino nero per un quarto di secondo entrando in Notturna o in Video Notturno, né sfocatura che compare di colpo. L'ultima immagine sfuma, la cornice cambia misura insieme a lei e si riapre solo quando la nuova immagine è davvero sullo schermo, già allo zoom giusto. Vale lo stesso per tutti i passaggi.
- **Zoom conservato** cambiando modalità (prima tornava spesso a 1×), anche se si cambia a metà di uno zoom.
- **Scatto subito dopo un cambio di modalità**: la foto parte con la modalità nuova.
- **La scelta Ultra HDR resta**: passando da una fotocamera che non lo offre si spegneva da sola.

## Novità v6.14 (`versionCode = 128`)

Zoom tra 0,5× e 1× e zoom oltre 15×, corretti guardando fotogramma per fotogramma una registrazione dello schermo della 6.13 sul Pixel 11 Pro XL.

- **Perché tra 0,5× e 1× scattava ancora**: il telefono non dice quando cambia lente, e quando dice 1× inquadra l'8% in più del dovuto. La 6.13 si fidava: arrivava a 1× e in un solo fotogramma l'immagine si allargava, si spostava di lato e diventava nitida di colpo. Lo stesso, più piccolo, a 2× e a 5×.
- **Ora** (`ZoomCompositor`, `LensAligner`): durante uno zoom ogni fotogramma si confronta con quello prima. Si scopre così se la lente è cambiata, quanto è davvero ingrandita l'immagine e di quanto è spostata, e la differenza si spalma sul movimento: lo zoom arriva dritto sull'immagine vera. Gli ingrandimenti veri si imparano; per il Pixel 11 Pro XL si parte da quelli misurati nel video.
- **Ritardo della fotocamera** misurato giusto: veniva sempre stimato al massimo (320 ms invece di circa 230) e nei tocchi sui pulsanti le immagini nuove arrivavano tardi.
- **Miniatura oltre 15×** (`ZoomMiniature`): prima si chiudeva la fotocamera e la si riapriva con due riprese; il mirino restava fermo quasi mezzo secondo, poi buio, poi sfocato, entrando e uscendo. Ora la fotocamera non si tocca: il riquadro lo disegna il mirino. Al centro c'è dal vivo ciò che si inquadra, attorno l'ultima vista ampia, che scorre con i movimenti del telefono. In **Impostazioni → Comandi e interfaccia → Miniatura oltre 15×** si può tornare alla seconda ripresa dal vivo, con la sua pausa.
- **Stabilizzazione oltre 15×**: quella elettronica si accende solo con il suo pulsante. Accendendosi da sola a metà zoom fermava l'immagine.
- **Oltre lo zoom massimo della fotocamera** (30×) ingrandisce il mirino, allo stesso passo del resto della corsa. Il tocco per mettere a fuoco lì cadeva nel punto sbagliato.
- **Rientrando nell'app** con uno zoom diverso da 1× la fotocamera ripartiva da 1×: mirino sgranato e foto più larghe di ciò che si vedeva. Ora riprende zoom, esposizione e torcia di prima.
- **Mirino fluido**: se la fotocamera tardava ad aprirsi l'app ci rinunciava per tutta la sessione e tornavano gli scatti. Ora aspetta.
- **Telefono girato di 180°** (da un lato orizzontale all'altro) su Android 14: le foto potevano uscire capovolte.
- **Muri, cielo, buio**: dove non ci sono dettagli per allineare le immagini si raccorda almeno la luce.
- **Diagnostica**: aggiunge i confronti tra immagini, i cambi di lente visti e come è disegnata la miniatura.

## Novità v6.13 (`versionCode = 127`)

Zoom senza scatti, in Foto e nei video. Punto di partenza: due registrazioni dello schermo fatte sul Pixel 11 Pro XL, misurate fotogramma per fotogramma (GcamPro e Fotocamera Pixel, che ha gli stessi difetti).

- **Perché scattava**: la fotocamera impiega 150-350 ms per arrivare allo zoom chiesto, di più se deve accendere un'altra lente. Il mirino poteva ingrandire al massimo 4,2 volte, quindi si fermava fino a 145 ms e poi saltava (×2,4 in avanti, ×4,3 indietro in un solo fotogramma). Le lenti guardano punti diversi: a ogni cambio l'immagine si spostava di lato fino al 44%. E un'immagine ogni tanto andava persa o doppia.
- **Ora** (`ZoomRamp`, `ZoomSyncModel`): il mirino segue una curva sua, a ogni aggiornamento dello schermo, e ingrandisce l'immagine più adatta tra le ultime sei. La fotocamera riceve in anticipo lo zoom che servirà, e la lente successiva si sveglia prima. Indietro si parte già quando il dito tocca il pulsante e il passo si regola sul tempo che la lente larga impiega davvero ad arrivare.
- **Cambi di lente nascosti** (`LensAligner`, `LensBridge`): le due immagini si confrontano in pochi millesimi, la nuova parte allineata e con la stessa luce della vecchia, poi scivola piano al suo posto. Gli spostamenti si imparano e restano memorizzati.
- **Cadenza regolare** (`ZoomViewfinder`): si disegna a metà tra due aggiornamenti dello schermo, così nessuna immagine si perde; durante lo zoom lo schermo va alla frequenza massima (120 Hz). Con poca luce il mirino non scende sotto 24 immagini al secondo, dove il telefono lo offre (prima 15).
- **Con il dito** (carosello, pizzico, tieni premuto): stesso trattamento, e passando a una lente più larga la fotocamera lascia un margine per far rientrare lo spostamento.
- **Anche nei video** (`AppleGradeVideoEffect`): lo stesso motore disegna il mirino e il filmato, a piena risoluzione tranne pochi fotogrammi durante un cambio di lente. Vale per i video SDR; con H.265 a 10 bit lo zoom resta quello della fotocamera.
- **Pulsanti zoom**: i numeri diventano scuri mentre la pillola bianca ci passa sopra, prima sparivano.
- **Diagnostica**: elenca gli ultimi zoom con ritardo, passo più lungo, fermate e cambi di lente.

## Novità v6.12 (`versionCode = 126`)

Comprende la 6.10 e la 6.11, uscite lo stesso giorno. Versione di sola revisione: niente funzioni nuove, ma i difetti trovati rileggendo tutto il codice della fotocamera e usando l'app su telefoni emulati con Android 10, 14, 16 e 17.

- **Cursori manuali**: con ISO, Tempo, Luce o Fuoco aperti, i pulsanti zoom nascosti prendevano i tocchi al posto del cursore. Trascinandolo dal centro cambiava lo zoom e il pannello si chiudeva.
- **Mirino nero**: se dopo l'avvio non arrivano immagini, l'app riprova da sola con la configurazione più semplice, mai durante una registrazione; se la fotocamera è occupata o spenta lo dice. Il mirino torna anche dopo una foto chiesta da un'altra app (WhatsApp) e dopo essere usciti a più di 15×.
- **ISO, tempo e flash**: con uno solo dei due valori manuale l'altro si calcola, così mirino, foto, RAW, 50 MP e zoom oltre 15× hanno la stessa luce. Bianco e fuoco manuali non spengono più il flash; con ISO o tempo manuali il flash va in pausa invece di far aspettare 5 secondi.
- **60 e 24 fps solo se veri** (`CameraFacts`, `CameraChoices`): fps, stabilizzazione, H.265, fuoco e bianco si chiedono solo se la fotocamera in uso li dichiara. Risoluzione, megapixel e fps scritti sullo schermo sono quelli reali. L'8K è disattivato: il motore video si ferma a 4K e prima registrava in 4K chiamandolo 8K.
- **RAW e 50 MP**: niente più attese a vuoto, file vuoti in galleria o app chiusa per memoria esaurita. Il DNG usa i dati della lente che ha scattato. Se il RAW non riesce si salva comunque il JPEG.
- **Video**: stop e nuovo avvio ravvicinati non chiudono più l'app; uscendo oltre 15× il filmato si tiene; il cambio tema non interrompe la registrazione.
- **Autoscatto**: uscire dall'app durante il conto alla rovescia non blocca più l'otturatore, e dopo un autoscatto il video rapido riparte.
- **Fusione multi-scatto**: su trame ripetute (tende, mattoni, ringhiere) gli scatti extra venivano scartati quasi tutti, ora si allineano.
- **Foto dritte** anche girando il telefono da un lato orizzontale all'altro.
- **Altri telefoni**: foto a piena risoluzione anche dove la misura è 4096×3072 (prima scendevano a 8 MP), telefoni con una sola fotocamera o senza comandi manuali, antisfarfallio secondo il paese.
- **Uso**: il gesto Indietro chiude i pannelli e non l'app; dopo due rifiuti del permesso il pulsante apre le Impostazioni.

### Controlli automatici

- A ogni APK: 57 test sulle regole di fps, risoluzione, esposizione, fusione, EXIF e zoom fluido con i ritardi misurati sul Pixel (`app/src/test`).
- A ogni AAB: identità, versione, firma e librerie a 16 KB (`collaudo/controlla_aab.py`).
- A richiesta, da Actions → "Collaudo su telefoni emulati": 60 prove dall'esterno (`collaudo/collaudo.py`), anche con una Notturna "del produttore" come quella dei Pixel (`collaudo/estensioni.py`), e 17 dall'interno per RAW, massima risoluzione, zoom oltre 15× e mirino con una fotocamera finta (`app/src/androidTest`).

Colori, nitidezza, fluidità, estensioni Google, 50 MP e zoom ottico si possono giudicare solo su un telefono vero.

## Novità v6.09

- **CameraX 1.7.0** (era 1.4.1): dalla 1.6 usa CameraPipe, lo stesso motore interno della Fotocamera Pixel. Aggiornati anche Android Gradle Plugin, Gradle, Kotlin e API 36.
- **Scatto immediato**: prima di ogni foto CameraX rifaceva fuoco ed esposizione, aspettando fino a un secondo. Ora scatta subito e aspetta solo se il fuoco si sta ancora muovendo.
- **Fusione multi-scatto** (`BurstFusion`): con poca luce, in Notturna senza Night Sight di Google e con lo zoom digitale raccoglie 3-6 scatti extra, li allinea e li media. Chi si muove viene riconosciuto e non lascia fantasmi. Un secondo tocco interrompe la raccolta e scatta subito.
- **Curva notturna locale** (`NightToneMap`): apre le ombre zona per zona, lampade e insegne restano com'erano.
- **Ritratto** (`MatteRefiner`): contorno del soggetto a piena risoluzione, capelli compresi, senza alone attorno alla testa. Calcolo su più core.
- **Foto sempre a piena risoluzione** anche con il mirino a 60 fps: CameraX poteva sceglierne una più piccola.
- **RAW e 50 MP**: la nuova CameraX libera la fotocamera con un secondo di ritardo, quindi l'apertura diretta ora aspetta e riprova.
- **Notturna automatica** guidata dall'indicatore di Android 16, quando il telefono lo espone.
- **Avviso Macro** quando il soggetto è troppo vicino per la lente principale.
- **Diagnostica**: il rapporto ora elenca tempi e impostazioni degli ultimi 24 scatti.
- Impostazioni: nuova riga "Fusione multi-scatto".

### Compilazione

I sorgenti stanno nel repository (niente più zip). A ogni modifica GitHub compila `GcamPro Prova`, che si installa accanto alla versione ufficiale: si scarica da Releases, voce "prova".

## Novità v6.08 (`versionCode = 122`)
- **Zoom sincronizzato nel mirino Foto (`ZoomSyncModel.kt`, `ZoomSyncPreviewEffect.kt`, `MainActivity.kt`):**
  - Ogni fotogramma viene scalato in GPU in base allo zoom reale con cui è stato esposto (`CONTROL_ZOOM_RATIO` + `SENSOR_TIMESTAMP`), alla frequenza del display: il mirino segue il dito anche quando il sensore scende a 15-30 fps.
  - Zoom indietro senza scatti: la fotocamera riceve in anticipo il campo più largo, con latenza misurata sul telefono.
  - Attivo in Foto, Ritratto e Macro senza estensioni. Se la GPU non risponde torna da solo al mirino classico. Si spegne da **Impostazioni → Comandi e interfaccia → Zoom sincronizzato**.
- **Notturna automatica in modalità Foto (`MainActivity.kt`):** con `Notturna: Auto` e scena molto scura (sotto ~EV 2,6) lo scatto usa l'estensione Night Sight e poi torna alla sessione normale.
- **File foto più puliti (`JpegMetadataTools.kt`, `StillDetailFilter.kt`, `MainActivity.kt`):**
  - A `0,5×` e `1×` il JPEG resta quello dell'ISP, senza seconda compressione. La nitidezza extra si applica solo da `1,8×` in su e in Macro, senza più ritocco di colore.
  - EXIF originale conservato per intero anche nelle foto rielaborate e nelle Ultra HDR (prima le Ultra HDR rielaborate lo perdevano tutto), con indice MPF della gain map corretto.
  - Il file viene sostituito solo a elaborazione finita: se l'app viene chiusa a metà resta lo scatto originale.
- **Otturatore subito libero (`MainActivity.kt`):** si può scattare di nuovo mentre la foto precedente è in elaborazione (fino a 3 in coda).
- **Video più regolare (`AppleGradeVideoEffect.kt`):** la GPU disegna prima il filmato e poi il mirino, che non può più rallentare la registrazione.
- **Diagnostica fotocamera (`CameraDiagnostics.kt`):** in Impostazioni, crea e condivide un rapporto di testo con lenti, estensioni, formati, fps e zoom realmente esposti dal telefono.

## Novità v6.07 (`versionCode = 121`)
- **Nuova icona natalizia dell'app (obiettivo pro scuro + cappellino di Natale) (`mipmap-anydpi-v26`, `mipmap-mdpi..xxxhdpi`, `drawable/ic_launcher_background.xml`, `playstore/GcamPro-PlayStore-Icon-512x512.png`):**
  - Integrata la nuova Adaptive Icon ad alta risoluzione su tutte le densità Android (`mdpi`, `hdpi`, `xhdpi`, `xxhdpi`, `xxxhdpi`) con sfondo opaco coerente `#191E24` e centraggio calibrato nella **safe zone circolare (`66 dp` su `108 dp`)** così obiettivo, cappellino rosso e pon-pon bianco non vengono mai tagliati su Pixel Launcher né sugli altri launcher Android.
  - Incluse anche le icone legacy (`ic_launcher.png`, `ic_launcher_round.png`) e l'icona **`512 × 512 px`** pronta per il caricamento su Google Play Console (`playstore/GcamPro-PlayStore-Icon-512x512.png`).

## Novità v6.06 (`versionCode = 120`)
- **Compatibilità nativa completa per Google Pixel 8a (`akita` / `GKV4X` / `G6GPR` / `G8HHN` / `G576D`) (`Pixel11LensCatalog.kt`, `LensColorHarmonizer.kt`, `MainActivity.kt`):**
  - **Profilo ottico completo Tensor G3:**
    - Principale **`1×`**: **Sony IMX787 64 MP** (`f/1.89`, `26 mm eq`, OIS, Quad PD AF, binning Quad Bayer nativo **`16 MP` `4624 × 3472` / `4624 × 2600`**, video fino a **`4K 60 fps`**).
    - Ultra-grandangolare **`0,5×`**: **Sony IMX712 13 MP** (`120°`, `f/2.2`, `14 mm eq`, Fixed Focus, video fino a **`4K 30 fps`**).
    - Frontale: **Sony IMX712 13 MP** (`96,5°`, `f/2.2`, `20 mm eq`, Fixed Focus, video fino a **`4K 30 fps`**, con protezione automatica dal 60 fps non supportato).
    - **Disabilitato Video `8K`** (`supports8kVideo = false`) con avviso coerente `max 4K 60 fps`, e **Macro su lente Principale (`1× | 2×`)** perché l'Ultrawide è Fixed Focus.
  - **Risoluzione nativa `16 MP` Quad Bayer e gestione intelligente `64 MP`:** sbloccato il target CameraX a `4624 × 3472` (`4:3`) / `4624 × 2600` (`16:9`) con etichetta dinamica **`16 MP`** in tutta l'interfaccia; se l'HAL Camera2 del dispositivo espone `MAXIMUM_RESOLUTION` abilita **`64 MP HI RES + Ultra HDR`**, altrimenti attenua lo switch `64 MP` evitando fallback inutili.
  - **Armonizzazione cromatica dedicata `PIXEL_8A` (`LensColorHarmonizer.kt`):** calibrazione diurna e low-light dedicata per allineare l'IMX712 (`0,5×` e Frontale) alla resa master dell'IMX787 (`1×`).
  - **Carosello zoom Video & Foto pulito per doppia camera:** rimosse le tacche fantasma `10×` / `20×` in modalità Video sui dispositivi senza teleobiettivo (`0,5× | 1× | 2× | 5× | 8×` in base al limite hardware reale) e cap Super Res Photo a `16×`.

## Novità v6.05 (`versionCode = 119`)
- **Google HDR+ hardware (`ExtensionMode.AUTO`) sbloccato anche con `50 MP` attivo (`MainActivity.kt`):**
  - Rimosso il blocco `!shouldUseHighResPhotoCapture()` in `resolveExtensionForCurrentPhotoMode()` sui dispositivi Pixel: ora anche quando tieni `50 MP` attivo, lo stream CameraX usa sempre la vera pipeline **Google HDR+ & Super-Res Zoom** (`ExtensionMode.AUTO`) per tutti gli scatti `2× / 5× / 10×`, la modalità Auto al buio e qualsiasi fallback `12 MP`.
- **Aggancio AF Lock + AE Pre-Capture reale e protezione `CAMERA_IN_USE` sugli scatti `50 MP HI RES` (`RawCaptureHelper.kt`):**
  - Eliminato lo scatto prematuro su `AF_STATE_INACTIVE`: `runYuv3aWarmup()` ora attende la convergenza reale di AE/AF e, se la messa a fuoco non è ancora agganciata (tipico al buio), invia un vero `CONTROL_AF_TRIGGER_START` + `CONTROL_AE_PRECAPTURE_TRIGGER_START` prima del `TEMPLATE_STILL_CAPTURE` (`CONTROL_CAPTURE_INTENT_STILL_CAPTURE`) a `8160×6128`.
  - Aggiunto retry automatico (`4` tentativi × `120 ms`) su `ERROR_CAMERA_IN_USE` all'apertura Camera2 subito dopo lo sgancio di CameraX `ExtensionMode.AUTO`, eliminando le race condition dell'HAL Pixel.
- **Nuova opzione `50 MP al buio` in Impostazioni → Fotografia e HDR (`layout_settings_panel.xml`, `MainActivity.kt`):**
  - **`50 MP` (predefinito):** mantiene sempre lo scatto reale **`50 MP HI RES` (> 8000 px) + Ultra HDR** anche di notte.
  - **`Auto`:** con buona luce scatta in **`50 MP HI RES`**, mentre con poca luce (`ISO ≥ 550` o esposizione `≥ 1/26 s`) passa automaticamente al **`12 MP` Google HDR+ multi-frame** per la massima nitidezza notturna.

## Novità v6.04 (`versionCode = 118`)
- **Fix definitivo scatti reali `50 MP / 48 MP HI RES` sui Pixel Pro multi-camera (`MainActivity.kt`, `RawCaptureHelper.kt`):**
  - **Sbloccato l'accesso ai sub-sensori fisici `MAXIMUM_RESOLUTION` dentro la multi-camera logica `"0"`:** `resolveUltraHighResTarget()` ora sonda non solo la camera logica, ma anche il sub-sensore fisico attivo (`Main 50 MP` su `1×`, `Ultrawide 48 MP` su `0,5×`, `Teleobiettivo 48 MP` su `5×`) e in `RawCaptureHelper.kt` aggancia direttamente lo stream ad alta risoluzione tramite `OutputConfiguration.setPhysicalCameraId(physId)` (con `zoom = 1.0f` sul frame fisico non ritagliato e warm-up 3A sulla lente attiva).
  - **Sonda completa sia `MAXIMUM_RESOLUTION` che `SCALER_STREAM_CONFIGURATION_MAP`:** `probeHighResJpegSpec()` e `probeHighResJpegRSpec()` riconoscono qualsiasi formato `>= 20 MP` (`4:3` `8160×6128` o `16:9` `8160×4590`) senza fallire silenziosamente se il flag `ULTRA_HIGH_RESOLUTION_SENSOR` non è replicato sulla camera logica.
  - **Conferma reale della risoluzione salvata (`HI RES` + `Ultra HDR`):** `CaptureOutcome` verifica le dimensioni effettive del file JPEG/MPO salvato mostrando in barra di stato `Foto 50 MP HI RES Ultra HDR salvata` (e l'eventuale motivo esatto se l'HAL dovesse rifiutare la sessione) così in Google Foto compare subito il badge **`HI RES`** insieme a **`Ultra HDR`**.
  - Esteso il fallback lossless `UltraHdrGainmapSynthesizer` anche alla modalità **Notturna** quando Ultra HDR 10-bit è attivo.

## Novità v6.03 (`versionCode = 117`)
- **Transizione barra zoom 100% fluida a 120Hz nel passaggio Foto ↔ Video ↔ Ritratto ↔ Macro — zero scatti e zero testo tagliato (`SlidingLensCapsuleDrawable.kt`, `MainActivity.kt`, `activity_main.xml`):**
  - **Eliminata la causa della troncatura (`0,5` → `5`, `10` → `1`) e del micro-blocco:** rimossa l'animazione di `layoutParams.width` su `lensCapsule` (che causava 40+ `requestLayout()` al secondo e tagliava i tasti esterni durante l'espansione).
  - **Nuovo morph FLIP su Canvas senza relayout (`startSmoothLensCapsuleMorph` + `SlidingLensCapsuleDrawable`):** lo sfondo sottovetro si espande/restringe direttamente su Canvas (`setAnimatedBgRect`), tutti i tasti sopravvissuti (`0,5 | 1× | 2 | 5`) e la pillola bianca scivolano in sincronia dalle esatte coordinate a schermo precedenti (`0 px` di salto), i nuovi tasti (`10`) compaiono con fade/pop morbido e i tasti uscenti svaniscono dolcemente come `GhostLabel` dentro la capsula vetrosa.
  - **Eliminato il blocco del Main Thread a `t = 32 ms`:** posticipato `scheduleCameraRebind` a `230 ms` nei cambi **Foto ↔ Video** (`180 ms` su Flip), così l'intera transizione UI (barra zoom, pillola bianca, carosello modalità, otturatore e mirino `4:3 ↔ 16:9`) scorre pulita a 120Hz senza venire congelata a metà dal rebind CameraX.

## Novità v6.02 (`versionCode = 116`)
- **Ultra HDR 10-bit garantito su 50 MP, 12 MP e zoom `2×`–`10×` (`UltraHdrGainmapSynthesizer.kt`, `RawCaptureHelper.kt`, `MainActivity.kt`, `AndroidManifest.xml`):**
  - **Sbloccato `OUTPUT_FORMAT_JPEG_ULTRA_HDR` su CameraX anche con `50 MP` attivo (`MainActivity.kt`):** rimosso il blocco `!useHighResPhoto` in `bindCameraUseCases()` quando è attivo lo stream rapido `useFastLiveStreamFor50Mp`, così anche tutti gli scatti `2×`, `5×` e `10×` (e gli eventuali fallback) salvano in vero Ultra HDR 10-bit hardware.
  - **Sessione dedicata single-stream `JPEG_R` a 50 MP (`RawCaptureHelper.kt`):** aggiunto il 2° tentativo single-stream `ImageFormat.JPEG_R` preceduto da warm-up 3A rapido (`380 ms`) per gli HAL Camera2 che rifiutano la combinazione simultanea `YUV + JPEG_R` a `MAXIMUM_RESOLUTION`.
  - **Motore lossless Ultra HDR Gain Map on-device (`UltraHdrGainmapSynthesizer.kt`):** su Android 14+ (API 34+), se l'HAL pubblico non espone `JPEG_R` a 50 MP (o se `ExtensionMode.AUTO` su 12 MP omette la Gain Map), genera una Gain Map morbida a 1/4 risoluzione (blur separabile 2-pass, selettiva solo sulle alte luci con ombre e mezzi toni 100% intatti) e la inietta nel file JPEG/MPO (`APP1` XMP `GContainer`/`hdrgm` + `APP2` `MPF` conforme a CIPA DC-007) **senza ricomprimere i pixel primari e preservando al 100% tutti i metadati EXIF/ICC**.
  - Aggiunto `android:largeHeap="true"` in `AndroidManifest.xml` per gestire agevolmente gli scatti ad alta risoluzione.

## Novità v6.01 (`versionCode = 115`)
- **Effetto "sottovetro" trasparente omogeneo su barra zoom, carosello e Stili (`SlidingLensCapsuleDrawable.kt`, `bg_lens_capsule.xml`, `bg_pixel_floating_pill.xml`, `bg_pixel_edge_arrow.xml`, `bg_zoom_wheel.xml`):**
  - Rimosso il colore scuro opaco hardcoded (`0xCC14171D`) in `SlidingLensCapsuleDrawable.kt` che copriva la trasparenza della barra zoom.
  - Allineate tutte le barre flottanti del mirino alla stessa resa **sottovetro** (`#6E101319` + riflesso vetro superiore `#1AFFFFFF → #00FFFFFF` + bordo nitido `1 dp` `#3EFFFFFF`).
- **Animazioni elastiche e rimbalzini stile Fotocamera Pixel sulla barra zoom (`MainActivity.kt`, `activity_main.xml`):**
  - **Pillola bianca "liquida" con doppia molla (`lensPillLeadSpring` + `lensPillTrailSpring`):** scorrendo tra `0,5×`, `1×`, `2×`, `5×` e `10×` il bordo anteriore parte più veloce di quello posteriore (allungamento fluido a goccia), con micro-compressione trasversale, rimbalzino elastico all'arrivo, pop sul testo attivo e micro-rinculo tattile della capsula (`±4 dp`).
  - **Allargamento e restringimento elastico fluido ai cambi modalità (`animateLensCapsuleBoundsMorph`):** passando tra **Foto** (`5` tasti), **Video** (`4` tasti), **Ritratto/Macro** (`3` tasti) e **Frontale** (`2` tasti), la barra zoom si allarga e si stringe dolcemente con molla elastica (`lensCapsuleMorphSpring`, `370 ms`) e pop-in sui tasti che compaiono, senza deformare il testo e senza scatti secchi (sia in verticale che in orizzontale).

## Novità v6.00 (`versionCode = 114`)
- **Mirino Foto `4:3` completo vs Video `16:9` a taglio unico stile Fotocamera Pixel — con angoli arrotondati `22 dp` (`activity_main.xml`, `MainActivity.kt`, 4 nuovi scrim gradient):**
  - **Foto `4:3` completo (verticale e orizzontale):** cornice piena con margini minimi (`4 dp`), rapporto reale `3:4` in verticale (`4:3` in orizzontale) e tutti e 4 gli angoli arrotondati `22 dp` nitidi sopra la barra modalità su sfondo nero.
  - **Video `16:9` (e Foto `16:9`) a taglio unico dietro ai comandi:** `previewStage` si estende fluidamente (`ChangeBounds` `250 ms`) verso il basso in verticale (e verso destra in orizzontale) passando **dietro `modeBarHost` e `shutterRow`** fino a `2 dp` sopra lo slot nero `bottomDockSlot` (`Foto | Video` / `Stili`), mantenendo gli angoli arrotondati `22 dp` visibili su tutti e 4 i lati.
  - **Comandi trasparenti con sfumatura scura leggibile:** in `16:9`, `modeBarHost` e `shutterRow` passano a sfondo trasparente con leggero gradiente scuro (`bg_wide_*_scrim_*.xml`) in entrambi gli orientamenti, mentre `bottomDockSlot` resta nero pieno.
  - **Zero rimbalzi sulla barra zoom (`viewfinderChromeLayer`):** introdotto un livello dedicato `viewfinderChromeLayer` sempre vincolato sopra/accanto a `modeBarHost`, contenente `zoomControlContainer`, `pixelStylesOverlay`, `quickShareDock` e `verticalZoomTrack`. Passando da Foto `4:3` a Video `16:9` la capsula zoom non si muove di un solo pixel, e anche il pannello **Impostazioni** resta sempre centrato sopra `modeBarHost` senza mai sovrapporsi all'otturatore.

## Novità v5.99 (`versionCode = 113`)
- **Stili sempre puliti su `Originale` all'avvio dell'app (`MainActivity.kt`):**
  - Rimosso il ripristino automatico dell'ultimo preset/regolazione colore da `SharedPreferences` in `loadSavedPreferences()` e `savePreferences()`: ad ogni avvio `selectedPhotoStyle` parte sempre su **`Originale`** con tutti gli offset (`Luce`, `Ombre`, `Contrasto`, `Colore`, `Calore`) a `0`, pulendo anche eventuali vecchie chiavi salvate (es. `Vivido`) così l'icona Stili in alto a sinistra resta neutra e senza selezioni predefinite.

## Novità v5.98 (`versionCode = 112`)
- **Fix definitivo barra filtri/preset in alto negli Stili (`layout_pixel_styles_overlay.xml`, `MainActivity.kt`):**
  - Rimosso `android:layout_gravity="center_horizontal"` dal `LinearLayout` interno a `stylesPresetScroll` (`HorizontalScrollView`), sostituendolo con `android:layout_gravity="start|center_vertical"`: eliminato il posizionamento a coordinate X negative che nascondeva `Originale`, tagliava `Vivido` contro il bordo sinistro e lasciava un ampio spazio vuoto a destra dopo `B&N Pro`.
  - Spostato il margine orizzontale (`12 dp`) direttamente su `stylesPresetScroll` con `clipToPadding="false"` e sfumatura morbida ai bordi (`requiresFadingEdge="horizontal"`, `16 dp`), così `Originale` parte pulito a sinistra e `B&N Pro` si ferma simmetricamente a destra.
  - Aggiunto auto-scorrimento centrato `scrollActiveStylePresetIntoView()` all'apertura e al cambio stile (con `toggleStylesPresetStrip` animato in apertura e chiusura senza tagli bruschi).

## Novità v5.97 (`versionCode = 111`)
- **Animazioni 100% identiche a molla elastica tra Stili e Impostazioni — zero scatti (`activity_main.xml`, `layout_styles_panel.xml`, `MainActivity.kt`):**
  - **Eliminato il salto di altezza dello slot inferiore (`bottomDockSlot = 88 dp` fisso):** aprendo e chiudendo Stili, l'otturatore, la barra modalità e la capsula zoom non saltano più su/giù nemmeno di 1 pixel (`primaryControlsTray` resta `INVISIBLE` e fa cross-fade simultaneo con Stili).
  - **Stessa molla unificata (`panelSpringInterpolator`: `damping = 0.84`, `ω = 7.8`, `340 ms` apertura / `210 ms` chiusura):** sia **Impostazioni** che **Stili** entrano ora con lo stesso rimbalzo morbido (`scale 0.90 → 1.0`, `translationY 12dp → 0`, `alpha 0 → 1`), ingresso sfalsato del contenuto interno (`+45 ms`, `dockRowsHost` / `settingsScrollView`), micro-animazione sincronizzata delle icone in alto (`340 ms`) e rimbalzo coordinato sulla pillola superiore e sulle frecce `<` `>` nel mirino.
  - **Include integralmente tutti i fix precedenti (`v5.88`–`v5.96`)**, inclusa la nuova modalità **Macro** su lente Ultrawide 48 MP bloccata con default `1×`.

## Novità v5.96 (`versionCode = 110`)
- **Modalità Macro dedicata su lente Ultrawide 48 MP bloccata (`MainActivity.kt`):**
  - **Lente fisica Ultrawide bloccata senza salti sulla Principale:** quando entri in **Macro** (`isRearUwMacroMode()`), l'app aggancia direttamente il sensore fisico Ultrawide se apribile (`getBaseCameraSelector()`), oppure mantiene la multi-camera logica rigorosamente bloccata nel range Ultrawide (`<= 0,95×` con `extraScale` fluido in preview e ritaglio pulito in salvataggio) così lo zoom **`0,5× | 1× | 2×`** resta sempre sul Macro Focus della Ultrawide.
  - **Default `1×` (stile Pixel Macro Focus):** `getMacroTargetZoom()` parte ora a **`1×`** (ritaglio centrale `2×` sulla Ultrawide 48 MP, privo di distorsione grandangolare e senza fare ombra sul soggetto), con capsula zoom pulita **`0,5 | 1× | 2`** (senza `5×`/`10×`).
  - **Focus lock rapido pre-scatto Macro (`280 ms`):** prima di scattare in Macro esegue un rapido aggancio `FLAG_AF` sul punto mirato/toccato per massimizzare la nitidezza a distanza ravvicinata.
  - **Include integralmente tutti i fix della `v5.95`** (fix `ImageView`, fix apertura involontaria Stili/Impostazioni, Stili Pixel a 2 livelli sotto l'otturatore e Foto `4:3` di default).

## Novità v5.95 (`versionCode = 109`)
- **Fix apertura involontaria di Stili e Impostazioni all'avvio (`MainActivity.kt`):**
  - `applyOrientationLayout()` ora imposta esplicitamente `ConstraintSet.setVisibility(...)` (e ribadisce `View.GONE` dopo `applyTo`) sia per `stylesPanelInclude` che per `settingsPanelInclude`, eliminando il bug di `ConstraintSet.clear()` che li apriva da soli all'avvio.
- **Nuovi Stili stile Google Pixel Camera senza alcuna sovrapposizione sull'otturatore (`layout_styles_panel.xml`, `layout_pixel_styles_overlay.xml`, `activity_main.xml`, `MainActivity.kt`):**
  - **Dock singolo compatto sotto `shutterRow` (`bottomDockSlot`):** in verticale sostituisce il selettore Foto/Video sotto l'otturatore (~90 dp totali), lasciando **otturatore, Galleria, Condividi, Zoom+ e Cambia fotocamera sempre al 100% visibili e scoperti**.
  - **Navigazione a 2 livelli identica alla Pixel Camera:** all'apertura mostra subito la barra Stili (`Indietro | <Stile attivo> | Luce | Contrasto | Colore | Calore | Reimposta`); toccando `Indietro` scorre nella barra Controlli Rapidi (`Stili | Notturna | Ombre | Esposizione | Bilanc. bianco | Fuoco | Tempo | ISO | Reimposta`).
  - **Animazione carosello Pixel nel mirino:** pillola superiore trasparente (`Originale ⌄`, cliccabile per aprire i preset), frecce laterali `<` `>` e **swipe orizzontale sul mirino** con animazione card-slide + pop elastico al cambio stile; lo **zoom resta visibile** mentre sfogli gli stili e lascia il posto allo **slider flottante trasparente stile Pixel (`− [===o===] +`)** solo quando regoli un parametro.
- **Proporzioni Foto `4:3` di default ovunque (e Video `16:9` fisso):**
  - Impostato `4:3` come default per la modalità Foto sia in verticale che in orizzontale (con `dimensionRatio="3:4"` già in XML e migrazione una tantum delle preferenze), lasciando la modalità Video sempre a `16:9`.

## Novità v5.94 (`versionCode = 108`)
- Aggiornati `versionCode` a `108` e `versionName` a `"5.94"` per evitare il conflitto con la `5.93` (`107`) già caricata su Google Play Console.
- Include integralmente tutte le modifiche e i fix della `v5.93` (`v5.88`–`v5.93`).

## Novità v5.93 (`versionCode = 107`)
- **Stili in stile Google Camera sotto l'otturatore (`MainActivity.kt`):**
  - Quando apri **Stili**, la barra modalità sparisce in dissolvenza mentre restano visibili l'otturatore, i comandi/condividi e la barra zoom nel mirino; il riquadro Stili si apre sotto l'otturatore.
  - Mantenuti tutti i fix precedenti (`v5.88`–`v5.92`).

## Novità v5.92 (`versionCode = 106`)
- **Parità completa in orizzontale (`MainActivity.kt`):**
  - In **orizzontale**, sia **Stili** che **Impostazioni** vengono riposizionati e vincolati automaticamente nell'area centrale tra `topBar` e `modeBarHost` (`12 dp` di margine su tutti i lati, `maxHeight = 330 dp` su Stili, scrim attivo su entrambi), eliminando strabordamenti o sovrapposizioni sui controlli laterali.
  - In **verticale**, **Impostazioni** resta centrato dentro `viewfinderCard` e **Stili** resta ancorato sotto l'otturatore.
  - Tutti i fix precedenti (`v5.88`–`v5.91`: Night Sight hardware, HDR+/Super-Res Zoom, frontale ISP `1,26×`, Ritratto 3D, barra Foto a 4 modalità, barra Video `Video | Video Notturno`, zoom trasparente e ancorato) restano attivi in entrambi gli orientamenti.

## Novità v5.91 (`versionCode = 105`)
- **Zoom trasparente e ancorato (zero rimbalzo tra Foto e Video):**
  - `viewfinderCard` ancorato sul bordo inferiore (`vertical_bias="1.0"`), così il passaggio `4:3 → 16:9` si espande solo verso l'alto mantenendo la barra zoom fissa e continua nella stessa identica posizione.
  - Barra zoom resa semitrasparente stile Fotocamera Pixel (`bg_lens_capsule.xml`: `#6E0F1218` con bordo sottile `#38FFFFFF`).
- **Stili spostato sotto l'otturatore stile Google Camera (`activity_main.xml`, `MainActivity.kt`):**
  - Il tasto Stili resta in alto a sinistra, ma il pannello si apre **sotto l'otturatore** lasciando il mirino completamente libero e senza scrim scuro sopra la scena.
- **Pulizia modalità Video (`activity_main.xml`, `MainActivity.kt`):**
  - Rimosse **`Panoramica`**, **`Macro`** e **`Pro`** dalla barra Video: restano **`Video | Video Notturno`** centrati.

## Novità v5.90 (`versionCode = 104`)
- **Centratura verticale perfetta del pannello Stili e animazioni anti-compenetrazione (`activity_main.xml`, `MainActivity.kt`):**
  - **Pannello Stili centrato al mezzo del mirino (`app:layout_constraintVertical_bias="0.5"`):** fluttua ora come card modale perfettamente centrata dentro `@id/viewfinderCard` (esattamente allineata al linguaggio grafico delle Impostazioni).
  - **Animazione modale sul posto (`scale 0.90 → 1.0`, `alpha 0 → 1`, micro-corsa verticale `10 dp` in apertura e `8 dp` in chiusura):** ben entro il margine inferiore (`18 dp`) tra pannello e barra modalità, eliminando al 100% qualsiasi taglio o compenetrazione sotto la barra modalità anche durante i frame di apertura e chiusura.

## Novità v5.89 (`versionCode = 103`)
- **Restyling completo, centratura perfetta e animazioni unificate per Impostazioni e Stili (`activity_main.xml`, `layout_settings_panel.xml`, `layout_styles_panel.xml`, `MainActivity.kt`, nuovi drawable):**
  - **Centratura esatta dentro il mirino (zero strabordamento):** sia `settingsPanelInclude` (`0dp × 0dp`) che `stylesPanelInclude` sono ora vincolati simmetricamente dentro `@id/viewfinderCard` con margini uniformi (`10 dp` laterali, `12 dp` sopra/sotto). Tutti e 4 gli angoli arrotondati (`24 dp`) restano sempre visibili sia in 4:3 che in 16:9, e lo `ScrollView` delle Impostazioni usa `0dp + weight=1` con sfumatura verticale così nessuna voce viene più tagliata a metà.
  - **Impostazioni ordinate in 5 sezioni a card (`bg_settings_section_card.xml`):**
    1. **SCATTO RAPIDO** (Flash • Timer • Griglia e livella)
    2. **FOTOGRAFIA E HDR** (Risoluzione foto • Proporzioni • Ultra HDR 10-bit • Recupero Ombre HDR+ • RAW / JPEG)
    3. **OTTIMIZZAZIONE E LENTI** (Sensore attivo • Messa a fuoco automatica • Colore uniforme lenti • Stabilizzazione ottica)
    4. **VIDEO** (Risoluzione video • Fotogrammi FPS • Codec video • Qualità foto e video)
    5. **COMANDI E INTERFACCIA** (Pulsante Zoom+ • Feedback aptico • Tasti volume)
  - **Design 100% omogeneo + Scrim di chiusura (`bg_unified_panel.xml`, `panelBackdropScrim`):** Impostazioni e Stili condividono ora lo stesso sfondo scuro arrotondato (`24 dp`), maniglia superiore cliccabile e card interne uniformi; toccando fuori dal pannello il menu si chiude dolcemente e la capsula lenti `0,5..10×` sparisce in dissolvenza per non disturbare dietro i menu.
  - **Animazioni identiche e curate su Stili e Impostazioni (`MainActivity.kt`):** stessa coreografia di ingresso/uscita (`translationY 40dp → 0`, `scale 0.93 → 1.0`, `alpha 0 → 1` in `340 ms` + ingresso sfalsato del contenuto), micro-animazioni sulle icone in alto (`ivSettingsIcon` ruota di `90°`, `ivStylesIcon` inclina il secchiello di `-20°`) e transizione verticale morbida dentro Stili al cambio strumento (`selectDockTool`).
  - **Include tutti i fix precedenti (`v5.81`–`v5.88`):** Google Night Sight hardware, HDR+/Super-Res Zoom, frontale nativo ISP `1,26×` + HDR+ istantaneo, Ritratto 3D ML Kit + 48-tap IGN, barra Foto pulita a 4 modalità e plancia squircle simmetrica.

## Novità v5.88 (`versionCode = 102`)
- **Pulizia barra modalità Foto (`activity_main.xml` + `MainActivity.kt`):**
  - Rimosse le modalità **`Aggiungimi`**, **`HDR+`**, **`Pro`** e **`Lunga esp.`** dalla barra modalità Foto: restano solo le 4 modalità essenziali e perfettamente centrate (**`Notturna | Ritratto | Foto | Macro`**).
- **Fix critico Foto Notturna (`ExtensionMode.NIGHT` Google Night Sight hardware) (`MainActivity.kt`):**
  - Binding 100% pulito per le Google Vendor Extensions (`NIGHT`, `AUTO`, `HDR`): rimossi `Camera2Interop.Extender`, `PREFER_CAPTURE_RATE_OVER_HIGHER_RESOLUTION` e override `Camera2CameraControl` durante le estensioni, più retry dedicato bare su `effectiveSelector` così **Google Night Sight** si aggancia regolarmente su `0,5×–10×` senza fallire silenziosamente (confermato da ` • Night Sight` in barra di stato).
  - Vero fallback notturno OIS (`+4` step EV + `applyNightFallbackToneBoostInPlace`) qualora `ExtensionMode.NIGHT` non fosse disponibile su una lente/dispositivo.
- **Foto normali posteriori (`0,5× / 1× / 2× / 5× / 10×`) (`MainActivity.kt`):**
  - Sbloccato `ExtensionMode.AUTO` (Google HDR+ & Super-Res Zoom) su Pixel in 12 MP senza scartarlo per l'Ultra HDR, evitando anche il remosaic singolo frame 50 MP sugli zoom `>= 1,8×`.
  - Focus lock rapido pre-scatto (`300 ms`) esteso anche alle Foto normali a `5×` e `10×`, più `applyAdaptiveStillDetailInPlace()` (recupero soft alte luci TV/finestre, leggero calore naturale e micro-nitidezza adattiva per focale con deadzone anti-rumore).
- **Camera frontale Foto normali + Ritratto (`0,7× / 1×`) (`MainActivity.kt` + `PortraitBokehEngine.kt`):**
  - Scatto frontale sempre via pipeline nativa CameraX HDR+ multi-frame istantanea (`~10,5 MP`, eliminata la riapertura lenta 42 MP remosaic che causava mosso e grana sul soffitto a `0,7×`).
  - Zoom hardware nativo ISP calibrato `~1,26×` sul `1×` frontale (inquadratura identica alla Fotocamera Pixel e piena risoluzione ISP, rimosso il ritaglio software `1,43×` via `BitmapRegionDecoder`).
  - Rifinitura dedicata Ritratto frontale (`isFrontCamera`): micro-nitidezza selettiva più incisiva su occhi/ciglia/capelli (`fgSharpAmount = 0.44`, deadzone `2.2`) e filtro `cleanUpperHeadSpikes()` per eliminare micro-spigoli scuri sul profilo superiore della testa.

## Novità v5.87 (`versionCode = 101`)
- **Rifinitura finale Ritratto 1:1 Fotocamera Pixel (`1×`, `2×`, `5×`) (`MainActivity.kt`, `PortraitBokehEngine.kt`, `PortraitDepthMapEngine.kt`):**
  - **Focus lock pre-scatto sul `5×` in Ritratto (`MainActivity.kt`):** prima di scattare a `5×` in modalità Ritratto, l'app esegue un rapido aggancio AF (`FLAG_AF`, timeout massimo `380 ms`) esattamente sul punto mirato/toccato e riduce a `160 ms` il refocus all'arrivo sul tasto `5`, eliminando gli scatti ravvicinati fuori fuoco/micromossi sul periscopio.
  - **Taratura `Auto` 1:1 sulla Fotocamera Pixel (`PortraitBokehEngine.kt`):** sfocato `Auto` più sobrio e naturale su `1×` (`focalFactor = 0.50`), `2×` (`0.92`, raggio primi piani `-25%` così lo sfondo resta coerente senza fondersi) e `5×` (`0.74` per integrarsi con la profondità di campo ottica del periscopio), mantenendo invece l'intensità piena sulle scelte manuali (`f/2.8`, `f/2.0`, `f/1.4`).
  - **Capelli fini + micro-nitidezza selettiva sul soggetto (`PortraitDepthMapEngine.kt` + `PortraitBokehEngine.kt`):** `Guided Filter` più fine sulle persone (`radius = 4`, `eps = 0.0010`), protezione più naturale del piano d'appoggio/cuscino a `1×` e nuovo *Unsharp Mask* 3×3 anti-rumore con buffer scorrevole a 3 righe (~48 KB RAM, zero OOM) applicato esclusivamente sul piano nitido (`Z <= 0.12`) per eguagliare la definizione HDR+ su capelli, orecchini e tessuti senza toccare lo sfondo bokeh.

## Novità v5.86 (`versionCode = 100`)
- **Fix definitivi modalità Ritratto 1× / 2× / 5× (`PortraitBokehEngine.kt` v4, `PortraitDepthMapEngine.kt` v2, `MainActivity.kt`):**
  - **Stop ai falsi positivi di `SelfieSegmenter` + priorità intelligente a `SubjectSegmentation`:** introdotta la validazione spaziale `isTrustworthyPersonMask()` (controllo copertura centrale, punto di fuoco e scarto dei lembi marginali sui bordi come tovaglie/tende color incarnato) e confronto diretto con `SubjectSegmentation`, così il soggetto centrale (es. sedia/oggetto) non viene mai più sfocato per errore.
  - **Guardia anti-errore sul punto di fuoco (`computeFocusPlaneDepthCheck`):** controlla la profondità finale `Z` sul punto mirato/toccato prima di applicare il bokeh; se la maschera lascerebbe fuori fuoco il soggetto principale, in `Auto` lascia intatto lo scatto nitido originale (zero foto rovinate).
  - **Taratura ottica realistica su `1×` grandangolo:** `focalFactor` calibrato (`0.58` in Auto, `0.72` in Manuale) con protezione più ampia e graduale del piano d'appoggio (piastrelle/pavimento nitidi attorno alla base del soggetto e sfocatura morbida verso lo sfondo come su Fotocamera Pixel).
  - **Modalità dedicata Profondità Ottica 3D su `5×` e oggetti traforati (`buildOpticalDefocusForegroundMask`):** quando il soggetto ravvicinato tocca i bordi e lo sfondo filtra tra gli spazi (es. stecche di legno, rami, foglie), estrae la maschera nitida direttamente dal defocus ottico reale della lente rifinito sui 3 canali colore, applicando bokeh pulito negli interstizi mentre il primo piano resta nitido.

## Novità v5.85 (`versionCode = 99`)
- **Mappa di Profondità 3D Continua On-Device + ML Kit Subject Segmentation per oggetti e vetro (`PortraitDepthMapEngine.kt`, `PortraitBokehEngine.kt` v3, `MainActivity.kt`, `AndroidManifest.xml`, `app/build.gradle.kts`):**
  - **Segmentazione neurale on-device su QUALSIASI oggetto (`com.google.android.gms:play-services-mlkit-subject-segmentation:16.0.0-beta1`):** affianca ML Kit Selfie Segmentation (persone/capelli) con il modello neurale Google per oggetti, candele in vetro, fiori, piatti e animali (zero peso extra nell'APK grazie a Google Play Services + pre-riscaldamento automatico in background entrando in Ritratto + selezione mirata del soggetto toccato via tap-to-focus).
  - **Nuova Mappa di Profondità 3D Continua (`PortraitDepthMapEngine.kt`):** fonde la segmentazione neurale con il **defocus ottico reale multi-scala** già catturato dalla lente e la **geometria del piano d'appoggio** (tovaglia, tavolo, pavimento), mantenendo nitidi sia l'oggetto sia la superficie/riflessi attorno alla base e sfocando gradualmente solo le zone più lontane (stile Fotocamera Pixel, zero effetto ritaglio piatto).
  - **Bokeh DSLR 48-tap IGN in luce lineare (`renderLinear3DDepthDiscBokeh`):** spirale di Vogel a 48 campioni con jitter rotazionale *Interleaved Gradient Noise* per pixel (dischi bokeh perfettamente setosi anche a `f/1.4`), raggio *Circle-of-Confusion* continuo guidato dalla mappa `Z(x, y)`, guardia di occlusione 3D anti-alone e compositing continuo riga per riga (zero OOM, EXIF e *gain map* Ultra HDR 10-bit intatti).

## Novità v5.84 (`versionCode = 98`)
- **Fix definitivo bug grafici capsula zoom & cambio modalità `Ritratto ↔ Foto ↔ Notturna` (`MainActivity.kt` + `activity_main.xml`):**
  - **Esclusi `zoomControlContainer`, `lensCapsule` e `portraitBokehControls` da `AutoTransition` (`animateLayoutChange`):** eliminata alla radice la desincronizzazione causata da `ChangeBounds`/`Fade` durante il passaggio tra 3 tasti (`1 | 2 | 5` in Ritratto) e 5 tasti (`0,5 | 1 | 2 | 5 | 10` in Foto), che bloccava il pallino bianco sul tasto sbagliato (cerchio bianco vuoto) facendo sparire il numero `5×` o `2×` (testo scuro su sfondo scuro) e rendendo semi-trasparente la barra `Sfocato`.
  - **Riallineamento sincrono pre-draw + tracking per singolo pulsante (`setupSlidingLensCapsule`, `snapLensIndicatorToActiveButton`, `syncAllLensTextColorsImmediate`):** ogni tasto lente aggiorna istantaneamente il rettangolo del pallino bianco e i colori di tutti i numeri al variare delle proprie coordinate e prima del primo frame disegnato (`OnPreDrawListener`), rendendo impossibile qualsiasi desincronizzazione.
  - **Transizione zoom fluida all'ingresso in Ritratto (`selectPhotoMode`):** lo zoom ora scorre fluidamente verso `2×` senza scatti secchi, e rifinito lo spacing interno dell'icona `Zoom+`.
- **Upgrade di qualità DSLR del motore Ritratto / Bokeh (`PortraitBokehEngine.kt` v2):**
  - **Bokeh ottico reale su disco circolare in luce lineare (`renderLinearOpticalDiscBokeh`):** conversione in luce lineare (`gamma 2.2` con LUT 16K a zero errori sulle ombre) + 40 campioni a spirale di Vogel su disco circolare con raggio continuo per pixel guidato dalla profondità e boost speculare delle luci alte (veri dischi bokeh luminosi su lucine, lampioni e riflessi anziché sfocatura piatta).
  - **Scontorno bordi ad alta precisione (`512 px` + `guidedFilterMultiChannel` a 3 canali colore + `cleanPersonMaskMorphology`):** separa capelli, occhiali e abiti dallo sfondo usando sia luminanza che cromaticità (`R-G`, `B-Y`), chiudendo micro-fori interni e rimuovendo puntini isolati nello sfondo, con leggera separazione tonale stile Fotocamera Pixel.

## Novità v5.83 (`versionCode = 97`)
- **Plancia otturatore simmetrica e omogenea a 5 elementi squircle (`activity_main.xml`, `MainActivity.kt`, nuovi drawable):**
  - **Tasti esterni più grandi (`62×62 dp` in verticale, `60×60 dp` in orizzontale, raggio `18 dp`):** Galleria e Cambia Fotocamera (`ivSwitchIcon` `30 dp`) ingranditi per un migliore bilanciamento visivo rispetto ai tasti interni.
  - **Condividi e Zoom+ gemelli centrati simmetricamente rispetto all'otturatore (`50×50 dp`, raggio `14 dp`, `bg_squircle_inner.xml` / `bg_squircle_inner_active.xml`):** sganciato `btnQuickShareToggle` dal vecchio gruppo laterale così Condividi (a sinistra) e Zoom+ (a destra) hanno esattamente la stessa forma, dimensione e distanza dal tasto scatto sia in verticale che in orizzontale.
  - **Nuovo pulsante `Zoom+` con icona lente `+` dedicata (`ic_zoom_plus.xml`) + scritta compatta:** stile 100% omogeneo con le icone Condividi e Cambia Fotocamera, con inversione colore bianca/scura e lettura zoom live durante il trascinamento verticale.

## Novità v5.82 (`versionCode = 96`)
- **Restyling plancia otturatore e selettore Foto/Video minimal stile Google Camera (`activity_main.xml`, `MainActivity.kt`, nuovi drawable):**
  - **Rimosso il pulsante Magic Capture (`btnMagicCapture`):** plancia inferiore più pulita e spaziosa in verticale e orizzontale.
  - **Otturatore più grande (`90 dp`, riga `102 dp`):** leggermente ingrandito per un feeling più solido e comodo a una mano.
  - **Galleria e Cambia Fotocamera ingranditi e squircle (`58×58 dp`, angoli arrotondati `16 dp`):** sostituiti i vecchi cerchi con quadrati arrotondati stile Google Camera (`bg_squircle_button.xml` / `bg_squircle_button_active.xml`), con icona `ivSwitchIcon` a `28 dp`.
  - **Selettore inferiore Foto | Video solo icone minimal (`132×44 dp`, `ic_mode_photo.xml` + `ic_mode_video.xml`):** rimosse le scritte «Foto» e «Video» a favore dei soli simboli fotocamera e videocamera con animazione fluida di tinting del colore (sia in verticale che in orizzontale).

## Novità v5.81 (`versionCode = 95`)
- **Icona Stili in alto a sinistra aggiornata (`ic_styles.xml`, `ic_styles_dark.xml`, `ic_dock_styles.xml`):**
  - Sostituita la vecchia icona con i 3 cursori nel pulsante `Stili` in alto a sinistra con la stessa icona del **secchiello colore con goccia** presente nel pannello Stili (sia in versione bianca a riposo che scura quando il pulsante è attivo), centrata otticamente nel cerchio (`translateY = 3.5`).

## Novità v5.80 (`versionCode = 94`)
- **Ritratto 1:1 stile Fotocamera Pixel: step `1 | 2× | 5` + Sfocato `Auto` adattivo sul soggetto + scelta manuale (`PortraitBokehEngine.kt` + `MainActivity.kt` + `activity_main.xml`):**
  - **Capsula lenti Ritratto `1 | 2 | 5`:** nascosti `0,5` e `10` in modalità Ritratto posteriore (con ingresso automatico su `2×`, range continuo `1×–5×` e riallineamento istantaneo al passaggio Foto ↔ Ritratto), esattamente come nella Fotocamera Pixel.
  - **Nuova modalità Sfocato `Auto` (default) + Manuale (`f/2.8` • `f/2.0` • `f/1.4`):**
    - In **`Auto`**, `PortraitBokehEngine` analizza il soggetto inquadrato (copertura e distanza della persona via ML Kit oppure salienza/separazione dell'oggetto sul punto di fuoco) e la focale attiva (`1×`, `2×`, `5×`) per dosare in automatico la sfocatura ottica (più cremosa sui primi piani e a `2×`/`5×`, più leggera sulle figure intere); se inquadri una scena vuota senza soggetto distinto (es. pavimento o muro), evita sfocature artificiali lasciando intatto lo scatto ISP/Ultra HDR originale.
    - Con **`f/2.8`**, **`f/2.0`** o **`f/1.4`** resta sempre disponibile il controllo manuale diretto dell'intensità dello sfocato.
  - **Caduta di profondità ottica a doppio stadio (`renderDualDepthAntiHaloBokeh`):** sfocatura progressiva morbida vicino al piano del soggetto fino al bokeh cremoso sullo sfondo lontano, eliminando l'effetto ritaglio piatto.

## Novità v5.79 (`versionCode = 93`)
- **Modalità Ritratto con vero sfocato ottico AI (persone e oggetti, posteriore e frontale) (`PortraitBokehEngine.kt` + `MainActivity.kt` + `activity_main.xml`):**
  - **Motore `PortraitBokehEngine.kt`:** integra Google ML Kit Selfie Segmentation (`com.google.mlkit:segmentation-selfie:16.0.0-beta6`, 100% on-device offline) per scontornare persone/volti e un fallback automatico geodetico guidato da bordi + tap-to-focus per oggetti, fiori e animali.
  - **Rifinitura bordi + Bokeh anti-alone:** Guided Filter su luminanza per capelli e contorni puliti, sfocatura ottica normalizzata a 3 passaggi che esclude i pixel del soggetto dallo sfondo (zero aloni) con *highlight bloom* sui punti luce e compositing riga per riga a zero OOM (mantenendo EXIF e *gain map* Ultra HDR 10-bit).
  - **Barra rapida Sfocato in Ritratto (`portraitBokehControls`):** 3 livelli di sfocatura selezionabili direttamente sopra la capsula lenti — **`f/2.8` (Leggera)**, **`f/2.0` (Media, default)** e **`f/1.4` (Intensa)** — salvati nelle preferenze e senza mai bloccare i 60 fps del mirino né forzare rebind nel passaggio Foto ↔ Ritratto.

## Novità v5.78 (`versionCode = 92`)
- **Capsula lenti Video 1:1 stile Fotocamera Pixel (`0,5 | 1 | 2 | 5` senza tasto `10`) (`MainActivity.kt`):**
  - Rimosso il pulsante `10` dalla capsula lenti in modalità **Video** (ora mostra esattamente **`0,5 | 1× | 2 | 5`** come sulla Fotocamera Pixel, mantenendo il tasto `10` in modalità Foto e lo zoom continuo fino a `20×` via pinch/rotella/Zoom+ in Video).
  - Formattazione pulita dentro la pillola `5` per zoom continui `>= 10×` in Video (`10×`, `20×`) e riallineamento istantaneo di simmetria capsula, lunghezza ghiera zoom e pillola bianca scorrevole nel passaggio Foto ↔ Video.

## Novità v5.77 (`versionCode = 91`)
- **Fix definitivo anti-lag e zero freeze da 200 ms sui cambi lente `0,5× ↔ 1× ↔ 2× ↔ 5× ↔ 10×` (`MainActivity.kt`):**
  - **Eliminato il doppio flush Camera2 HAL sui cambi lente (`evaluatePhotoPreviewFpsTelemetry` + `liveTelemetryCallback`):** in modalità Foto viene ora bloccato al bind un unico range adattivo 60 Hz condiviso da tutte le lenti (es. `[15, 60]` / `[24, 60]` / `[30, 60]`, identico alla Fotocamera Pixel) senza mai mutare `CONTROL_AE_TARGET_FPS_RANGE` al volo quando si passa tra `0,5×`, `1×`, `5×` e `10×` (causa diretta dei 27 freeze da 175–258 ms misurati nei test).
  - **Stream live veloce anche in modalità 50 MP (`useFastLiveStreamFor50Mp`):** sui Pixel/Android 12+ con sensore `ULTRA_HIGH_RESOLUTION`, il mirino e `ImageCapture` live restano agganciati allo stream rapido `PREFER_CAPTURE_RATE_OVER_HIGHER_RESOLUTION` mentre lo scatto continua a salvare i veri **50 MP (`8160×6128`)** tramite `captureMaxRes50MpPhoto()`.
  - **Zero stalli GPU `RenderEffect` in Foto su Pixel:** con Stile `Originale` su Pixel, `shouldApplyColorPipeline(forStillPhoto = true)` lascia lavorare nativamente l'armonizzazione multi-camera Tensor senza creare/distruggere `RenderEffect` su `PreviewView` a ogni cambio lente.
  - **Stop freeze `258 ms` su `10×`:** rimosso il trigger AF invasivo su cambio sensore fisico in `liveTelemetryCallback` e portato il debounce del micro-nudge AF teleobiettivo a `420 ms` (annullato istantaneamente su tap rapidi).

## Novità v5.76 (`versionCode = 90`)
- **Stop pop-up ritardato su `0,5× ↔ 1×` e cambi lente reattivi a zero lag iniziale (`MainActivity.kt`):**
  - **Colore sincronizzato sul sensore fisico reale (`lastConfirmedPhysicalId`):** `getCurrentActiveLensColorSlot()` legge prima l'ID fisico realmente attivo in `liveTelemetryCallback` e aggiorna la matrice colore esattamente sul fotogramma dello switch hardware, eliminando il flash di tinta anticipato prima che lo zoom parta.
  - **Stop doppio pop-up su `0,5× → 1×`:** rimosso il refocus AF ritardato (`140 ms`) fuori dal teleobiettivo (mantenuto solo da `4,2×` in su per il periscopio `5×`/`10×`) e anticipato l'attraversamento della soglia `1,00×` durante la corsa (`>= 0,92×`) così l'HAL commuta UW → Principale in movimento anziché 200 ms dopo a mirino fermo.
  - **Zero pausa iniziale e 60 fps prioritari anche con Ultra HDR:** nuova curva a partenza immediata senza ease-in morto (`PathInterpolator(0.12, 0.08, 0.24, 1.0)`, `initialFrac = 0.06f`, durata `265–385 ms`) e priorità al range `[60, 60]` anche con Ultra HDR attivo (con fallback automatico a `[30, 60]` se l'HAL non lo regge).
  - **Pillola bianca fluida garantita a 120 Hz (`moveLensPillIndicatorTo`):** ridisegno esplicito `binding.lensCapsule.postInvalidateOnAnimation()` a ogni frame dell'animazione e crossfade morbido del colore testo (`ArgbEvaluator`) mentre la pillola bianca scivola tra i tasti lente.

## Novità v5.75 (`versionCode = 89`)
- **Cambi lente fluidi 1:1 stile Fotocamera Pixel su tutta la gamma `0,5× ↔ 1× ↔ 2× ↔ 5× ↔ 10×` (`MainActivity.kt`):**
  - **Eliminato lo stallo GPU nascosto durante i cambi lente:** rimosso il readback sincrono `binding.previewView.bitmap` chiamato da `maybeCaptureZoomMapReference()` sul main thread durante gli zoom `0,5×..10×` (ora scatta solo in prossimità del PiP `>= 15×` e mai durante una transizione animata).
  - **Curva zoom ricalibrata 1:1 sulla Fotocamera Pixel (`330–450 ms`, `PathInterpolator(0.32, 0, 0.18, 1)`):** distribuisce lo zoom su 10–20 frame morbidi e continui invece della vecchia frustata da 3 frame secchi su `1× ↔ 2×` e `5× ↔ 10×`, con micro-spinta iniziale dolce (`initialFrac = 0.025f`).
  - **Fix pillola bianca scorrevole nella capsula lenti (`moveLensPillIndicatorTo`):** risolto il bug per cui la chiamata successiva di `updateLensButtonsUi()` durante `applyHybridZoom()` cancellava istantaneamente `lensPillIndicatorAnimator` (facendo teletrasportare la pillola in `0 ms`); ora la pillola scivola davvero in modo fluido (`220–300 ms`) da un tasto lente all'altro come sulla Fotocamera Pixel.

## Novità v5.74 (`versionCode = 88`)
- **60 fps fluidi sul mirino Foto anche con Ultra HDR (10-bit) attivo (`MainActivity.kt`):**
  - Espansa la scaletta FPS adattiva a tutti i range 60 Hz dei sensori Pixel (`[30,60]`, `[24,60]`, `[15,60]`, `[12,60]`) e data priorità al range adattivo 60 fps quando Ultra HDR è attivo (con cache separata `UHDR` vs `SDR`).
  - Rimosso il salto rigido a `Range(30, 30)` nel 1° fallback di `bindCameraUseCases()`, provando prima il miglior range adattivo 60 fps + Ultra HDR e ricadendo a 30 fps solo come secondo step.
- **Cambi lente `0,5× ↔ 1× ↔ 2× ↔ 5× ↔ 10×` più fluidi e sincronizzati (`MainActivity.kt`):**
  - Impulso zoom immediato a `t = 0` (`initialFrac = 0.08f`), curva più pronta (`PathInterpolator(0.18, 0, 0, 1)`), pacing HAL allineato a 60 Hz (`16 ms`) e salto pulito delle micro-bande di confine tra sensori (`0,96..1,03×` e `4,82..5,08×`) per eliminare micro-blocchi ed esitazioni.
  - Durata della pillola bianca sincronizzata 1:1 con lo zoom e leggero `startDelay` (`24 ms`) allineato alla latenza della pipeline camera.
- **Fuoco rapido e affidabile a `5×` e `10×` anche su soggetti ravvicinati (`MainActivity.kt`):**
  - Aggiunto trigger AF centrale mirato (`FLAG_AF` senza alterare AE, auto-cancel `1,4 s`) subito al termine dei salti a `5×`/`10×`, sui cambi di zona ottica e al completamento del cambio sensore fisico in teleobiettivo.

## Novità v5.73 (`versionCode = 87`)
- **Video Rapido QuickTake 1:1 stile Fotocamera Pixel (`MainActivity.kt` + `activity_main.xml` + nuovi drawable):**
  - **Otturatore rosso pieno con anello grigio antracite (`bg_shutter_quick_hold.xml`):** tenendo premuto il tasto Foto, l'otturatore diventa il classico grande disco rosso pieno circondato dall'anello grigio scuro della Fotocamera Pixel (che si trasforma in quadrato rosso di Stop `bg_shutter_quick_locked.xml` quando blocchi mani libere).
  - **Lucchetto a SINISTRA dell'otturatore (`quickVideoLockPill`, `ic_quick_lock_pixel.xml`):** cerchio grigio opaco senza bordo con lucchetto bianco pieno posizionato a sinistra dell'otturatore in verticale (e sotto in orizzontale), invisibile a riposo. Scorri **a sinistra** per agganciarlo (o toccalo direttamente) e scorri **in alto** per lo zoom continuo.
  - **Plancia nera pulita + pillola timer rossa sotto l'otturatore (`quickVideoTimerPill`):** durante il Video Rapido barra superiore, capsula zoom, carosello modalità, galleria, switch camera e selettore Foto/Video spariscono con dissolvenza su sfondo nero puro, lasciando visibili solo lucchetto, otturatore rosso e la pillola rossa `00:01` con icona videocamera bianca lampeggiante sotto l'otturatore.

## Novità v5.72 (`versionCode = 86`)
- **Fix Ultra HDR (10-bit) reale a 12 MP (`MainActivity.kt`):**
  - Risolto il conflitto silenzioso con `ExtensionMode.AUTO`: quando **Ultra HDR (10-bit)** è attivo e l'estensione `AUTO` non espone `OUTPUT_FORMAT_JPEG_ULTRA_HDR`, GcamPro passa automaticamente alla pipeline CameraX nativa (`CAPTURE_MODE_MAXIMIZE_QUALITY + OUTPUT_FORMAT_JPEG_ULTRA_HDR`) invece di disattivare l'Ultra HDR di nascosto.
  - Preservato `OUTPUT_FORMAT_JPEG_ULTRA_HDR` anche nel primo fallback di `bindCameraUseCases()`, impedito il reset silenzioso in `inspectCameraCapabilities()` e reso il badge `• Ultra HDR` nella barra di stato 100% aderente allo stato reale dello stream.
- **Supporto Ultra HDR (`ImageFormat.JPEG_R`, Android 14+) anche a 50 MP nativi (`RawCaptureHelper.kt` + `MainActivity.kt`):**
  - Aggiunto `getUltraHighResJpegRSize()` e doppio tentativo trasparente in `captureUltraHighResJpegSync()` (`JPEG_R` 50 MP se esposto dal sensore, fallback automatico a `JPEG` 50 MP standard con indicazione chiara in Impostazioni).
- **Nuovo interruttore opzionale «Recupero Ombre HDR+» (`layout_settings_panel.xml` + `MainActivity.kt`):**
  - Apre in modo naturale le ombre scure (es. interno camino) e aggiunge un leggero micro-contrasto locale su luminanza senza aloni, lavorando su 3 righe alla volta (~96 KB RAM anche su 50 MP, zero OOM) e preservando la *gain map* Ultra HDR sia in orizzontale che in verticale (senza corruzione degli offset MPF).

## Novità v5.71 (`versionCode = 85`)
- **Upgrade Qualità Fotografica HDR+ & Veri 50 MP / 42 MP (`MainActivity.kt` + `RawCaptureHelper.kt` + `LensColorHarmonizer.kt`):**
  - **Google HDR+ nativo (`ExtensionMode.AUTO`) in Foto Standard:** attivato automaticamente sui Pixel in Foto 12 MP (quando non sono attivi controlli manuali Pro) con fusione multi-frame hardware, supporto Ultra HDR e passaggio automatico a Camera2 diretto se apri o modifichi i controlli Pro.
  - **Scatto sempre `CAPTURE_MODE_MAXIMIZE_QUALITY`:** rimosso lo ZSL a singolo fotogramma in favore della pipeline multi-frame ad alta qualità; separazione netta tra ISP Foto (controllo pieno Tensor ISP + `CONTINUOUS_PICTURE`) e ISP Video (`FAST` + `EDGE_MODE_OFF` al buio mantenuti intatti su Video e Video Rapido).
  - **Zero schiacciamento ombre e zero ricompressione JPEG su `1×`:** rimosso il bias `-1 EV` e la curva low-light dagli scatti fotografici della lente principale `1×`, salvando il JPEG puro dell'ISP con EXIF e gainmap Ultra HDR 100% intatti.
  - **Veri 50 MP / 48 MP / 42 MP (`SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION`, Android 12+):** aggiunto `captureUltraHighResJpegSync()` in `RawCaptureHelper.kt` per scattare alla risoluzione nativa reale del sensore (es. `8160×6128` su Pixel 11 Pro XL) quando CameraX resta sul binning a 12 MP, con fallback trasparente in caso di incompatibilità.

## Novità v5.70 (`versionCode = 84`)
- **Fix fasce verdi/viola corrotte nel Video Rapido da Foto (`MainActivity.kt`):** rimosso il triple-stream `Preview (4:3) + ImageCapture ZSL + VideoCapture (16:9)` in modalità Foto che causava disallineamento stride YUV sull'encoder H.264 nei cambi lente (`0.5× ↔ 1× ↔ 5×`). Ora tenendo premuto l'otturatore l'app passa con uno snapshot 1:1 senza flash nero a una sessione video pulita a 2 stream (`Preview 16:9 + VideoCapture 16:9`, 30 fps fissi e `PREVIEW_STABILIZATION` sincronizzata, zero `ImageCapture`/ZSL) e rientra in Foto allo stop.
- **Fix lucchetto visibile in sovraimpressione nella schermata principale (`MainActivity.kt`):** corretto il reset automatico della visibilità causato da `ConstraintSet.clear(R.id.quickVideoLockPill)` in `applyOrientationLayout()`, imponendo `View.GONE` di default così il lucchetto compare **solo** mentre tieni premuto l'otturatore per registrare un Video Rapido e scompare completamente a riposo (lasciando `Zoom+` libero).

## Novità v5.69 (`versionCode = 83`)
- **Fix gesture Video Rapido da Foto (`setupShutterTouchControl` + `activity_main.xml`):**
  - **Zoom esclusivamente in avanti:** lo zoom si attiva solo trascinando il dito chiaramente **in avanti verso il mirino** (cono direzionale stretto `forwardDelta >= 22dp` e prevalenza verticale/avanti `> 1.35×` rispetto allo spostamento laterale), mai lateralmente o all'indietro.
  - **Lucchetto sempre raggiungibile e cliccabile:** spostato `quickVideoLockPill` in primo piano (`elevation = 12dp`, `translationZ = 8dp`) con `splitMotionEvents = true` su `shutterRow` e `btnOneHandZoom` reso temporaneamente `INVISIBLE` e non cliccabile finché il video non è bloccato. Il lucchetto ora si attiva **sia scorrendo il dito sopra di esso** (anche dopo aver già zoomato) **sia toccandolo direttamente con un secondo dito**.

## Novità v5.68 (`versionCode = 82`)
- **Video Rapido da modalità Foto (QuickTake stile Google Camera / iPhone):**
  - **Tieni premuto l'otturatore** in modalità Foto (`>= 250 ms`) per avviare subito la registrazione video senza cambiare modalità (avvio istantaneo a zero latenza con `VideoCapture` pre-agganciato in Foto standard + fallback automatico su 50 MP / Ultra HDR / Estensioni).
  - **Zoom continuo tenendo premuto:** muovi il dito in avanti verso il mirino (verso l'alto in verticale, verso sinistra in orizzontale) per zoomare fluidamente fino a `20×` in perfetta corrispondenza con il video salvato, o indietro per ridurre.
  - **Lucchetto mani libere (`quickVideoLockPill`):** scorri il dito verso il lucchetto (a destra in verticale, in alto in orizzontale) per bloccare la registrazione e sollevare il dito continuando a registrare direttamente in modalità Foto.
  - **Stop immediato sull'otturatore:** se non bloccato il video si ferma rilasciando il dito; se bloccato, un semplice tap sull'otturatore rosso (o tasto volume) ferma e salva l'MP4 in `DCIM/GcamPro` aprendo il dock condivisione rapida.

## Novità v5.67 (`versionCode = 81`)
- **Supporto hardware completo e riconoscimento automatico Xiaomi 13T Pro (`corot`: `23078PND5G` Global/EU, `23088PND5R` JP, `A301XM` SoftBank):**
  - Profilo Leica Vario-Summicron dedicato in `Pixel11LensCatalog.kt`: Principale **50 MP Sony IMX707** (`24 mm`, `f/1.9`, OIS, PDAF, Macro, `4K 60fps` / `8K 24fps`), Teleobiettivo 2× **50 MP OmniVision OV50D** (`50 mm`, `f/1.9`, PDAF, EIS), Ultra-grandangolare 0.6× **12 MP OmniVision OV13B** (`15 mm`, `f/2.2`, FF, EIS, `30 fps`) e Frontale **20 MP Sony IMX596** (`26 mm`, `f/2.2`, FF, `1080p 30fps`), con esclusione automatica del Redmi K60 Ultra (`23078RKD5C`).
  - Scansione sicura degli ID ausiliari Xiaomi/HyperOS (`discoverRearSensors`) per rilevare le caratteristiche fisiche di UW e Tele anche quando nascosti da `cameraIdList`.
  - Calibrazione cromatica dedicata giorno/notte `CalibrationPreset.XIAOMI_13T_PRO` in `LensColorHarmonizer.kt` per uniformare OV13B, OV50D e IMX596 al Master Sony IMX707.
  - Gestione automatica `8K 24fps` posteriore e blocco sicuro `1080p 30fps` sulla fotocamera frontale.

## Novità v5.66 (`versionCode = 80`)
- **PiP Zoom >= 15x con vero Doppio Stream Fisico Camera2 stile Google Camera (`DualStreamZoomController` + `ZoomMinimapView`):** eliminata completamente la scia a mosaico. Sopra i `15x` su dispositivi `LOGICAL_MULTI_CAMERA` (come Pixel 11 Pro XL) l'app apre in parallelo lo stream logico zoomato (`15x–30x` + GPU fino a `120x`) e un secondo stream fisico hardware ampio (`OutputConfiguration.setPhysicalCameraId`, prioritariamente Tele `5x` nativo con auto-verifica via `TotalCaptureResult` e fallback su Principale `1x`) proiettato direttamente in un `TextureView` hardware live nel riquadro PiP, sia in Foto (scatto JPEG diretto) che in Video (registrazione `MediaRecorder` continua).
- **Fallback pulito a zero scia:** sui dispositivi single-stream o durante registrazioni CameraX avviate a `1x`, il PiP rimuove definitivamente il mosaico a timbri e mostra un feed live pulito a pieno riquadro senza residui o bordi grigi.

## Novità v5.65 (`versionCode = 79`)
- **Condivisione 1-click diretta nelle Storie di Instagram (Foto e Video):** toccando l'icona Instagram nel dock rapido Social l'app apre direttamente l'editor delle **Storie di Instagram** saltando il selettore intermedio (Storie / Feed / Reels / Chat), tramite risoluzione diretta dell'Activity Storie (`StoryShareHandlerActivity`) con fallback ufficiale `com.instagram.share.ADD_TO_STORY` e concessione automatica dei permessi URI.

## Novità v5.64 (`versionCode = 78`)
- **Workflow GitHub Actions AAB per Play Console (`.github/workflows/build-aab.yml`):** compilazione release `gradle bundleRelease` con rilevamento automatico NDK, simboli di debug nativi `FULL`, `mapping.txt` R8/ProGuard e firma automatica con `jarsigner` tramite i secrets GitHub (`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`).
- **Include tutti gli upgrade completi da v5.61 (`vc75`):** motore automatico low-light `LowLightFluidityEngine`, shader GPU OpenGL ES condiviso `AppleGradeVideoEffect`, calibrazione adattiva 4 sensori `LensColorHarmonizer`, foto ZSL fluide e fix mirino PiP zoom live `>= 15x` (`ZoomMinimapView`).

## Novità v5.63 (`versionCode = 77`)
- **Fix Mirino PiP Zoom >= 15x Live e Mobile stile Google Camera (`ZoomMinimapView` + `MainActivity`):** risolto il bug dell'anteprima fissa nel riquadro Picture-in-Picture sia in Foto che in Video. L'anteprima nel riquadro PiP ora scorre in tempo reale a 60–120 Hz con il giroscopio 3D (con FOV calibrato separatamente per 16:9 e 4:3), riceve un feed live continuo a 30 fps a zero allocazioni dal `TextureView` (che aggiorna e dipinge in tempo reale il mosaico panoramico infinito senza mai restare congelato su vecchi scatti) e mantiene il rettangolo giallo centrato con micro-inerzia di stabilizzazione.

## Novità v5.62 (`versionCode = 76`)
- **Motore automatico `LowLightFluidityEngine` (senza toggle UI):** calcola in tempo reale l'`EV100` dai metadati Camera2 (con apertura per singola lente, warmup AE iniziale di 2 frame, filtro EMA e isteresi temporale `1.35s`) per mantenere range FPS rigidi `[30, 30]` / `[60, 60]` sia in Foto che in Video, con guardia telemetrica anti-drop dedicata ai 60 fps al buio.
- **Shader GPU OpenGL ES `AppleGradeVideoEffect` condiviso tra Preview e VideoCapture:** applica in tempo reale su anteprima e video MP4 registrato (SDR) il denoising edge-aware solo sulla crominanza YCbCr (zero impastamento sulla luminanza), la matrice cromatica unificata multi-lente + Stili e la curva tonale filmica con neri puliti e roll-off morbido sulle alte luci.
- **Calibrazione adattiva giorno/notte Pixel 11 Pro XL (`LensColorHarmonizer`):** bilanciamento dinamico continuo sui 4 sensori (Principale 50 MP, Ultra-wide 48 MP, Teleobiettivo 48 MP e Frontale 42 MP) per eliminare dominanti fredde/verdi in bassa luce anche senza Modalità Notturna.
- **Scatto Foto ZSL fluido & ISP anti-lag:** Zero-Shutter-Lag automatico (`CAPTURE_MODE_ZERO_SHUTTER_LAG`) sugli scatti standard 12 MP quando supportato (con fallback `MAXIMIZE_QUALITY`), `NOISE_REDUCTION_MODE_FAST` + `EDGE_MODE_OFF` in bassa luce sul flusso live, stabilizzazione anteprima hardware (API 33+) anche sulla frontale in Video, antibanding 50 Hz prioritario e blocco AWB automatico durante registrazione video al buio.

# GcamPro v5.52 (Catalogo Completo Lenti Google Pixel 8 / 8a / 8 Pro / 9a / 9 Pro / 9 Pro XL / 10 / 10 Pro / 10 Pro XL / 11 / 11 Pro / 11 Pro XL)

App fotocamera Android nativa in Kotlin basata su **CameraX 1.4.1** con profili ottici calibrati per 12 modelli Google Pixel.

## Modelli supportati in `Pixel11LensCatalog.kt`
- **Serie Pixel 8:**
  - **Pixel 8 (`shiba`):** 50 MP `f/1.68` OIS + 12 MP UW `0.5x` AF/Macro + 10.5 MP Front (`4K60`)
  - **Pixel 8a (`akita`):** 64 MP `f/1.89` OIS + 13 MP UW `0.5x` FF (`4K30`) + 13 MP Front (`30fps`)
  - **Pixel 8 Pro (`husky`):** 50 MP `f/1.68` OIS + 48 MP UW `0.5x` `f/1.95` AF/Macro + 48 MP Tele `5x` `f/2.8` OIS + 10.5 MP Front AF (`4K60`)
- **Serie Pixel 9:**
  - **Pixel 9a (`tegu`):** 48 MP `f/1.7` OIS/Macro + 13 MP UW `0.5x` FF (`4K30`) + 13 MP Front (`4K30`)
  - **Pixel 9 Pro (`caiman`) & Pixel 9 Pro XL (`komodo`):** 50 MP `f/1.68` OIS + 48 MP UW `0.5x` `f/1.7` AF/Macro + 48 MP Tele `5x` `f/2.8` OIS + 42 MP Front AF (`4K60`)
- **Serie Pixel 10:**
  - **Pixel 10 (`frankel`):** 48 MP `f/1.7` OIS/Macro + 13 MP UW `0.6x` `f/2.2` FF (`4K30`) + 10.8 MP Tele `5x` `f/3.1` OIS + 10.5 MP Front AF (`4K60`)
  - **Pixel 10 Pro (`blazer`) & Pixel 10 Pro XL (`mustang`):** 50 MP `f/1.68` OIS + 48 MP UW `0.5x` `f/1.7` AF/Macro + 48 MP Tele `5x` `f/2.8` OIS + 42 MP Front AF (`4K60`)
- **Serie Pixel 11:**
  - **Pixel 11, Pixel 11 Pro & Pixel 11 Pro XL** con calibrazione dedicata + fallback automatico Camera2 (`AUTO_HARDWARE`).

## Novità v5.48 (`versionCode = 62`)
- **Carosello Zoom integrato stile Pixel:** pressione prolungata/trascinamento su qualsiasi lente apre il righello direttamente nella barra sensori con pillola chiara live sopra (`1×`, `2×`, `5×`...) e rientro automatico dopo ~2 secondi.
- **Stabilizzazione dello zoom (Zoom Stabilization):** appare in sincronia con il mirino PiP da `15x` in su; attiva automaticamente la stabilizzazione anteprima hardware (API 33+ + OIS) e, al tocco sull'icona mano, blocca l'inquadratura con compensazione giroscopica anti-vibrazione in tempo reale.
- **Dock Stili completa stile Google Camera:** `Stili`, `Foto Notturna`, `Ombre`, `Esposizione`, `Bilanciamento bianco`, `Messa a fuoco`, `Tempo di esposizione`, `ISO` e `Reimposta`.

## Novità v5.49 (`versionCode = 63`)
- **Suite Magic Capture (Pixel 11 / 11 Pro / 11 Pro XL):** tasto dedicato accanto all'otturatore con anello luminoso multicolore animato durante la cattura.
- **Video + Foto AI simultanee:** registra video stabilizzato mentre l'algoritmo on-device analizza nitidezza, esposizione, movimento e stabilità giroscopica per salvare automaticamente gli scatti migliori; tasto **Istantanea manuale** a destra durante la registrazione.
- **Video Boost (4K 10-bit HDR) & Pro Stable Video:** controllo rapido per riprese HDR 10-bit e stabilizzazione avanzata OIS + Preview Stabilization.
- **Auto Edit & Selettore Fotogrammi HD:** miglioramento automatico degli scatti migliori, limite clip 2 min/illimitato, scelta **Avvio rapido (Launch Mode)** (`Foto / Video / Magic Capture`) ed estrattore fotogrammi HD dall'ultima clip registrata.

## Novità v5.50 (`versionCode = 64`)
- **Motore Zoom Continuo 120Hz stile iPhone (`0.5x -> 120x`):**
  - Interpolazione logaritmica smorzata su **Choreographer VSync 120Hz** per un movimento morbido e privo di scatti sia su carosello, pinch, Zoom+ che sul tocco degli step (`0.5`, `1x`, `2x`, `5x`, `10x`).
  - **Camera2 Zero-Latency Zoom Override (`CONTROL_SETTINGS_OVERRIDE_ZOOM`, Android 14+):** elimina il ritardo di coda tra dito e anteprima del sensore.
  - **Ponte GPU Predittivo 120Hz:** compensa in tempo reale lo scarto tra zoom richiesto e frame hardware confermato dal sensore (`CaptureResult.CONTROL_ZOOM_RATIO`), mantenendo il passaggio fluido anche oltre la soglia hardware `30x -> 120x`.
  - **Crossfade Ottico Seamless (`ivZoomSeamOverlay`) con isteresi anti-rimbalzo:** maschera la pausa hardware del cambio lente fisica (`0.5x <-> 1x` e `1x <-> 5x`) con una dissolvenza continua sincronizzata al frame esatto di attivazione del nuovo sensore (`LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID`).

## Novità v5.51 (`versionCode = 65`)
- **Zoom Fotocamera Frontale 120Hz Zero-Lag (`0,7× ↔ 1×` stile Pixel stock):**
  - Eliminato il vecchio `ValueAnimator` che saturava la coda Camera2 HAL ogni 12 ms (`~83 req/s`), causa del ritardo e degli scatti nel passaggio `0.7x ↔ 1x`.
  - In modalità Foto (`0.7x..1.05x`) il sensore frontale da 42 MP resta agganciato sul grandangolo nativo e il passaggio `0,7× ↔ 1×` gira su **Choreographer VSync 120Hz GPU** a latenza zero, invertibile istantaneamente anche con tocchi rapidi consecutivi.
  - Ritaglio centrale `BitmapRegionDecoder` ad alta efficienza allo scatto `1×` (metà RAM su 42 MP, EXIF preservati, zero upscaling inutile).
  - In Video frontale e pinch `> 1.05x`, zoom unificato su motore 120Hz + cadenza HAL pulita 30Hz + `CONTROL_SETTINGS_OVERRIDE_ZOOM` (Android 14+) + ponte GPU predittivo.
  - Pillole frontali `0,7× / 1` ↔ `0,7 / 1×` stile Google Camera senza badge ridondante in alto e senza `requestLayout` inutili a ogni frame.

## Novità v5.52 (`versionCode = 66`)
- **Qualità Massima Foto e Video (Cinema ISP & Bitrate):**
  - Pipeline ISP Camera2 al massimo livello hardware su tutti i sensori supportati (`COLOR_CORRECTION_HIGH_QUALITY`, `ABERRATION_HIGH_QUALITY`, `SHADING_HIGH_QUALITY`, `TONEMAP_HIGH_QUALITY`, `HOT_PIXEL_HIGH_QUALITY`, `DISTORTION_CORRECTION_HIGH_QUALITY`, `AE_ANTIBANDING_AUTO`).
  - Bitrate video ad alta definizione (fino a **80 Mbps in 4K 60fps** e **100 Mbps in 8K** con fallback automatico sicuro) + sincronizzazione zoom **60 Hz (16 ms)** nei video a 60 fps.
  - Scatto fotografico **JPEG 100** (post-processing a qualità 98) con preservazione del **Gainmap Ultra HDR** su Android 14+ e ISP HQ anche negli scatti RAW+JPEG.
- **Motore Colore Uniforme Multi-Lente (`LensColorHarmonizer.kt`):**
  - Calibrazione ottica incrociata normalizzata sul sensore Principale `1x` per **Ultra-grandangolare (`0.5x/0.6x`)**, **Teleobiettivo (`5x/10x+`)** e **Frontale (`0.7x/1x`)**.
  - Telemetria live `COLOR_CORRECTION_GAINS` (`RggbChannelVector`): misura in tempo reale lo scarto cromatico al cambio fisico di lente e applica una compensazione continua senza sbalzi.
  - **Ponte AWB hardware (650 ms)** automatico su ogni cambio lente + modalità **Blocco WB** continuo in registrazione video (stile Pro Video iPhone) per eliminare ogni salto di colore anche dentro il file `.mp4`.

## Novità v5.60 (`versionCode = 74`)
- **Supporto Hardware Completo OnePlus 13R (`giulia` — `CPH2645` / `CPH2647` / `CPH2691`):**
  - **Grandangolo principale `1x` (24 mm):** **50 MP Sony LYT-700** (`1/1.56"`, `f/1.8`, **OIS + EIS**, AF, `4K 60/30 fps`).
  - **Teleobiettivo ottico `2x` (47 mm):** **50 MP Samsung ISOCELL JN5 (`S5KJN5`)** (`1/2.75"`, `f/2.0`, AF, EIS, `4K 60/30 fps`, ritaglio ottico **4x**).
  - **Ultra-grandangolare `0.6x` (16 mm, 112°):** **8 MP** (`1/4"`, `f/2.2`, fuoco fisso, EIS, max `30 fps`, macro sulla lente principale).
  - **Selfie anteriore:** **16 MP** (`1/3.09"`, `f/2.4`, 82°, fuoco fisso, EIS, max `1080p 30 fps`).
  - **Rilevamento ausiliario OxygenOS/Camera2:** scansione automatica `cameraIdList` + `physicalCameraIds`, zone ottiche dinamiche per teleobiettivo `2x`, capsula lenti adattiva (`0,6 | 1 | 2 | 4 | 10`), limiti automatici video (`no 8K`, `Front max 1080p30`) e preset cromatico dedicato in `LensColorHarmonizer.kt`.

## Novità v5.61 (`versionCode = 75`)
- **Supporto Hardware Completo OnePlus Ace 5 Cina (`PKG110` / `giuliac`) — anche con firmware OnePlus 13R (OxygenOS 16):**
  - **Grandangolo principale `1x` (24 mm):** **50 MP Sony IMX906** (`f/1.8`, **OIS + EIS**, AF, `4K 60/30 fps`).
  - **Ultra-grandangolare `0.6x` (16 mm, 112°):** **8 MP** (`f/2.2`, fuoco fisso, EIS, max `30 fps`).
  - **Macro dedicata:** **2 MP** (`f/2.4`, fuoco fisso) — isolata dai moduli `>= 5 MP` così non viene mai scambiata per un teleobiettivo; selezionabile via pulsante **`Mac`** in *Impostazioni → Sensore attivo* quando esposta da OxygenOS.
  - **Selfie anteriore:** **16 MP** (`f/2.4`, fuoco fisso, EIS, max `1080p 30 fps`).
  - **Riconoscimento smart su firmware convertito:** se un Ace 5 monta OxygenOS 16 del 13R (che riporta `CPH2645`/`OnePlus 13R`/`giulia` in `Build.MODEL`), GcamPro verifica i sensori fisici reali via Camera2 (presenza macro `<= 4 MP` o assenza tele `>= 8 MP` con UW presente) e attiva automaticamente il profilo **`OnePlus Ace 5 (FW 13R)`**, tenendo `2x` come ritaglio in-sensor sul 50 MP IMX906 e senza `8K` o `4K` frontale.
