# Starter R8 rules. Every block exists because a minified build broke without it. Delete blocks for libraries you do not use.
# After editing: build assembleRelease and run templates/scripts/check-release-dex.sh. Never trust a green unit-test run.

# kotlinx.serialization: keep the generated serializers of our @Serializable DTOs (replace the package).
-keepattributes *Annotation*, InnerClasses, Signature, RuntimeVisibleAnnotations
-dontnote kotlinx.serialization.**
-keep,includedescriptorclasses class com.erisdor.gnotes.model.**$$serializer { *; }
-keepclassmembers class com.erisdor.gnotes.model.** { *** Companion; }
-keepclasseswithmembers class com.erisdor.gnotes.model.** { kotlinx.serialization.KSerializer serializer(...); }

# Retrofit (only if used): keep annotated interface methods + generic signatures.
-keepattributes Exceptions
-if interface * { @retrofit2.http.* <methods>; }
-keep,allowobfuscation interface <1>
-keep,allowobfuscation,allowshrinking class kotlin.coroutines.Continuation
-dontwarn javax.annotation.**
-dontwarn org.codehaus.mojo.animal_sniffer.IgnoreJRERequirement

# OkHttp optional TLS providers.
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Plain-Java libraries that create classes by name (Class.forName / ServiceLoader). Example that crash-looped a release:
# Eclipse Paho MQTT. R8 sees no caller, strips the no-arg constructors -> ExceptionInInitializerError on first use.
# -keep class org.eclipse.paho.client.mqttv3.** { *; }
# -dontwarn org.eclipse.paho.**

# Components the system or a library instantiates by name from the manifest or a work request (R8 sees no caller).
-keep class * extends androidx.glance.appwidget.GlanceAppWidgetReceiver { <init>(); }
-keep class * extends androidx.glance.appwidget.action.ActionCallback { <init>(); }
-keep class * extends androidx.work.ListenableWorker { <init>(android.content.Context, androidx.work.WorkerParameters); }
-keep class * extends android.service.quicksettings.TileService { <init>(); }
# One line per manifest receiver / service / activity you add that is not covered above, e.g. the updater's install receiver:
-keep class com.erisdor.gnotes.update.UpdateInstallReceiver { <init>(); }
