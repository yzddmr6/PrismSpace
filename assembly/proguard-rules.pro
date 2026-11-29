# R8 optimizes third-party libraries, but PrismSpace classes keep their identity
# (no renaming, no class merging) so release stack traces stay readable.
-dontobfuscate
-keepnames class com.yzddmr6.prismspace.** { *; }

# AGP 8.x
-dontwarn com.google.protobuf.java_com_google_android_gmscore_sdk_target_granule__proguard_group_gtm_N1281923064GeneratedExtensionRegistryLite$Loader

# Remove verbose logging
-assumenosideeffects class android.util.Log {
	public static boolean isLoggable(java.lang.String, int);
	public static int v(...);
}

# For generics reflection to work
-keepattributes Signature,InnerClasses,EnclosingMethod
-keepattributes *Annotation*
-keep interface com.yzddmr6.prismspace.util.Hacks$* { *; }

# Keep line numbers. R8 rewrites the SourceFile attribute while optimizing, so file names and exact
# lines are recovered by retracing with the mapping archived with each release.
-keepattributes SourceFile,LineNumberTable
