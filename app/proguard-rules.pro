# Keep MediaPipe and CameraX classes intact if minification is ever enabled.
-keep class com.google.mediapipe.** { *; }
-dontwarn com.google.mediapipe.**
-keep class com.google.protobuf.** { *; }
