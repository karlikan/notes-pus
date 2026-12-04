# Release собирается без минификации (isMinifyEnabled=false) ради стабильности JNI-библиотеки WebRTC.
# Правила оставлены на случай включения R8.
-keep class org.webrtc.** { *; }
-keep class com.radionanny.zametki.** { *; }
