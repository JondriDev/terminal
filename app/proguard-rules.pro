# Native methods are accessed via JNI by name; keep their declaring class intact.
-keep class dev.jondri.mesin.terminal.JNI {
    native <methods>;
    *;
}

# Keep callback interface used by native code (none currently, but reserved).
-keepclassmembers class * {
    native <methods>;
}

# Standard Android attribute preservation.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
