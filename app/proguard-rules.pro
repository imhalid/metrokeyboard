# Add project specific ProGuard rules here.

# ML Kit finds its registrars by the names in the manifest and makes them by reflection. Its own rules keep
# only the classes, and R8 then drops their constructors: the settings crashed on opening in release builds.
-keep class * implements com.google.firebase.components.ComponentRegistrar { <init>(); }
