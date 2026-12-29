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

# Shizuku: AIDL y reflexión del provider/servicio
-keep class rikka.shizuku.** { *; }
-keep class com.frtune.toolkit.priv.IUserService { *; }
-keep class com.frtune.toolkit.priv.IUserService$* { *; }
-keep class com.frtune.toolkit.priv.UserService { *; }

# Inspector de APK (dexlib2/baksmali) y Guava: referencias opcionales ausentes en Android
-dontwarn com.google.**
-dontwarn org.jf.**
-dontwarn javax.annotation.**
-dontwarn javax.lang.model.**
-dontwarn java.lang.management.**
-dontwarn sun.misc.**
-dontwarn org.antlr.**
-dontwarn afu.org.checkerframework.**
-dontwarn org.checkerframework.**
-dontwarn jadx.**
-dontwarn java.awt.**
-dontwarn javax.imageio.**
-dontwarn javax.xml.**

# Conscrypt empaquetado (emparejamiento ADB): shims de compatibilidad ausentes + API pública.
-dontwarn com.android.org.conscrypt.**
-dontwarn org.apache.harmony.xnet.provider.jsse.**
-keep class org.conscrypt.** { *; }
