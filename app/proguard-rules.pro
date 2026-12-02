# Release builds shrink away unused library code only (mostly Material icons). Everything else is
# kept as is: DiPlay, the SDL session and the app use reflection and are tested unshrunk.
-keep class !androidx.compose.material.icons.**, ** { *; }
-dontobfuscate
-dontoptimize
-dontwarn **
