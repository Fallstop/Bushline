// Host check that the plane-copy path of yuvToRgba matches direct reads for every plane layout the spike handles.
// Build and run: c++ -O2 -std=c++17 -fsanitize=address,undefined -I app/src/main/cpp tools/yuv_test.cpp -o /tmp/yuv_test && /tmp/yuv_test
#include <stdio.h>
#include <vector>
#include "yuv_core.h"

static uint32_t rng = 12345;
static uint8_t rnd() { rng = rng * 1664525u + 1013904223u; return (uint8_t)(rng >> 24); }

struct Layout { const char* name; int uvPixel; int vOffset; };  // vOffset: V relative to U inside one chroma buffer

int main() {
    const Layout layouts[] = {{"I420", 1, 0}, {"NV12", 2, 1}, {"NV21", 2, -1}};
    int failures = 0, cases = 0;
    for (const Layout& l : layouts)
        for (int w : {512, 511, 96}) for (int h : {512, 509, 96}) for (int pad : {0, 64}) for (int alpha : {0, 1})
        for (int bilinear : {0, 1}) for (int full : {0, 1}) {
            const int yStride = w + pad, cw = (w + 1) / 2, chRows = (h + 1) / 2;
            const int uvStride = (l.uvPixel == 1 ? cw : cw * 2) + pad;
            // Planes end exactly at their last valid byte, as codec buffers may, so an over-read would hit a guard.
            std::vector<uint8_t> y((size_t)yStride * (h - 1) + w), a(alpha ? y.size() : 0);
            for (auto& b : y) b = rnd(); for (auto& b : a) b = rnd();
            const size_t planeBytes = (size_t)(chRows - 1) * uvStride + (size_t)(cw - 1) * l.uvPixel + 1;
            std::vector<uint8_t> uvU, uvV, uvShared;
            const uint8_t *U, *V;
            if (l.uvPixel == 1) {
                uvU.resize(planeBytes); uvV.resize(planeBytes);
                for (auto& b : uvU) b = rnd(); for (auto& b : uvV) b = rnd();
                U = uvU.data(); V = uvV.data();
            } else {
                uvShared.resize(planeBytes + 1);
                for (auto& b : uvShared) b = rnd();
                U = uvShared.data() + (l.vOffset < 0 ? 1 : 0); V = U + l.vOffset;
            }
            std::vector<uint8_t> direct((size_t)w * h * 4), copied(direct.size());
            for (int matrix : {0, 1}) {
                yuvToRgba(y.data(), U, V, alpha ? a.data() : nullptr, yStride, uvStride, l.uvPixel, yStride, w, h, matrix,
                          full, bilinear, true, alpha, direct.data(), false);
                yuvToRgba(y.data(), U, V, alpha ? a.data() : nullptr, yStride, uvStride, l.uvPixel, yStride, w, h, matrix,
                          full, bilinear, true, alpha, copied.data(), true);
                cases++;
                if (direct != copied) { failures++; printf("FAIL %s %dx%d pad %d alpha %d bilinear %d\n", l.name, w, h, pad, alpha, bilinear); }
            }
        }
    printf("%d cases, %d failures\n", cases, failures);
    return failures != 0;
}
