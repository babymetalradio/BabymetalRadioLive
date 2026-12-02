// Puente JNI entre Kotlin (Mp3Encoder) y LAME.
//
// El micrófono se captura en mono (AudioRecord, 44.1 kHz). LAME se
// configura con 2 canales de salida, así que el mismo buffer mono se
// pasa como canal izquierdo y derecho: el MP3 resultante es estéreo
// con los dos canales iguales, que es lo que pide Zeno
// (MP3, 128 kbps, 44.1 kHz, estéreo).
#include <jni.h>
#include <cstdlib>
#include "lame/lame.h"

extern "C" JNIEXPORT jlong JNICALL
Java_com_babymetalradio_live_Mp3Encoder_nativeInit(
        JNIEnv *env, jobject /* thiz */,
        jint sampleRate, jint channels, jint bitrateKbps) {
    (void) env;
    lame_t gfp = lame_init();
    if (gfp == nullptr) {
        return 0;
    }
    lame_set_in_samplerate(gfp, sampleRate);
    lame_set_num_channels(gfp, channels);
    lame_set_out_samplerate(gfp, sampleRate);
    lame_set_brate(gfp, bitrateKbps);
    // Joint stereo: mejor calidad que estéreo simple a 128 kbps.
    lame_set_mode(gfp, JOINT_STEREO);
    // Calidad 2 (0 = mejor, 9 = más rápido). 2 es el punto habitual
    // para transmitir en vivo en un teléfono.
    lame_set_quality(gfp, 2);
    // Sin etiqueta VBR: un stream en vivo no tiene final ni tamaño fijo.
    lame_set_bWriteVbrTag(gfp, 0);
    if (lame_init_params(gfp) < 0) {
        lame_close(gfp);
        return 0;
    }
    return reinterpret_cast<jlong>(gfp);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_babymetalradio_live_Mp3Encoder_nativeEncode(
        JNIEnv *env, jobject /* thiz */,
        jlong handle, jshortArray pcm, jint numSamples) {
    lame_t gfp = reinterpret_cast<lame_t>(handle);
    if (gfp == nullptr || pcm == nullptr || numSamples <= 0) {
        return nullptr;
    }
    jshort *buf = env->GetShortArrayElements(pcm, nullptr);
    if (buf == nullptr) {
        return nullptr;
    }
    // La salida MP3 de LAME nunca pasa de 1.25 * muestras + 7200 bytes.
    const int mp3Size = static_cast<int>(1.25 * numSamples) + 7200;
    unsigned char *mp3buf = static_cast<unsigned char *>(malloc(mp3Size));
    if (mp3buf == nullptr) {
        env->ReleaseShortArrayElements(pcm, buf, JNI_ABORT);
        return nullptr;
    }
    // Mismo buffer mono como canal izquierdo y derecho.
    const int bytes = lame_encode_buffer(gfp, buf, buf, numSamples, mp3buf, mp3Size);
    env->ReleaseShortArrayElements(pcm, buf, JNI_ABORT);
    if (bytes < 0) {
        free(mp3buf);
        return nullptr;
    }
    jbyteArray out = env->NewByteArray(bytes);
    if (bytes > 0 && out != nullptr) {
        env->SetByteArrayRegion(out, 0, bytes, reinterpret_cast<jbyte *>(mp3buf));
    }
    free(mp3buf);
    return out;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_babymetalradio_live_Mp3Encoder_nativeFlush(
        JNIEnv *env, jobject /* thiz */, jlong handle) {
    lame_t gfp = reinterpret_cast<lame_t>(handle);
    if (gfp == nullptr) {
        return nullptr;
    }
    const int mp3Size = 7200;
    unsigned char *mp3buf = static_cast<unsigned char *>(malloc(mp3Size));
    if (mp3buf == nullptr) {
        return nullptr;
    }
    const int bytes = lame_encode_flush(gfp, mp3buf, mp3Size);
    if (bytes < 0) {
        free(mp3buf);
        return nullptr;
    }
    jbyteArray out = env->NewByteArray(bytes);
    if (bytes > 0 && out != nullptr) {
        env->SetByteArrayRegion(out, 0, bytes, reinterpret_cast<jbyte *>(mp3buf));
    }
    free(mp3buf);
    return out;
}

extern "C" JNIEXPORT void JNICALL
Java_com_babymetalradio_live_Mp3Encoder_nativeClose(
        JNIEnv *env, jobject /* thiz */, jlong handle) {
    (void) env;
    lame_t gfp = reinterpret_cast<lame_t>(handle);
    if (gfp != nullptr) {
        lame_close(gfp);
    }
}
