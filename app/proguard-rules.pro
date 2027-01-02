# Starter app. Add keep rules when introducing reflection-based libraries.

# The speech library finds its native functions by name.
-keep class com.sun.jna.** { *; }
-keep class org.vosk.** { *; }
-dontwarn java.awt.**

# The shared ARNE LAN AAR supplies its own native consumer keep rule.

# Preserve the private JNI entry point in the minified release.
-keep class com.movietogether.app.watch.SpeechPcm { native <methods>; }

-keep class com.movietogether.app.watch.RoomNative { native <methods>; }

-keep class com.movietogether.app.watch.SubtitleWrap { native <methods>; }
