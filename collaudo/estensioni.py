#!/usr/bin/env python3
"""
Dà al telefono emulato una Notturna "del produttore", come quella dei Pixel: gli emulatori non ne hanno.

Compila una piccola libreria androidx.camera.extensions.impl, quella che ogni produttore scrive per il suo telefono
(https://source.android.com/docs/core/camera/camerax-vendor-extensions), la mette tra quelle di sistema e riavvia. La
ripresa è quella normale: serve a provare l'app quando la sessione della fotocamera la gestisce il telefono.

L'emulatore va avviato con -writable-system. Poi, in qualunque momento:
  adb shell setprop debug.gcampro.muta 1     la Notturna non dice con quale zoom riprende ogni fotogramma
"""
import os
import re
import subprocess
import sys
import tempfile
import time

NAME = "androidx.camera.extensions.impl"
HEAD = f"""package {NAME};
import android.content.Context;
import android.hardware.camera2.*;
import android.media.Image;
import android.util.*;
import android.view.Surface;
import java.util.*;
import java.util.concurrent.Executor;
"""
KEYS = "java.util.List<Pair<Integer, Size[]>>"
JAVA = {
    # Le interfacce sono quelle pubblicate da Android, versione 1.4
    "CaptureStageImpl": "public interface CaptureStageImpl { int getId(); List<Pair<CaptureRequest.Key, Object>> getParameters(); }",
    "ExtenderStateListener": """public interface ExtenderStateListener {
        void onInit(String id, CameraCharacteristics c, Context context); void onDeInit();
        CaptureStageImpl onPresetSession(); CaptureStageImpl onEnableSession(); CaptureStageImpl onDisableSession(); int onSessionType(); }""",
    "ProcessorImpl": "public interface ProcessorImpl { void onOutputSurface(Surface s, int format); void onResolutionUpdate(Size size); void onImageFormatUpdate(int format); }",
    "ProcessResultImpl": """public interface ProcessResultImpl { void onCaptureCompleted(long timestamp, List<Pair<CaptureResult.Key, Object>> result);
        void onCaptureProcessProgressed(int progress); }""",
    "CaptureProcessorImpl": """public interface CaptureProcessorImpl extends ProcessorImpl {
        void process(Map<Integer, Pair<Image, TotalCaptureResult>> r); void process(Map<Integer, Pair<Image, TotalCaptureResult>> r, ProcessResultImpl c, Executor e);
        void onPostviewOutputSurface(Surface s); void onResolutionUpdate(Size size, Size postview);
        void processWithPostview(Map<Integer, Pair<Image, TotalCaptureResult>> r, ProcessResultImpl c, Executor e); }""",
    "PreviewImageProcessorImpl": """public interface PreviewImageProcessorImpl extends ProcessorImpl { void process(Image i, TotalCaptureResult r);
        void process(Image i, TotalCaptureResult r, ProcessResultImpl c, Executor e); }""",
    "RequestUpdateProcessorImpl": "public interface RequestUpdateProcessorImpl extends ProcessorImpl { CaptureStageImpl process(TotalCaptureResult r); }",
    "PreviewExtenderImpl": f"""public interface PreviewExtenderImpl extends ExtenderStateListener {{
        enum ProcessorType {{ PROCESSOR_TYPE_REQUEST_UPDATE_ONLY, PROCESSOR_TYPE_IMAGE_PROCESSOR, PROCESSOR_TYPE_NONE }}
        boolean isExtensionAvailable(String id, CameraCharacteristics c); void init(String id, CameraCharacteristics c);
        CaptureStageImpl getCaptureStage(); ProcessorType getProcessorType(); ProcessorImpl getProcessor(); {KEYS} getSupportedResolutions(); }}""",
    "ImageCaptureExtenderImpl": f"""public interface ImageCaptureExtenderImpl extends ExtenderStateListener {{
        boolean isExtensionAvailable(String id, CameraCharacteristics c); void init(String id, CameraCharacteristics c);
        CaptureProcessorImpl getCaptureProcessor(); List<CaptureStageImpl> getCaptureStages(); int getMaxCaptureStage();
        {KEYS} getSupportedResolutions(); {KEYS} getSupportedPostviewResolutions(Size size); Range<Long> getEstimatedCaptureLatencyRange(Size size);
        List<CaptureRequest.Key> getAvailableCaptureRequestKeys(); List<CaptureResult.Key> getAvailableCaptureResultKeys();
        boolean isCaptureProcessProgressAvailable(); Pair<Long, Long> getRealtimeCaptureLatency(); boolean isPostviewAvailable(); }}""",
    "ExtensionVersionImpl": 'public class ExtensionVersionImpl { public String checkApiVersion(String v) { return "1.3.0"; } public boolean isAdvancedExtenderImplemented() { return false; } }',
    "InitializerImpl": """public class InitializerImpl {
        public interface OnExtensionsInitializedCallback { void onSuccess(); void onFailure(int error); }
        public interface OnExtensionsDeinitializedCallback { void onSuccess(); void onFailure(int error); }
        public static void init(String version, Context context, OnExtensionsInitializedCallback c, Executor e) { e.execute(c::onSuccess); }
        public static void deinit(OnExtensionsDeinitializedCallback c, Executor e) { e.execute(c::onSuccess); } }""",
    # Da qui in poi ciò che cambia da un produttore all'altro
    "Finta": """public abstract class Finta implements ExtenderStateListener {
        private final boolean there;
        protected Finta(boolean there) { this.there = there; }
        static final CaptureStageImpl STAGE = new CaptureStageImpl() {
            public int getId() { return 0; }
            public List<Pair<CaptureRequest.Key, Object>> getParameters() { return new ArrayList<>(); } };
        static boolean silent() {
            try (Scanner s = new Scanner(Runtime.getRuntime().exec("getprop debug.gcampro.muta").getInputStream())) { return s.hasNext() && s.next().equals("1"); }
            catch (Exception e) { return false; } }
        public boolean isExtensionAvailable(String id, CameraCharacteristics c) { return there; }
        public void init(String id, CameraCharacteristics c) {}
        public void onInit(String id, CameraCharacteristics c, Context context) { android.util.Log.i("NotturnaFinta", getClass().getSimpleName() + " fotocamera " + id + " muta=" + silent()); }
        public void onDeInit() {}
        public CaptureStageImpl onPresetSession() { return null; }
        public CaptureStageImpl onEnableSession() { return null; }
        public CaptureStageImpl onDisableSession() { return null; }
        public int onSessionType() { return -1; } }""",
    "FintoMirino": f"""public class FintoMirino extends Finta implements PreviewExtenderImpl {{
        protected FintoMirino(boolean there) {{ super(there); }}
        public CaptureStageImpl getCaptureStage() {{ return STAGE; }}
        public ProcessorType getProcessorType() {{ return ProcessorType.PROCESSOR_TYPE_NONE; }}
        public ProcessorImpl getProcessor() {{ return null; }}
        public {KEYS} getSupportedResolutions() {{ return null; }} }}""",
    "FintaFoto": f"""public class FintaFoto extends Finta implements ImageCaptureExtenderImpl {{
        protected FintaFoto(boolean there) {{ super(there); }}
        public CaptureProcessorImpl getCaptureProcessor() {{ return null; }}
        public List<CaptureStageImpl> getCaptureStages() {{ return new ArrayList<>(Collections.singletonList(STAGE)); }}
        public int getMaxCaptureStage() {{ return 1; }}
        public {KEYS} getSupportedResolutions() {{ return null; }}
        public {KEYS} getSupportedPostviewResolutions(Size size) {{ return null; }}
        public Range<Long> getEstimatedCaptureLatencyRange(Size size) {{ return null; }}
        public List<CaptureRequest.Key> getAvailableCaptureRequestKeys() {{ return new ArrayList<>(Arrays.<CaptureRequest.Key>asList(
            CaptureRequest.CONTROL_ZOOM_RATIO, CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_REGIONS, CaptureRequest.CONTROL_AF_TRIGGER,
            CaptureRequest.CONTROL_AE_REGIONS, CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, CaptureRequest.JPEG_QUALITY, CaptureRequest.JPEG_ORIENTATION)); }}
        public List<CaptureResult.Key> getAvailableCaptureResultKeys() {{
            List<CaptureResult.Key> keys = new ArrayList<>(Arrays.<CaptureResult.Key>asList(
                CaptureResult.CONTROL_AF_STATE, CaptureResult.JPEG_QUALITY, CaptureResult.JPEG_ORIENTATION, CaptureResult.SENSOR_TIMESTAMP));
            if (!silent()) keys.add(CaptureResult.CONTROL_ZOOM_RATIO);
            return keys; }}
        public boolean isCaptureProcessProgressAvailable() {{ return false; }}
        public Pair<Long, Long> getRealtimeCaptureLatency() {{ return null; }}
        public boolean isPostviewAvailable() {{ return false; }} }}""",
}
for kind in ("Night", "Auto", "Hdr", "Beauty", "Bokeh"):
    there = "true" if kind == "Night" else "false"
    JAVA[kind + "PreviewExtenderImpl"] = f"public class {kind}PreviewExtenderImpl extends FintoMirino {{ public {kind}PreviewExtenderImpl() {{ super({there}); }} }}"
    JAVA[kind + "ImageCaptureExtenderImpl"] = f"public class {kind}ImageCaptureExtenderImpl extends FintaFoto {{ public {kind}ImageCaptureExtenderImpl() {{ super({there}); }} }}"


def run(*args, check=True, timeout=240):
    p = subprocess.run(args, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=timeout)
    out = p.stdout.decode("utf-8", "replace").strip()
    print("$", " ".join(args)[:140], "\n   " + out[-900:].replace("\n", "\n   ") if out else "", flush=True)
    if check and p.returncode:
        sys.exit(f"non riuscito: {args[0]} {args[1] if len(args) > 1 else ''}")
    return out


def newest(folder, *rest):
    found = sorted(os.listdir(folder), key=lambda n: [int(x) for x in re.findall(r"\d+", n)] or [0])
    return next(p for p in (os.path.join(folder, n, *rest) for n in reversed(found)) if os.path.exists(p))


def build(out):
    """Compila la libreria e ritorna il percorso del jar."""
    sdk = os.environ["ANDROID_HOME"]
    src = os.path.join(out, "src", *NAME.split("."))
    os.makedirs(src, exist_ok=True)
    for name, code in JAVA.items():
        with open(os.path.join(src, name + ".java"), "w") as f:
            f.write(HEAD + code + "\n")
    android = newest(os.path.join(sdk, "platforms"), "android.jar")
    classes = os.path.join(out, "classi.jar")
    run("javac", "-nowarn", "-source", "11", "-target", "11", "-cp", android, "-d", os.path.join(out, "cls"),
        *(os.path.join(src, n + ".java") for n in JAVA))
    run("jar", "cf", classes, "-C", os.path.join(out, "cls"), ".")
    jar = os.path.join(out, NAME + ".jar")
    run(newest(os.path.join(sdk, "build-tools"), "d8"), "--min-api", "29", "--lib", android, "--output", jar, classes)
    return jar


def booted():
    run("adb", "wait-for-device", timeout=400)
    for _ in range(200):
        if run_quiet("getprop sys.boot_completed") == "1":
            time.sleep(8)
            return
        time.sleep(2)
    sys.exit("il telefono emulato non riparte")


def run_quiet(cmd):
    return subprocess.run(["adb", "shell", cmd], stdout=subprocess.PIPE, stderr=subprocess.DEVNULL).stdout.decode().strip()


def root():
    run("adb", "root", check=False)
    time.sleep(3)
    run("adb", "wait-for-device")


def main():
    out = tempfile.mkdtemp()
    jar = build(out)
    xml = os.path.join(out, NAME + ".xml")
    with open(xml, "w") as f:
        f.write(f'<?xml version="1.0" encoding="utf-8"?>\n<permissions>\n    <library name="{NAME}" file="/system/framework/{NAME}.jar" />\n</permissions>\n')
    root()
    run("adb", "shell", "pm path com.android.cameraextensions; ls /system/framework | grep -i extensions; getprop | grep -i camera", check=False)
    run("adb", "shell", "avbctl disable-verification", check=False)
    run("adb", "disable-verity", check=False)
    run("adb", "reboot")
    time.sleep(8)
    booted()
    root()
    run("adb", "remount")
    run("adb", "push", jar, "/system/framework/")
    run("adb", "push", xml, "/system/etc/permissions/")
    run("adb", "shell", f"chmod 644 /system/framework/{NAME}.jar /system/etc/permissions/{NAME}.xml; "
                        "grep -q camerax.extensions /system/build.prop || echo ro.camerax.extensions.enabled=true >> /system/build.prop; sync")
    run("adb", "reboot")
    time.sleep(8)
    booted()
    root()
    run("adb", "shell", "input keyevent 82; wm dismiss-keyguard; settings put global window_animation_scale 0; settings put global transition_animation_scale 0", check=False)
    libs = run("adb", "shell", "pm list libraries | grep camera; getprop ro.camerax.extensions.enabled", check=False)
    if NAME not in libs:
        sys.exit("la libreria non è tra quelle del telefono")


if __name__ == "__main__":
    if len(sys.argv) > 1 and sys.argv[1] == "compila":
        print(build(sys.argv[2]))
    else:
        main()
