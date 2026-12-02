# Keep TDLib JNI and DTO classes intact for release builds
-keep class dev.g000sha256.tdl.** { *; }
-keep class org.drinkless.tdlib.** { *; }
-dontwarn org.drinkless.tdlib.**
