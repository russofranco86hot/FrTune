# Se elimina código no usado, sin ofuscar ni optimizar: las trazas quedan legibles.
-dontobfuscate
-dontoptimize
-keep class com.frtune.toolkit.** { *; }
-keep class com.tom_roush.** { *; }
-keep class org.bouncycastle.** { *; }
-keep class org.osmdroid.** { *; }
-dontwarn org.bouncycastle.**
-dontwarn javax.naming.**
-dontwarn com.gemalto.jp2.**
