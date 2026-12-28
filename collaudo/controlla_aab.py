#!/usr/bin/env python3
"""
Controlla un AAB prima di caricarlo su Google Play: identità, versione, firma e librerie native.

  python3 controlla_aab.py nuovo.aab --bundletool bundletool.jar [--prima vecchio.aab ...]

Stampa una tabella e finisce con errore se qualcosa impedirebbe la pubblicazione. Mostra solo l'impronta pubblica del
certificato, mai le password.
"""
import argparse
import re
import struct
import subprocess
import sys
import zipfile

PACKAGE = "com.nico.gcampro"


def call(*args):
    """Esito (True = riuscito) e testo di un comando."""
    p = subprocess.run(args, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=600)
    return p.returncode == 0, p.stdout.decode("utf-8", "replace")


def out(*args):
    return call(*args)[1]


def manifest(jar, aab, xpath):
    # Solo la risposta: gli avvisi di Java escono a parte e non vanno letti come valori
    p = subprocess.run(["java", "-jar", jar, "dump", "manifest", "--bundle", aab, "--xpath", xpath],
                       stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=600)
    return next((x.strip() for x in p.stdout.decode("utf-8", "replace").splitlines() if x.strip()), "?")


def certificate(aab):
    t = out("keytool", "-printcert", "-jarfile", aab)
    m = re.search(r"SHA256:\s*([0-9A-F:]{95})", t)
    return m.group(1) if m else None


def load_alignment(data):
    """Allineamento dei segmenti caricabili di una libreria: Android 15+ chiede 16 KB a 64 bit."""
    if data[:4] != b"\x7fELF":
        return None
    wide = data[4] == 2
    if wide:
        start = struct.unpack_from("<Q", data, 32)[0]
        size, count = struct.unpack_from("<HH", data, 54)
    else:
        start = struct.unpack_from("<I", data, 28)[0]
        size, count = struct.unpack_from("<HH", data, 42)
    found = []
    for i in range(count):
        o = start + i * size
        if struct.unpack_from("<I", data, o)[0] == 1:
            found.append(struct.unpack_from("<Q", data, o + 48)[0] if wide else struct.unpack_from("<I", data, o + 28)[0])
    return wide, min(found) if found else 0


def describe(jar, aab):
    libs = {}
    with zipfile.ZipFile(aab) as z:
        names = z.namelist()
        for n in names:
            m = re.match(r"base/lib/([^/]+)/([^/]+\.so)$", n)
            if m:
                libs[(m.group(1), m.group(2))] = load_alignment(z.read(n))
        size = sum(i.compress_size for i in z.infolist())
        mapping = "BUNDLE-METADATA/com.android.tools.build.obfuscation/proguard.map" in names
    return {
        "package": manifest(jar, aab, "/manifest/@package"),
        "code": manifest(jar, aab, "/manifest/@android:versionCode"),
        "name": manifest(jar, aab, "/manifest/@android:versionName"),
        "min": manifest(jar, aab, "/manifest/uses-sdk/@android:minSdkVersion"),
        "target": manifest(jar, aab, "/manifest/uses-sdk/@android:targetSdkVersion"),
        "debug": manifest(jar, aab, "/manifest/application/@android:debuggable"),
        "cert": certificate(aab), "libs": libs, "mb": size / 1e6, "mapping": mapping,
    }


def main():
    a = argparse.ArgumentParser()
    a.add_argument("aab")
    a.add_argument("--bundletool", required=True)
    a.add_argument("--prima", nargs="*", default=[], help="AAB già caricati, per confrontare firma e versione")
    a = a.parse_args()

    now = describe(a.bundletool, a.aab)
    # Conta l'esito del comando, non il testo: l'elenco dei file può contenere la parola "error" anche se va tutto bene
    valid, details = call("java", "-jar", a.bundletool, "validate", "--bundle", a.aab)
    signed = "jar verified" in out("jarsigner", "-verify", a.aab)
    bad64 = [f"{abi}/{lib}" for (abi, lib), r in now["libs"].items() if r and r[0] and r[1] < 16384]
    abis = sorted({abi for abi, _ in now["libs"]})

    rows, errors = [], []

    def row(what, value, ok=True):
        rows.append(f"| {what} | {value} | {'ok' if ok else 'ERRORE'} |")
        if not ok:
            errors.append(what)

    row("applicationId", now["package"], now["package"] == PACKAGE)
    row("versionCode", now["code"], now["code"].isdigit())
    row("versionName", now["name"])
    row("Android minimo / obiettivo", f"{now['min']} / {now['target']}")
    row("Versione di debug", "no" if now["debug"] in ("?", "false") else now["debug"], now["debug"] in ("?", "false"))
    row("Struttura (bundletool validate)", "valida" if valid else " ".join(details.split())[-200:], valid)
    row("Firma", "verificata" if signed else "assente", signed)
    row("Certificato SHA-256", f"`{now['cert']}`", bool(now["cert"]))
    row("Tipi di processore", ", ".join(abis) or "nessuna libreria nativa", not abis or "arm64-v8a" in abis)
    row("Pagine da 16 KB (librerie a 64 bit)", "tutte allineate" if not bad64 else ", ".join(bad64), not bad64)
    row("Mappa R8 per leggere i crash", "presente" if now["mapping"] else "assente", now["mapping"])
    row("Dimensione", f"{now['mb']:.1f} MB")
    for path in a.prima:
        old = describe(a.bundletool, path)
        label = f"{old['name']} (versionCode {old['code']})"
        row(f"Stessa app della {label}", old["package"], old["package"] == now["package"])
        row(f"Stesso certificato della {label}", "sì" if old["cert"] == now["cert"] else f"no: `{old['cert']}`", old["cert"] == now["cert"])
        row(f"versionCode più alto della {label}", f"{now['code']} > {old['code']}", int(now["code"]) > int(old["code"]))

    print("### Controllo dell'AAB\n\n| Voce | Valore | Esito |\n|---|---|---|\n" + "\n".join(rows))
    if errors:
        print("\nDa correggere prima di caricarlo: " + ", ".join(errors))
        sys.exit(1)


if __name__ == "__main__":
    main()
