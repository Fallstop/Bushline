#include <jni.h>
#include "yuv_core.h"

extern "C" JNIEXPORT void JNICALL Java_nz_bushline_av1bench_Yuv_convert(
        JNIEnv* env, jclass, jobject yBuf, jint yStride, jobject uBuf, jobject vBuf, jint uvStride, jint uvPixel,
        jint w, jint h, jobject aBuf, jint aStride, jint matrix, jboolean full, jboolean bilinear, jboolean bgra,
        jboolean premultiply, jbyteArray out, jint outOffset) {
    auto* y = (const uint8_t*)env->GetDirectBufferAddress(yBuf);
    auto* u = (const uint8_t*)env->GetDirectBufferAddress(uBuf);
    auto* v = (const uint8_t*)env->GetDirectBufferAddress(vBuf);
    auto* a = aBuf ? (const uint8_t*)env->GetDirectBufferAddress(aBuf) : nullptr;
    auto* dst = (uint8_t*)env->GetPrimitiveArrayCritical(out, nullptr);
    yuvToRgba(y, u, v, a, yStride, uvStride, uvPixel, aStride, w, h, matrix, full, bilinear, bgra, premultiply, dst + outOffset);
    env->ReleasePrimitiveArrayCritical(out, dst, 0);
}
