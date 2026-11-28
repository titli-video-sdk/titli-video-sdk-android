# Titli Video SDK
-keep class com.titliapp.videosdk.** { *; }
# LiveKit / WebRTC (JNI entry points and protobuf models)
-keep class io.livekit.android.** { *; }
-keep class livekit.** { *; }
-keep class org.webrtc.** { *; }
-dontwarn org.webrtc.**
-keep class com.google.protobuf.** { *; }
-dontwarn com.google.protobuf.**
-keep class com.twilio.audioswitch.** { *; }
