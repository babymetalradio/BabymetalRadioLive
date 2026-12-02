# CMake para Radio en Vivo.
#
# Se compilan dos librerías:
#   lame       - el codificador MP3 LAME 3.100 (solo codificación, sin el
#                decodificador mpglib). Fuentes en lame/ + config.h escrito
#                a mano para el NDK (ver lame/config.h).
#   radio-live - el puente JNI (native-lib.cpp) que expone el codificador
#                a Kotlin. Esta es la librería que carga Mp3Encoder.
cmake_minimum_required(VERSION 3.22.1)

project("radio-live")

# --- LAME 3.100 (solo el codificador) ---
add_library(
    lame STATIC
    lame/bitstream.c
    lame/encoder.c
    lame/fft.c
    lame/gain_analysis.c
    lame/id3tag.c
    lame/lame.c
    lame/newmdct.c
    lame/presets.c
    lame/psymodel.c
    lame/quantize.c
    lame/quantize_pvt.c
    lame/reservoir.c
    lame/set_get.c
    lame/tables.c
    lame/takehiro.c
    lame/util.c
    lame/vbrquantize.c
    lame/VbrTag.c
    lame/version.c
)

# Los .c de LAME incluyen <config.h> (con ángulos), así que el
# directorio lame/ tiene que estar en el include path.
target_include_directories(lame PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/lame)
target_compile_definitions(lame PRIVATE HAVE_CONFIG_H)
target_link_libraries(lame m)

# --- Puente JNI ---
add_library(radio-live SHARED native-lib.cpp)

target_include_directories(radio-live PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
target_link_libraries(radio-live lame log)
