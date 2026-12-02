# CMake para Radio en Vivo.
#
# Se compilan dos librerías:
#   lame       - el codificador MP3 LAME 3.100 (solo codificación, sin el
#                decodificador mpglib). Fuentes en src/main/cpp/lame/ +
#                config.h escrito a mano para el NDK (ver lame/config.h).
#   radio-live - el puente JNI (native-lib.cpp) que expone el codificador
#                a Kotlin. Esta es la librería que carga Mp3Encoder.
#
# Este archivo vive en app/ (así lo pide el externalNativeBuild de
# Gradle), por eso las rutas a los fuentes llevan el prefijo
# src/main/cpp/. (Antes las rutas estaban relativas a src/main/cpp/
# y CMake no encontraba ningún fuente: ese fue el fallo de la
# ejecución #19 de GitHub Actions.)
cmake_minimum_required(VERSION 3.22.1)

project("radio-live")

# --- LAME 3.100 (solo el codificador) ---
add_library(
    lame STATIC
    src/main/cpp/lame/bitstream.c
    src/main/cpp/lame/encoder.c
    src/main/cpp/lame/fft.c
    src/main/cpp/lame/gain_analysis.c
    src/main/cpp/lame/id3tag.c
    src/main/cpp/lame/lame.c
    src/main/cpp/lame/newmdct.c
    src/main/cpp/lame/presets.c
    src/main/cpp/lame/psymodel.c
    src/main/cpp/lame/quantize.c
    src/main/cpp/lame/quantize_pvt.c
    src/main/cpp/lame/reservoir.c
    src/main/cpp/lame/set_get.c
    src/main/cpp/lame/tables.c
    src/main/cpp/lame/takehiro.c
    src/main/cpp/lame/util.c
    src/main/cpp/lame/vbrquantize.c
    src/main/cpp/lame/VbrTag.c
    src/main/cpp/lame/version.c
)

# Los .c de LAME incluyen <config.h> (con ángulos), así que el
# directorio lame/ tiene que estar en el include path.
target_include_directories(lame PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/src/main/cpp/lame)
target_compile_definitions(lame PRIVATE HAVE_CONFIG_H)
target_link_libraries(lame m)

# --- Puente JNI ---
add_library(radio-live SHARED src/main/cpp/native-lib.cpp)

target_include_directories(radio-live PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/src/main/cpp)
target_link_libraries(radio-live lame log)
