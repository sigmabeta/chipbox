# R8 rules for the Chipbox release (and benchmark) build, on top of proguard-android-optimize.txt.
# Libraries (Room, Media3, kotlinx.serialization, Coil, Ktor, Okio, Compose, Voyager, Metro, the SAGE
# modules) ship their own consumer rules; only what is specific to this app belongs here. Every
# rule needs a concrete reason, and nothing may disable shrinking, obfuscation or optimization beyond
# what a rule states. A `-keepnames` rule below keeps class names: those classes are still shrunk and
# their members still renamed and inlined, but R8 no longer merges or inlines the classes themselves.
# Each one says why its names must survive.
#
# JNI: the emulator classes (cbox/common/player/emulators/*/real) declare `external` funs bound by
# the exported symbols Java_net_sigmabeta_chipbox_player_emulators_*. The optimize defaults'
# `-keepclasseswithmembernames class * { native <methods>; }` keeps those classes' and methods'
# names. The native code only calls FindClass("java/lang/String") (cbox/native/vgmstream/kotlin-jni.cpp)
# and never GetMethodID/GetFieldID, so no upcall targets need keeping.

# Logger tags: SAGE's StackTagHatchet derives a Hatchet event's tag from the name of the class on
# the calling frame (sage/common/logging StackTagHatchet.kt:53,97-98). That tag is the `operation`
# field of an error Event and the `tag` of a crash report's recent_errors, so a minified name like
# `gf4` turns both into gibberish. A tag is still only as good as the stack: a method R8 inlines
# into another class logs with that class's name. Overlaps the first-party part of the narrower
# `-keepnames` rules further down (the Throwable rule also covers library exceptions); they stay
# for their own reasons. scripts/ci/check-r8-keepnames.sh gates the release mapping on this rule
# still holding.
-keepnames class net.sigmabeta.**

# Stack traces: crash reports (cbox/common/crash) store and share stackTraceToString(), so keep line
# numbers; the original file names are replaced by a constant and recovered through mapping.txt.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Nested-class simpleName (Class.getSimpleName / KClass.simpleName) is derived from InnerClasses.
-keepattributes InnerClasses,EnclosingMethod

# RealCrashReporter.kt:55 stores throwable.javaClass.name in the report users read and share, and
# Scanner.kt:46 / BaseGenerator.kt:336 fall back to the exception's simpleName in error messages.
-keepnames class * extends java.lang.Throwable

# The playback status screen shows resampler.simpleName (RealSpeaker.kt:90) and the last generator /
# speaker event's simpleName (PlaybackStatusState.kt:184, :221); obfuscated names would be gibberish.
-keepnames class * implements net.sigmabeta.chipbox.player.resampler.Resampler
-keepnames class * extends net.sigmabeta.chipbox.player.generator.GeneratorEvent
-keepnames class * extends net.sigmabeta.chipbox.player.speaker.SpeakerEvent

# Telemetry's screen_view sends the route key's simple class name (RealChipboxTelemetry,
# cbox/common/telemetry/real); route keys are the @Serializable data objects/classes in each feature's
# API package, so keep their names readable. Names only: they are still shrunk and optimized.
-keepnames @kotlinx.serialization.Serializable class net.sigmabeta.chipbox.features.**

# Voyager Screens are java.io.Serializable and are restored from saved instance state, where their
# default key and serialized form are built from the class name; keep names stable and readable.
-keepnames class * implements cafe.adriel.voyager.core.screen.Screen

# slf4j-api 1.x (a transitive dependency of a JVM-oriented library) looks for an optional binding at
# class-init time, inside a try/catch for its absence; with none present it falls back to a no-op
# logger, which is the intended behaviour on Android.
-dontwarn org.slf4j.impl.StaticLoggerBinder
