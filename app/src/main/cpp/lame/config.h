/*
 * config.h — configuración mínima escrita a mano para compilar libmp3lame
 * (LAME 3.100) con el Android NDK (Clang, ARM/arm64/x86_64).
 *
 * Basado en configMS.h del propio tarball de LAME (la configuración
 * escrita a mano para MSVC). Adaptado para GCC/Clang:
 *   - Se quitan los typedefs de MSVC (el NDK sí tiene <stdint.h>).
 *   - NO se define HAVE_MPGLIB (eso es el decodificador; no lo usamos).
 *   - NO se define HAVE_NASM ni HAVE_XMMINTRIN_H (código x86/SSE;
 *     en ARM no aplica y sus rutas quedan fuera por #ifdef).
 *   - NO se define ABORTFP (dejarlo fuera desactiva el bloque de
 *     util.c que incluye <fpu_control.h> y asm x86 con fnstcw/fldcw).
 *
 * Los .c de LAME lo incluyen con #include <config.h>, así que este
 * archivo debe estar en el include path (ver CMakeLists.txt).
 *
 * NOTA: este archivo no se pudo verificar con un build real de NDK en
 * esta máquina (no hay Android SDK local); el primer build de
 * GitHub Actions dirá si falta algún define.
 */
#ifndef LAME_CONFIG_H
#define LAME_CONFIG_H

/* Tamaños de los tipos básicos. Estos defines vienen del config.h que
 * genera autotools; el código del codificador no los usa hoy
 * (verificado con grep), así que se dejan con los valores de LP64
 * (arm64/x86_64, los ABI de 64 bits de Android). En ABI de 32 bits
 * SIZEOF_LONG sería 4 en lugar de 8. */
#define SIZEOF_DOUBLE 8
#define SIZEOF_FLOAT 4
#define SIZEOF_INT 4
#define SIZEOF_LONG 8
#define SIZEOF_LONG_DOUBLE 16
#define SIZEOF_SHORT 2
#define SIZEOF_UNSIGNED_INT 4
#define SIZEOF_UNSIGNED_LONG 8
#define SIZEOF_UNSIGNED_SHORT 2

/* Tenemos los headers ANSI de C. */
#define STDC_HEADERS 1

/* Headers que sí existen en el NDK (bionic). */
#define HAVE_ERRNO_H 1
#define HAVE_FCNTL_H 1
#define HAVE_LIMITS_H 1
#define HAVE_STDINT_H 1
#define HAVE_INTTYPES_H 1

/* Nombre del paquete. */
#define PACKAGE "lame"

/* El compilador tiene prototipos de función. */
#define PROTOTYPES 1

/* Implementación más rápida de log() con precisión suficiente. */
#define USE_FAST_LOG 1

/* Funciones de <string.h> que LAME usa. */
#define HAVE_STRCHR 1
#define HAVE_MEMCPY 1

/* Tipos IEEE754 (patrón de config.h.in de autotools: si el sistema no
 * los provee, se definen aquí; bionic no tiene <ieee754.h> con estos
 * tipos). util.h los usa para fast_log2() (USE_FAST_LOG). */
typedef float ieee754_float32_t;
typedef double ieee754_float64_t;
typedef long double ieee854_float80_t;

#endif /* LAME_CONFIG_H */
