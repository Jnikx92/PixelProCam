# Logo di GcamPro

L'obiettivo è un oggetto 3D vero: forma, metalli, vetri e luci sono in `scena.cpp`, la luce la calcola `motore.hpp`. Da qui escono
l'icona di sempre (Grafite), quella delle feste (con il cappello) e la copertina del Play Store.

```bash
mkdir -p /tmp/r3d && python3 testo.py                                   # le scritte sulla ghiera
g++ -O3 -march=native -fopenmp -std=c++20 -I. scena.cpp -o /tmp/r3d/scena
/tmp/r3d/scena --px 4096 --spp 7 --k 1.7 --out /tmp/r3d/grafite.raw                                   # icona, 25 minuti circa
/tmp/r3d/scena --festa 1 --px 4096 --spp 7 --k 1.7 --w 94 --cx 7.5 --cy 8 --out /tmp/r3d/natale.raw
/tmp/r3d/scena --px 1360 --spp 16 --k 1.7 --w 76 --yaw 30 --pitch 10 --out /tmp/r3d/copertina.raw     # visto di tre quarti

python3 finale.py /tmp/r3d/grafite.raw grafite4k.png 1.1                 # toglie la grana (…_pulita.raw) e compone in 4K
python3 finale.py /tmp/r3d/natale.raw natale4k.png 1.1 festa
python3 copertina.py /tmp/r3d/copertina_pulita.raw copertina.png 76      # 1024x500, più una versione doppia
python3 icone3d.py /tmp/r3d/grafite_pulita.raw /tmp/r3d/natale_pulita.raw --app .. --play icona512.png
```

- **Non compilare con `-ffast-math`**: l'albero dei triangoli non finisce mai di costruirsi.
- Icona del Play Store: 512×512, quadrato pieno, PNG a 32 bit, sotto 1 MB. Angoli tondi e ombra li mette Google.
- Copertina: 1024×500, PNG senza trasparenza. Le cose importanti stanno lontane dai bordi; niente telefoni disegnati, prezzi o
  parole come "migliore", "nuovo", "gratis".
- Il cambio dal cappello alla Grafite lo fa l'app da sola: vedi `SeasonIcon.kt`.
