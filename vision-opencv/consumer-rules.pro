# OpenCV's Java API is bound to native code via JNI (class/method names are looked up from C++).
# The OpenCV AAR ships no consumer rules, so keep its Java layer intact under R8.
-keep class org.opencv.** { *; }
-dontwarn org.opencv.**
