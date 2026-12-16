# PiMaps Next is open source: R8 removes unused code and resources and optimises,
# but does not rename. Names stay readable in the diagnostics log and in crash lines,
# and enum names saved in the preferences (ThemeChoice) survive updates.
-dontobfuscate
-keepattributes SourceFile,LineNumberTable

# Enum names written to the preferences and to the event log. Keeping all members
# also stops R8 from turning these enums into plain integers.
-keepclassmembers enum app.pimaps.next.ThemeChoice { *; }
-keepclassmembers enum app.pimaps.next.EventLog$Event { *; }

# Entry points declared in the manifest are kept by the generated aapt rules.
# MapLibre, the Car App Library, Compose and kotlinx.coroutines ship their own
# consumer rules in their AARs; nothing in PiMaps is loaded by reflection.
