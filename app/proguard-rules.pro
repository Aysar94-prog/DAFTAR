# Release builds strip verbose/debug/info logging so no financial data can leak through logs
# (docs/planning/06-security-and-privacy.md §11).
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}

# ML Kit discovers these through manifest metadata and invokes their no-arg constructors.
# R8 full mode otherwise retains the class names but removes the constructors.
-keep class com.google.mlkit.common.internal.CommonComponentRegistrar { public <init>(); }
-keep class com.google.mlkit.vision.common.internal.VisionCommonRegistrar { public <init>(); }
-keep class com.google.mlkit.vision.text.internal.TextRegistrar { public <init>(); }

# ONNX Runtime resolves Java classes and member signatures from native code.
-keep class ai.onnxruntime.** { *; }
