# ProGuard rules for the shrunk release packages (packageRelease*, createReleaseDistributable). They hold only what is
# chipbox's own; SAGE's plugin adds its shared rules and the ones libraries ship.

# The Linux media controls (MPRIS) use dbus-java, which works by reflection.
# ServiceLoader finds its transport by name. Without it the app only logs that the controls are unavailable.
-keep class * implements org.freedesktop.dbus.spi.transport.ITransportProvider { <init>(); }
# It reads these annotations, defaults included, from each exported interface. Without them the app crashes at start.
-keep class org.freedesktop.dbus.annotations.** { *; }
# A call from the bus is matched to an interface method by name, so nothing in the app refers to Play, Pause or GetAll.
-keep interface * extends org.freedesktop.dbus.interfaces.DBusInterface { *; }
# It creates the signals it receives through their constructors. The app listens to none, but dbus-java itself handles
# NameAcquired on every connection, and drops it without the constructor.
-keepclassmembers class org.freedesktop.dbus.interfaces.DBus$NameAcquired { <init>(java.lang.String, java.lang.String); }
