# HyperDM R8 rules for the release build.
#
# Applied only to release (app/build.gradle.kts). The debug build is not minified, so
# nothing here affects it. GeckoView, Hilt, Room, Compose, OkHttp and kotlinx.coroutines
# all ship consumer rules inside their AARs/JARs; the rules below are the contracts
# HyperDM itself relies on, restated so an upstream packaging change cannot silently
# drop them.

# ---------------------------------------------------------------------------
# 1. GeckoView (org.mozilla.geckoview) and its JNI bridge
# ---------------------------------------------------------------------------
# GeckoView is entered from native code and from the WebExtension runtime. Keep the
# whole API surface (GeckoRuntime, GeckoSession, GeckoResult, WebExtension and its
# MessageDelegate/MessageSender) with member names intact.
-keep class org.mozilla.geckoview.** { *; }

# GeckoView's own consumer rules also protect these JNI targets and annotations;
# restated because members are resolved by name from C++. (Its shipped rules also
# mention org.mozilla.gecko.SysInfo, but that class is not in the pinned 161.0.20261118180411 AAR,
# so it is not restated here.)
-keep class org.mozilla.gecko.mozglue.JNIObject { *; }
-keep class * extends org.mozilla.gecko.mozglue.JNIObject { *; }
-keep @interface org.mozilla.gecko.annotation.JNITarget
-keep @org.mozilla.gecko.annotation.JNITarget class *
-keepclassmembers class * { @org.mozilla.gecko.annotation.JNITarget *; }
-keep @interface org.mozilla.gecko.annotation.WrapForJNI
-keep @org.mozilla.gecko.annotation.WrapForJNI class *
-keepclassmembers,includedescriptorclasses class * { @org.mozilla.gecko.annotation.WrapForJNI *; }
-keep @interface org.mozilla.gecko.annotation.ReflectionTarget
-keep @org.mozilla.gecko.annotation.ReflectionTarget class *
-keepclassmembers class * { @org.mozilla.gecko.annotation.ReflectionTarget *; }

# ---------------------------------------------------------------------------
# 2. WebExtension native messaging (media-observer extension)
# ---------------------------------------------------------------------------
# The extension id ("media-observer@hyperdm.local") and native app id ("hyperdm") are
# runtime strings, not class names. The Java side of the bridge is an implementation
# of WebExtension.MessageDelegate, so keep its onMessage callback from being renamed
# or merged away. The extension itself ships as an asset
# (browser/src/main/assets/extensions/hyperdm/); resource shrinking does not touch
# assets, only res/ resources.
-keepclassmembers class * implements org.mozilla.geckoview.WebExtension$MessageDelegate {
    public * onMessage(...);
}

# ---------------------------------------------------------------------------
# 3. Hilt / Dagger generated code
# ---------------------------------------------------------------------------
# Hilt generates components, entry points and module aggregators at compile time and
# resolves some of them reflectively (EntryPointAccessors / EntryPoints). Keep the
# runtime framework, the inject annotations and the generated component hierarchy.
-keep class dagger.hilt.** { *; }
-keep class javax.inject.** { *; }
-keep class * extends dagger.hilt.internal.GeneratedComponent { *; }
-keep @dagger.hilt.EntryPoint class * { *; }

# ---------------------------------------------------------------------------
# 4. Compose runtime
# ---------------------------------------------------------------------------
# androidx.compose.runtime ships its own consumer rules (assumenosideeffects for
# Composer init and keepclassmembers for the generated throw*Exception helpers).
# HyperDM uses setContent rather than XML ComposeView inflation, so no additional
# keeps are needed here.

# ---------------------------------------------------------------------------
# 5. Room (:storage - HyperDatabase, DownloadJobEntity, DownloadJobDao)
# ---------------------------------------------------------------------------
# Room resolves the generated <Database>_Impl by name at runtime and reflects over
# entities/DAOs for schema validation.
-keep class * extends androidx.room.RoomDatabase { *; }
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }

# ---------------------------------------------------------------------------
# 6. kotlinx.coroutines
# ---------------------------------------------------------------------------
# The coroutines JAR ships META-INF/proguard/coroutines.pro (ServiceLoader names,
# volatile fields, JVM-only dontwarns). R8 full mode can still remove the Android main
# dispatcher because it is discovered through META-INF/services; pin the implementation.
-keep class kotlinx.coroutines.android.AndroidDispatcherFactory { *; }

# ---------------------------------------------------------------------------
# 7. Debug-only stress harness (absent from release)
# ---------------------------------------------------------------------------
# TabStressRunner exists only in app/src/debug/kotlin/com/hyperdm/app/stress/. It is
# excluded from release by the source set, not by keep rules. MainActivity looks it up
# with Class.forName behind BuildConfig.DEBUG, so silence the expected missing-class
# note without keeping anything.
-dontwarn com.hyperdm.app.stress.TabStressRunner

# ---------------------------------------------------------------------------
# 8. JSON and OkHttp
# ---------------------------------------------------------------------------
# org.json is the Android platform implementation; there is nothing to keep.
-dontwarn org.json.**
# OkHttp's optional JVM platform integrations and providers. OkHttp ships these in
# okhttp3.pro; restated so a repackaged dependency cannot reintroduce the warnings.
-keepnames class okhttp3.internal.publicsuffix.PublicSuffixDatabase
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn javax.annotation.**
-dontwarn org.codehaus.mojo.animal_sniffer.**

# snakeyaml (transitive from GeckoView) references the desktop JDK's bean
# introspection, which does not exist on Android and is never used on device.
-dontwarn java.beans.BeanInfo
-dontwarn java.beans.FeatureDescriptor
-dontwarn java.beans.IntrospectionException
-dontwarn java.beans.Introspector
-dontwarn java.beans.PropertyDescriptor

# ---------------------------------------------------------------------------
# 9. jlibtorrent (com.frostwire.jlibtorrent) - SWIG JNI bridge
# ---------------------------------------------------------------------------
# jlibtorrent is a SWIG-generated binding: every public class is a Java-side proxy for a
# C++ object, and the native library resolves those classes and their members by name
# through JNI (NewGlobalRef / GetMethodID / GetFieldID). Renaming or stripping any of
# them breaks the binding at runtime with a NoSuchMethodError or a hard native crash,
# not a build failure - so the whole package is kept, members included.
#
# The `director` classes (SessionManager, AlertListener, TorrentPlugin, ...) are the
# reverse direction: C++ calls back into Java overrides, which R8 cannot see as live.
# Keeping all members covers them without enumerating each director interface.
-keep class com.frostwire.jlibtorrent.** { *; }
-keepclassmembers class com.frostwire.jlibtorrent.** { *; }

# The native library is loaded via System.loadLibrary and is not referenced from Java
# bytecode, so R8 cannot tell the package is used. Silence the resulting notes.
-dontwarn com.frostwire.jlibtorrent.**
