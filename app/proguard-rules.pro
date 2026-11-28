# Keep reflection hooks for FYT Android 10 ActivityView probe if enabled
-keep class android.app.ActivityView { *; }
-keep class android.app.ActivityView$StateCallback { *; }
-keep class com.k2fsa.sherpa.onnx.** { *; }
