// YUV 4:2:0 (any plane layout MediaCodec reports) to 8-bit RGBA or BGRA, with an optional separate alpha plane.
// Fixed-point BT.601 or BT.709 matrices, full or limited range, nearest or bilinear chroma.
#include <jni.h>
#include <stdint.h>

namespace {

struct Matrix { int32_t yScale, yOff, rv, gu, gv, bu; };

// Coefficients in 1/65536 units. Full range: Y unscaled. Limited: Y*255/219 after -16, chroma *255/224.
Matrix makeMatrix(int matrix, bool full) {
    double kr = matrix == 1 ? 0.2126 : 0.299, kb = matrix == 1 ? 0.0722 : 0.114, kg = 1 - kr - kb;
    double ys = full ? 1.0 : 255.0 / 219.0, cs = full ? 1.0 : 255.0 / 224.0;
    auto f = [](double v) { return (int32_t)(v * 65536.0 + (v < 0 ? -0.5 : 0.5)); };
    return {f(ys), full ? 0 : 16, f(2 * (1 - kr) * cs), f(-2 * (1 - kb) * kb / kg * cs), f(-2 * (1 - kr) * kr / kg * cs),
            f(2 * (1 - kb) * cs)};
}

inline uint8_t clamp8(int32_t v) { return v < 0 ? 0 : v > 255 ? 255 : (uint8_t)v; }

}  // namespace

extern "C" JNIEXPORT void JNICALL Java_nz_bushline_av1bench_Yuv_convert(
        JNIEnv* env, jclass, jobject yBuf, jint yStride, jobject uBuf, jobject vBuf, jint uvStride, jint uvPixel,
        jint w, jint h, jobject aBuf, jint aStride, jint matrix, jboolean full, jboolean bilinear, jboolean bgra,
        jboolean premultiply, jbyteArray out, jint outOffset) {
    auto* Y = (const uint8_t*)env->GetDirectBufferAddress(yBuf);
    auto* U = (const uint8_t*)env->GetDirectBufferAddress(uBuf);
    auto* V = (const uint8_t*)env->GetDirectBufferAddress(vBuf);
    auto* A = aBuf ? (const uint8_t*)env->GetDirectBufferAddress(aBuf) : nullptr;
    auto* dst = (uint8_t*)env->GetPrimitiveArrayCritical(out, nullptr) + outOffset;
    const Matrix m = makeMatrix(matrix, full);
    const int ri = bgra ? 2 : 0, bi = bgra ? 0 : 2;
    const int cw = (w + 1) / 2, ch = (h + 1) / 2;
    for (int y = 0; y < h; y++) {
        const uint8_t* yr = Y + (size_t)y * yStride;
        const uint8_t* ar = A ? A + (size_t)y * aStride : nullptr;
        uint8_t* d = dst + (size_t)y * w * 4;
        // Bilinear uses chroma rows above/below with 3:1 weights (centred chroma, as libavif's bilinear filter).
        int cy0 = y / 2, cy1 = cy0;
        if (bilinear) { cy1 = (y & 1) ? (cy0 + 1 < ch ? cy0 + 1 : cy0) : (cy0 > 0 ? cy0 - 1 : 0); }
        const uint8_t* u0 = U + (size_t)cy0 * uvStride; const uint8_t* u1 = U + (size_t)cy1 * uvStride;
        const uint8_t* v0 = V + (size_t)cy0 * uvStride; const uint8_t* v1 = V + (size_t)cy1 * uvStride;
        for (int x = 0; x < w; x++) {
            int cx0 = x / 2;
            int32_t u, v;
            if (bilinear) {
                int cx1 = (x & 1) ? (cx0 + 1 < cw ? cx0 + 1 : cx0) : (cx0 > 0 ? cx0 - 1 : 0);
                int a0 = cx0 * uvPixel, a1 = cx1 * uvPixel;
                u = (9 * u0[a0] + 3 * u0[a1] + 3 * u1[a0] + u1[a1] + 8) >> 4;
                v = (9 * v0[a0] + 3 * v0[a1] + 3 * v1[a0] + v1[a1] + 8) >> 4;
            } else {
                u = u0[cx0 * uvPixel]; v = v0[cx0 * uvPixel];
            }
            u -= 128; v -= 128;
            int32_t yy = (yr[x] - m.yOff) * m.yScale + 32768;
            int32_t r = (yy + m.rv * v) >> 16, g = (yy + m.gu * u + m.gv * v) >> 16, b = (yy + m.bu * u) >> 16;
            uint8_t alpha = ar ? ar[x] : 255;
            uint8_t R = clamp8(r), G = clamp8(g), B = clamp8(b);
            if (premultiply && alpha != 255) {
                R = (uint8_t)((R * alpha + 127) / 255); G = (uint8_t)((G * alpha + 127) / 255); B = (uint8_t)((B * alpha + 127) / 255);
            }
            d[ri] = R; d[1] = G; d[bi] = B; d[3] = alpha;
            d += 4;
        }
    }
    env->ReleasePrimitiveArrayCritical(out, dst - outOffset, 0);
}
