# ProGuard / R8 rules for GcamPro
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Preserve custom views inflated from XML layouts
-keep public class com.nico.pixelprocam.** extends android.view.View {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
    public <init>(android.content.Context, android.util.AttributeSet, int);
}

# Avoid false R8 warnings on optional CameraX / Camera2 APIs
-dontwarn androidx.camera.**
-dontwarn android.hardware.camera2.**
-dontwarn com.google.mlkit.**
-dontwarn com.google.android.gms.**
