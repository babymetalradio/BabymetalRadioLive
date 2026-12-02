# Reglas de ProGuard/R8. El build de depuración no minimiza, pero si
# algún día se activa minify en release, el puente JNI no se puede
# ofuscar: sus métodos los llama el código nativo por nombre.
-keep class com.babymetalradio.live.Mp3Encoder { *; }
