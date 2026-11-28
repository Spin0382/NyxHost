# Reglas SOLO para release (además de proguard-rules.pro y del default optimizado,
# que ya activa -allowaccessmodification).

# Nombres de excepción legibles: varios mensajes de error de la app usan
# `e.javaClass.simpleName` ("No se pudo arrancar: …"). Acotado a las clases propias:
# el wildcard `class *` anclaba 45 tipos, entre ellos ComposeRuntimeError y
# MutationInterruptedException, que nunca se muestran y bloqueaban su optimización.
-keepnames class com.serverbox.** extends java.lang.Exception

# Stack traces útiles: conserva números de línea pero oculta el nombre real del archivo.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Aplana todos los paquetes a uno solo. Seguro aquí: no hay Class.forName de clases
# propias ni JNI, y las clases con lookups reflexivos (p. ej. las de lifecycle)
# quedan ancladas por sus propias reglas consumer.
-repackageclasses ''

# La app no loguea nada; esto elimina los Log.v/Log.d de las librerías.
-assumenosideeffects class android.util.Log {
    public static *** v(...);
    public static *** d(...);
}
