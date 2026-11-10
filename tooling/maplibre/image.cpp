#include <mln/util/image.hpp>
#include <avif/avif.h>
#include <android/log.h>
#include <chrono>
#include <memory>
#include <optional>
#include <stdexcept>
#include <string>
#include "attach_env.hpp"
#include "bitmap_factory.hpp"

namespace mln {
namespace {
bool supportedMetadata(const avifImage& image) {
    const bool srgbPrimaries = image.colorPrimaries == AVIF_COLOR_PRIMARIES_BT709 ||
                              image.colorPrimaries == AVIF_COLOR_PRIMARIES_UNSPECIFIED;
    const bool srgbTransfer = image.transferCharacteristics == AVIF_TRANSFER_CHARACTERISTICS_SRGB ||
                             image.transferCharacteristics == AVIF_TRANSFER_CHARACTERISTICS_UNSPECIFIED;
    return !image.icc.size && !image.exif.size && !image.xmp.size &&
           image.transformFlags == AVIF_TRANSFORM_NONE && srgbPrimaries && srgbTransfer;
}

std::optional<PremultipliedImage> decodeAvif(const std::string& encoded) {
    const bool logging = __android_log_is_loggable(ANDROID_LOG_DEBUG, "BushlineAvif", ANDROID_LOG_INFO);
    const auto start = logging ? std::chrono::steady_clock::now() : std::chrono::steady_clock::time_point{};
    using Decoder = std::unique_ptr<avifDecoder, decltype(&avifDecoderDestroy)>;
    Decoder decoder(avifDecoderCreate(), avifDecoderDestroy);
    if (!decoder) throw std::runtime_error("AVIF decoder allocation failed");
    decoder->codecChoice = AVIF_CODEC_CHOICE_DAV1D;
    // MapLibre already runs four tile workers. Nested codec pools oversubscribe older phones.
    decoder->maxThreads = 1;
    decoder->imageDimensionLimit = 4096;
    decoder->imageSizeLimit = 16 * 1024 * 1024;
    decoder->imageCountLimit = 1;
    decoder->ignoreExif = AVIF_FALSE;
    decoder->ignoreXMP = AVIF_FALSE;
    if (encoded.size() > 32 * 1024 * 1024) throw std::runtime_error("AVIF input exceeds tile limit");
    const auto* bytes = reinterpret_cast<const uint8_t*>(encoded.data());
    auto result = avifDecoderSetIOMemory(decoder.get(), bytes, encoded.size());
    if (result == AVIF_RESULT_OK) result = avifDecoderParse(decoder.get());
    if (result != AVIF_RESULT_OK) throw std::runtime_error(avifResultToString(result));
    const auto parsed = logging ? std::chrono::steady_clock::now() : std::chrono::steady_clock::time_point{};
    const avifImage* decoded = decoder->image;
    // The tile pipeline emits untransformed SDR sRGB. Let Android preserve other image semantics.
    if (!supportedMetadata(*decoded)) return std::nullopt;
    result = avifDecoderNextImage(decoder.get());
    if (result != AVIF_RESULT_OK) throw std::runtime_error(avifResultToString(result));
    const auto decodedAt = logging ? std::chrono::steady_clock::now() : std::chrono::steady_clock::time_point{};
    // A bitstream can supply CICP fields that were absent from the container.
    if (!supportedMetadata(*decoded)) return std::nullopt;
    PremultipliedImage output({decoded->width, decoded->height});
    avifRGBImage rgb;
    avifRGBImageSetDefaults(&rgb, decoded);
    rgb.depth = 8;
    rgb.format = AVIF_RGB_FORMAT_RGBA;
    rgb.alphaPremultiplied = AVIF_TRUE;
    rgb.chromaUpsampling = AVIF_CHROMA_UPSAMPLING_BILINEAR;
    rgb.maxThreads = 1;
    rgb.pixels = output.data.get();
    rgb.rowBytes = output.stride();
    const auto conversionStart = logging ? std::chrono::steady_clock::now() : std::chrono::steady_clock::time_point{};
    result = avifImageYUVToRGB(decoded, &rgb);
    if (result != AVIF_RESULT_OK) throw std::runtime_error(avifResultToString(result));
    if (logging) {
        const auto end = std::chrono::steady_clock::now();
        const auto ms = [](auto duration) { return std::chrono::duration<double, std::milli>(duration).count(); };
        __android_log_print(ANDROID_LOG_DEBUG, "BushlineAvif",
                            "decode %.3f ms %ux%u %zu bytes parse=%.3f av1=%.3f prepare=%.3f rgba=%.3f",
                            ms(end - start), decoded->width, decoded->height, encoded.size(),
                            ms(parsed - start), ms(decodedAt - parsed), ms(conversionStart - decodedAt),
                            ms(end - conversionStart));
    }
    return output;
}
} // namespace

PremultipliedImage decodeImage(const std::string& encoded) {
    const avifROData input{reinterpret_cast<const uint8_t*>(encoded.data()), encoded.size()};
    if (avifPeekCompatibleFileType(&input)) {
        auto decoded = decodeAvif(encoded);
        if (decoded) return std::move(*decoded);
    }
    auto env{android::AttachEnv()};
    auto array = jni::Array<jni::jbyte>::New(*env, encoded.size());
    jni::SetArrayRegion(*env, *array, 0, encoded.size(), reinterpret_cast<const signed char*>(encoded.data()));
    return android::Bitmap::GetImage(*env, android::BitmapFactory::DecodeByteArray(*env, array, 0, encoded.size()));
}
} // namespace mln
