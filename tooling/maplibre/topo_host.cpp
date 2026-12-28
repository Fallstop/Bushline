// Bushline's vector Topo layer, drawn inside MapLibre's own Vulkan frame. The renderer is the
// app's own library (toporender/blood/app); this forwards a custom layer's callbacks to it, with the
// device handles and frame state the public custom-layer parameters leave out.
// First: it configures vulkan.hpp for every header after it.
#include <mln/vulkan/renderer_backend.hpp>

#include <mln/gfx/context.hpp>
#include <mln/style/layers/custom_layer_host.hpp>
#include <mln/style/layers/vulkan/custom_layer_render_parameters.hpp>
#include <mln/vulkan/context.hpp>
#include <mln/vulkan/renderable_resource.hpp>

#include <cstdint>

extern "C" {

// Keep in step with toporender/blood/app/host.blood and wire.blood.
struct BushlineTopoDevice {
    uint64_t instance;
    uint64_t physicalDevice;
    uint64_t device;
    uint32_t queueFamily;
    uint32_t apiVersion;
};

struct BushlineTopoFrame {
    double projection[16];
    // The map's size in MapLibre's own (density-independent) pixels.
    double width;
    double height;
    double zoom;
    // The framebuffer, as Vulkan sees it (so already rotated when prerotation is not 0).
    uint32_t framebufferWidth;
    uint32_t framebufferHeight;
    float prerotation;
    uint32_t reserved;
    uint64_t commandBuffer;
    uint64_t renderPass;
};

struct BushlineTopoHost {
    void* user;
    void (*initialize)(void* user, const BushlineTopoDevice*);
    // Before the frame's render pass: the place for work on the queue.
    void (*prepare)(void* user, const BushlineTopoFrame*);
    // Inside the render pass: draws recorded into commandBuffer only.
    void (*render)(void* user, const BushlineTopoFrame*);
    void (*contextLost)(void* user);
    void (*deinitialize)(void* user);
    void (*destroy)(void* user);
};

} // extern "C"

namespace {

template <typename T>
uint64_t handle(T value) {
    return reinterpret_cast<uint64_t>(static_cast<typename T::CType>(value));
}

class TopoHost final : public mln::style::CustomLayerHost {
public:
    explicit TopoHost(const BushlineTopoHost& host_)
        : host(host_) {}
    ~TopoHost() override { host.destroy(host.user); }

    // The instance and queue family are not in the init parameters; preRender has the backend.
    void initialize(const mln::style::CustomLayerInitParameters&) override {}

    void preRender(const mln::gfx::Context& context, const mln::style::CustomLayerRenderParameters& base) override {
        backend = &static_cast<const mln::vulkan::Context&>(context).getBackend();
        if (!live) {
            const BushlineTopoDevice device{
                .instance = handle(backend->getInstance().get()),
                .physicalDevice = handle(backend->getPhysicalDevice()),
                .device = handle(backend->getDevice().get()),
                .queueFamily = static_cast<uint32_t>(backend->getGraphicsQueueIndex()),
                .apiVersion = VK_API_VERSION_1_1,
            };
            host.initialize(host.user, &device);
            live = true;
        }
        const auto frame = describe(base);
        host.prepare(host.user, &frame);
    }

    void render(const mln::style::CustomLayerRenderParameters& base) override {
        if (!live || !backend) return;
        const auto frame = describe(base);
        host.render(host.user, &frame);
    }

    void contextLost() override {
        if (live) host.contextLost(host.user);
        live = false;
        backend = nullptr;
    }

    void deinitialize() override {
        if (live) host.deinitialize(host.user);
        live = false;
        backend = nullptr;
    }

private:
    BushlineTopoFrame describe(const mln::style::CustomLayerRenderParameters& base) const {
        // MapLibre builds the Vulkan parameters for both callbacks.
        const auto& params = static_cast<const mln::style::vulkan::CustomLayerRenderParameters&>(base);
        const auto& resource = backend->getDefaultRenderable().getResource<mln::vulkan::RenderableResource>();
        BushlineTopoFrame frame{};
        for (size_t i = 0; i < 16; ++i) frame.projection[i] = base.projectionMatrix[i];
        frame.width = base.width;
        frame.height = base.height;
        frame.zoom = base.zoom;
        frame.framebufferWidth = resource.getExtent().width;
        frame.framebufferHeight = resource.getExtent().height;
        frame.prerotation = params.screenPreRotationRadiansClockwise;
        frame.commandBuffer = handle(params.commandBuffer);
        frame.renderPass = handle(params.renderPass);
        return frame;
    }

    BushlineTopoHost host;
    mln::vulkan::RendererBackend* backend = nullptr;
    bool live = false;
};

} // namespace

// A mln::style::CustomLayerHost for org.maplibre.android.style.layers.CustomLayer, which takes ownership.
extern "C" __attribute__((visibility("default"), used)) void* bushline_topo_host_new(const BushlineTopoHost* host) {
    return static_cast<mln::style::CustomLayerHost*>(new TopoHost(*host));
}
