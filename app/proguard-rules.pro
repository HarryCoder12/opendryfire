# kotlinx.serialization: keep generated serializers
-keepattributes *Annotation*, InnerClasses
-keepclassmembers class **$$serializer { *; }
-keepclassmembers @kotlinx.serialization.Serializable class ** { *** Companion; *** serializer(...); }
# Strip debug/verbose logs in release (IMPLEMENTATION_PLAN §11.4)
-assumenosideeffects class android.util.Log { public static int v(...); public static int d(...); }
