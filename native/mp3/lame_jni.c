#include <jni.h>
#include <stdint.h>
#include <lame.h>

#define MAX_FRAMES 8192
#define REQUIRED_BUFFER(frames) ((frames) + ((frames) + 3) / 4 + 7200)
#define JNI_PREFIX(name) Java_ru_nyxor_bookfetch_mp3_LameEncoder_##name

JNIEXPORT jlong JNICALL JNI_PREFIX(nativeOpen)(JNIEnv *env, jclass cls,
    jint rate, jint channels, jint kbps, jint vbr) {
    (void)env; (void)cls;
    if ((channels != 1 && channels != 2) ||
        (rate != 16000 && rate != 22050 && rate != 24000 &&
         rate != 32000 && rate != 44100 && rate != 48000) ||
        (vbr == -1 ? (kbps != 64 && kbps != 96 && kbps != 128) : (kbps != 0 || vbr < 0 || vbr > 9))) return 0;
    lame_t g = lame_init();
    if (!g) return 0;
    if (lame_set_in_samplerate(g, rate) < 0 ||
        lame_set_out_samplerate(g, rate) < 0 ||
        lame_set_num_channels(g, channels) < 0 ||
        lame_set_mode(g, channels == 1 ? MONO : JOINT_STEREO) < 0 ||
        lame_set_VBR(g, vbr == -1 ? vbr_off : vbr_mtrh) < 0 ||
        (vbr == -1 ? lame_set_brate(g, kbps) : lame_set_VBR_q(g,vbr)) < 0 ||
        lame_set_quality(g, 3) < 0 ||
        lame_set_bWriteVbrTag(g, 1) < 0) {
        lame_close(g);
        return 0;
    }
    lame_set_write_id3tag_automatic(g, 0);
    if (lame_init_params(g) < 0 ||
        lame_get_out_samplerate(g) != rate || (vbr == -1 && lame_get_brate(g) != kbps)) {
        lame_close(g);
        return 0;
    }
    return (jlong)(intptr_t)g;
}

JNIEXPORT jint JNICALL JNI_PREFIX(nativeEncode)(JNIEnv *env, jclass cls,
    jlong handle, jshortArray pcm, jint frames, jbyteArray output) {
    (void)cls;
    lame_t g = (lame_t)(intptr_t)handle;
    if (!g || !pcm || !output || frames < 1 || frames > MAX_FRAMES) return -1;
    int channels = lame_get_num_channels(g);
    if (channels != 1 && channels != 2) return -1;
    if ((*env)->GetArrayLength(env, pcm) != frames * channels) return -1;
    jsize cap = (*env)->GetArrayLength(env, output);
    if (cap < REQUIRED_BUFFER(frames)) return -1;
    jshort *samples = (*env)->GetShortArrayElements(env, pcm, NULL);
    if (!samples) return -1;
    jbyte *encoded = (*env)->GetByteArrayElements(env, output, NULL);
    if (!encoded) {
        (*env)->ReleaseShortArrayElements(env, pcm, samples, JNI_ABORT);
        return -1;
    }
    int result = channels == 1
        ? lame_encode_buffer(g, samples, samples, frames, (unsigned char *)encoded, cap)
        : lame_encode_buffer_interleaved(g, samples, frames, (unsigned char *)encoded, cap);
    (*env)->ReleaseShortArrayElements(env, pcm, samples, JNI_ABORT);
    (*env)->ReleaseByteArrayElements(env, output, encoded, result < 0 ? JNI_ABORT : 0);
    return result;
}

JNIEXPORT jint JNICALL JNI_PREFIX(nativeFinish)(JNIEnv *env, jclass cls,
    jlong handle, jbyteArray output) {
    (void)cls;
    lame_t g = (lame_t)(intptr_t)handle;
    if (!g || !output) return -1;
    jsize cap = (*env)->GetArrayLength(env, output);
    if (cap < 7200) return -1;
    jbyte *encoded = (*env)->GetByteArrayElements(env, output, NULL);
    if (!encoded) return -1;
    int result = lame_encode_flush(g, (unsigned char *)encoded, cap);
    (*env)->ReleaseByteArrayElements(env, output, encoded, result < 0 ? JNI_ABORT : 0);
    return result;
}

JNIEXPORT jint JNICALL JNI_PREFIX(nativeTag)(JNIEnv *env, jclass cls,
    jlong handle, jbyteArray output) {
    (void)cls;
    lame_t g = (lame_t)(intptr_t)handle;
    if (!g || !output) return -1;
    jsize cap = (*env)->GetArrayLength(env, output);
    jbyte *encoded = (*env)->GetByteArrayElements(env, output, NULL);
    if (!encoded) return -1;
    size_t n = lame_get_lametag_frame(g, (unsigned char *)encoded, (size_t)cap);
    (*env)->ReleaseByteArrayElements(env, output, encoded, n > (size_t)cap ? JNI_ABORT : 0);
    return n > (size_t)cap ? -1 : (jint)n;
}

JNIEXPORT void JNICALL JNI_PREFIX(nativeClose)(JNIEnv *env, jclass cls, jlong handle) {
    (void)env; (void)cls;
    if (handle) lame_close((lame_t)(intptr_t)handle);
}
