# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
# La regla del Companion ya no hace falta: kotlinx-serialization-common.pro la cubre con
# `-if @Serializable class **`, que además es más estrecha (solo clases serializables).
-keepclasseswithmembers class com.serverbox.model.** {
    kotlinx.serialization.KSerializer serializer(...);
}
