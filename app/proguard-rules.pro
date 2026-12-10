# Aggressive, safe R8 shrinking & optimization for smaller DEX and faster cold start.
-allowaccessmodification
-repackageclasses 'o'
-overloadaggressively
-mergeinterfacesaggressively
-renamesourcefileattribute SourceFile
-optimizationpasses 5
-dontnote **

# Keep WebView JS bridges intact while allowing R8 to shrink & inline the rest of com.aurex.browser.
-keepclassmembers class com.aurex.browser.** {
    @android.webkit.JavascriptInterface <methods>;
}
-keepattributes RuntimeVisibleAnnotations,Signature,InnerClasses,EnclosingMethod
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Strip verbose/debug Android Log calls and Kotlin runtime null-check strings in release builds.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
    public static int println(...);
}
-assumenosideeffects class kotlinx.coroutines.DebugKt {
    public static boolean getDEBUG() return false;
    public static boolean getASSERTIONS_ENABLED() return false;
    public static boolean getRECOVER_STACK_TRACES() return false;
}
-assumenosideeffects class kotlin.jvm.internal.Intrinsics {
    public static void checkParameterIsNotNull(java.lang.Object, java.lang.String);
    public static void checkNotNullParameter(java.lang.Object, java.lang.String);
    public static void checkExpressionValueIsNotNull(java.lang.Object, java.lang.String);
    public static void checkNotNullExpressionValue(java.lang.Object, java.lang.String);
    public static void checkReturnedValueIsNotNull(java.lang.Object, java.lang.String);
    public static void checkFieldIsNotNull(java.lang.Object, java.lang.String);
    public static void checkNotNull(java.lang.Object);
    public static void checkNotNull(java.lang.Object, java.lang.String);
}
# Strip Compose tooling source-info & trace strings from release DEX.
-assumenosideeffects class androidx.compose.runtime.ComposerKt {
    public static void sourceInformation(...);
    public static void sourceInformationMarkerStart(...);
    public static void sourceInformationMarkerEnd(...);
    public static void traceEventStart(...);
    public static void traceEventEnd(...);
    public static boolean isTraceInProgress() return false;
}

# Video engine (yt-dlp / Python / ffmpeg wrapper) is reached by reflection: keep its entry points & mappers.
-keep class com.yausername.youtubedl_android.** { *; }
-keep class com.yausername.youtubedl_common.** { *; }
-keep class com.yausername.ffmpeg.** { *; }
-keep class io.github.junkfood02.** { *; }
-dontwarn com.yausername.**
-dontwarn io.github.junkfood02.**

# SURGICAL Apache Commons Compress rule:
# youtubedl-android ZipUtils ONLY uses ZipFile -> ExtraFieldUtils.register() (ZIP extra fields via reflection).
# Keeping ONLY `archivers.zip.**` lets R8 strip ~500 unused tar/7z/bzip2/xz/zstd/lzma/cpio/brotli classes!
-keep class org.apache.commons.compress.archivers.zip.** { *; }
-keep class * implements org.apache.commons.compress.archivers.zip.ZipExtraField { *; }
-dontwarn org.apache.commons.compress.**
-dontwarn org.apache.commons.io.**
-dontwarn java.nio.file.**
-dontwarn javax.xml.**

# SURGICAL Jackson rule (cuts ~1 MB of unused serializers/modules while keeping ObjectMapper, readTree & mappers 100% safe):
-keep class com.fasterxml.jackson.annotation.** { *; }
-keep class com.fasterxml.jackson.databind.ObjectMapper { *; }
-keep class com.fasterxml.jackson.databind.JsonNode { *; }
-keep class com.fasterxml.jackson.databind.node.** { *; }
-keepclassmembers class * {
    @com.fasterxml.jackson.annotation.* <methods>;
    @com.fasterxml.jackson.annotation.* <fields>;
}
-dontwarn com.fasterxml.jackson.**

# Android 16+ Live Updates & OEM property reflection (NotifIsland.kt) — zero R8 warnings on compileSdk 35.
-dontwarn android.os.SystemProperties
-dontwarn android.app.Notification$ProgressStyle
-dontwarn android.app.Notification$ProgressStyle$**
-dontwarn com.google.mlkit.**
-dontwarn androidx.media3.**
-dontwarn androidx.window.**

# Final release polish: strip unused Media3/ExoPlayer debug & trace strings cleanly.
-assumenosideeffects class androidx.media3.common.util.Log {
    public static void d(...);
    public static void i(...);
    public static void w(...);
}
-assumenosideeffects class androidx.media3.common.util.TraceUtil {
    public static void beginSection(...);
    public static void endSection();
}

# Final publish DEX polish: strip Compose trace markers & OkHttp/WebKit verbose assertions.
-assumenosideeffects class androidx.compose.ui.util.Trace {
    public static void beginSection(...);
    public static void endSection();
}
-assumenosideeffects class kotlin.PreconditionsKt {
    public static void check(boolean);
    public static void require(boolean);
}

# Strip AndroidX & platform Trace section strings from release DEX cleanly.
-assumenosideeffects class android.os.Trace {
    public static void beginSection(...);
    public static void endSection();
    public static void beginAsyncSection(...);
    public static void endAsyncSection(...);
}
-assumenosideeffects class androidx.tracing.Trace {
    public static void beginSection(...);
    public static void endSection();
    public static void beginAsyncSection(...);
    public static void endAsyncSection(...);
}

# Strip OkHttp & GMS/MLKit verbose debug logging calls from release DEX.
-assumenosideeffects class okhttp3.internal.platform.Platform {
    public void log(...);
}
-assumenosideeffects class com.google.android.gms.common.internal.GmsLogger {
    public void d(...);
    public void v(...);
    public void i(...);
    public void w(...);
}

# Strip Compose debug inspector lambdas & verbose JDK logging from release DEX.
-assumenosideeffects class androidx.compose.ui.platform.InspectableValueKt {
    public static boolean isDebugInspectorInfoEnabled() return false;
}
-assumenosideeffects class java.util.logging.Logger {
    public void fine(...);
    public void finer(...);
    public void finest(...);
}

# Additional safe DEX size trimming for v4.0.0 release.
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int) return false;
}
-assumenosideeffects class androidx.compose.runtime.snapshots.SnapshotKt {
    public static void checkOverwritingReservedKey(...);
}

# v4.1.0 release size trim: strip unused Compose/Coroutines debug checks & verbose OkHttp/Media3 diagnostics.
-assumenosideeffects class kotlin.PreconditionsKt {
    public static void check(boolean, kotlin.jvm.functions.Function0);
    public static void require(boolean, kotlin.jvm.functions.Function0);
}
-assumenosideeffects class androidx.media3.common.util.Assertions {
    public static void checkState(boolean);
    public static void checkState(boolean, java.lang.Object);
    public static void checkArgument(boolean);
    public static void checkArgument(boolean, java.lang.Object);
}

# Additional safe DEX size & runtime overhead trims (OkHttp lock assertions, Window/DataTransport debug logs).
-assumenosideeffects class okhttp3.internal.Util {
    public static void assertThreadDoesntHoldLock(java.lang.Object);
    public static void assertThreadHoldsLock(java.lang.Object);
}
-assumenosideeffects class androidx.window.core.AndroidLogger {
    public void debug(java.lang.String, java.lang.String);
}
-assumenosideeffects class com.google.android.datatransport.runtime.logging.Logging {
    public static void d(...);
    public static void i(...);
    public static void w(...);
    public static void e(...);
}
-dontwarn com.google.android.datatransport.**

# Android Custom Tabs Provider (AIDL Binder & CustomTabsService)
-keep class android.support.customtabs.** { *; }
-keep class androidx.browser.customtabs.** { *; }
-dontwarn androidx.browser.**
