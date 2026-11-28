# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
# La regla del Companion ya no hace falta: kotlinx-serialization-common.pro la cubre con
# `-if @Serializable class **`, que además es más estrecha (solo clases serializables).
-keepclasseswithmembers class com.serverbox.model.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# JNI con el core Rust: el enlace es por nombre, R8 no puede renombrar
-keep class com.serverbox.engine.Core { *; }
-keep class com.serverbox.engine.Core$Listener { *; }
