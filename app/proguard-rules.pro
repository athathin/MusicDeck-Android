# kotlinx.serialization: keep the generated serializers of the app's own classes
-keepattributes *Annotation*, InnerClasses, Signature
-keepclassmembers class com.athathin.musicdeck.** {
    *** Companion;
}
-keepclasseswithmembers class com.athathin.musicdeck.** {
    kotlinx.serialization.KSerializer serializer(...);
}
# NewPipe's extractor runs YouTube's player script in Rhino and reads JSON by reflection
-keep class org.schabi.newpipe.extractor.** { *; }
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.classfile.ClassFileWriter
-keep class com.grack.nanojson.** { *; }
-dontwarn org.mozilla.javascript.tools.**
-dontwarn java.beans.**
-dontwarn javax.script.**
-dontwarn jdk.dynalink.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn com.google.re2j.**
