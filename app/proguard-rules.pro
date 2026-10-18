# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class com.serverbox.model.** {
    *** Companion;
}
-keepclasseswithmembers class com.serverbox.model.** {
    kotlinx.serialization.KSerializer serializer(...);
}
