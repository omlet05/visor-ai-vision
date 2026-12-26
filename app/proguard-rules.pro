# Keep kotlinx.serialization serializers and LiteRT-LM JNI bindings
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class com.google.ai.edge.litertlm.** { *; }
