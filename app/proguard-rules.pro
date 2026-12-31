# Starter app. Add keep rules when introducing reflection-based libraries.

# The speech library finds its native functions by name.
-keep class com.sun.jna.** { *; }
-keep class org.vosk.** { *; }
-dontwarn java.awt.**

# Native Rust function is resolved by its JVM class and method names.
-keep class com.movietogether.app.watch.RustHttpRange { native <methods>; }
