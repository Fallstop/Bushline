# Bushline native AVIF decoder

The MapLibre Android 13.7.1 fork decodes SDR sRGB AVIF tiles directly with
libavif 1.4.2 and dav1d 1.5.3, including lossless alpha. libyuv 1924
(commit 644251f252a84bf8ce91ff0aca86a9b16b069ab8) accelerates bilinear RGBA conversion.
Other image formats and AVIF metadata requiring colour/geometry transforms
retain the upstream Android decoder.

libavif: https://github.com/AOMediaCodec/libavif

dav1d: https://code.videolan.org/videolan/dav1d

libyuv: https://chromium.googlesource.com/libyuv/libyuv

Full licence texts follow, including libavif's third-party notices and
libyuv's additional patent grant.
