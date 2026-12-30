#include <jni.h>
#include <stdint.h>
#include "cp_jpeg_core.h"

static jint encode_impl(JNIEnv *env, jobject buf, jint w, jint h, jint q,
                        jbyteArray out, jint chroma444) {
    if (!buf || !out || w <= 0 || h <= 0) return -1;
    jint cap = (*env)->GetArrayLength(env, out);
    if (cap <= 0) return -1;
    jlong src_cap = (*env)->GetDirectBufferCapacity(env, buf);
    if (src_cap < (jlong)w * (jlong)h * 4) return -1;
    uint8_t *src = (uint8_t *)(*env)->GetDirectBufferAddress(env, buf);
    if (!src) return -1;
    uint8_t *dst = (uint8_t *)(*env)->GetPrimitiveArrayCritical(env, out, NULL);
    if (!dst) return -1;
    int n = cpj_encode_bgra(src, w, h, q, chroma444, dst, cap);
    (*env)->ReleasePrimitiveArrayCritical(env, out, dst, 0);
    return (jint)n;
}

JNIEXPORT jint JNICALL Java_com_clusterpad_NativeJpeg_encodeSharpJpeg(
        JNIEnv *env, jclass cls, jobject argb, jint w, jint h, jint q, jbyteArray out) {
    (void)cls;
    return encode_impl(env, argb, w, h, q, out, 0);
}

JNIEXPORT jint JNICALL Java_com_clusterpad_NativeJpeg_encodeSharpJpeg444(
        JNIEnv *env, jclass cls, jobject argb, jint w, jint h, jint q, jbyteArray out) {
    (void)cls;
    return encode_impl(env, argb, w, h, q, out, 1);
}
