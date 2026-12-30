# This is open source, so readable names in the finished app help anyone checking it and cost nothing.
-dontobfuscate

# No logging, whatever a library tries.
-assumenosideeffects class android.util.Log { public static *** *(...); }

# Bouncy Castle mentions parts of desktop Java that Android doesn't have and this app never reaches.
-dontwarn javax.naming.**
