# Add project specific ProGuard rules here.
-keepattributes *Annotation*
-keep class com.nexus.superuser.** { *; }
-keep class * extends com.nexus.superuser.** { *; }
-dontwarn com.nexus.superuser.**