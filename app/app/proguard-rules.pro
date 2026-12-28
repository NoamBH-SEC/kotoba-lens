# R8 for release builds: unused code goes, names stay (the activity log and crash reports name classes).
-dontobfuscate
# Called from C++ by name (framegen_jni.cpp)
-keep class com.kotobalens.video.FrameGen { *; }
-keepclasseswithmembers class * { native <methods>; }
# ML Kit finds its parts by name
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.internal.mlkit_** { *; }
# The AnkiDroid API
-keep class com.ichi2.anki.** { *; }
