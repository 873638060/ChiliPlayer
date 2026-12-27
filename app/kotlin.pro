# Preserve Android components, callbacks and exact JNI names. Only trim unused runtime code.
-dontobfuscate
-dontoptimize
-keep class car.salt.player.** { *; }
-keep class com.un4seen.bass.** { *; }
-keepattributes Signature,InnerClasses,EnclosingMethod,Exceptions,SourceFile,LineNumberTable,RuntimeVisibleAnnotations
-dontwarn org.jetbrains.annotations.**
-dontwarn org.intellij.lang.annotations.**
