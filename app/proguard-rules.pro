# Starter app. Add keep rules when introducing reflection-based libraries.

# The speech library finds its native functions by name.
-keep class com.sun.jna.** { *; }
-keep class org.vosk.** { *; }
-dontwarn java.awt.**

# The shared ARNE LAN AAR supplies its own native consumer keep rule.
