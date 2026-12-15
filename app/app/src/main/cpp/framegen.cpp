// Kotoba Lens frame generation (see framegen.h).
#include "framegen.h"

#include <memory>
#include <mutex>
#include <string>
#include <vector>
#include "rife.h"
#include "gpu.h"

namespace {
// ncnn's GPU instance is shared by every FrameGen: created with the first, destroyed with the last.
std::mutex gpuLock;
int gpuUsers = 0;

struct FrameGen {
    std::unique_ptr<RIFE> rife;
    bool gpu = false;
    std::vector<uint8_t> rgbA, rgbB, rgbOut;
};

void rgbaToRgb(const uint8_t *src, int w, int h, int stride, std::vector<uint8_t> &dst) {
    dst.resize((size_t)w * h * 3);
    uint8_t *d = dst.data();
    for (int y = 0; y < h; y++) {
        const uint8_t *s = src + (size_t)y * stride;
        for (int x = 0; x < w; x++) { d[0] = s[0]; d[1] = s[1]; d[2] = s[2]; d += 3; s += 4; }
    }
}
}  // namespace

extern "C" void *fg_create(const char *modelDir, int gpu, int threads) {
    if (!modelDir) return nullptr;
    std::unique_ptr<FrameGen> f(new FrameGen());
    int gpuId = -1;
    if (gpu) {
        std::lock_guard<std::mutex> g(gpuLock);
        if (gpuUsers == 0) ncnn::create_gpu_instance();
        if (ncnn::get_gpu_count() > 0) {
            gpuId = ncnn::get_default_gpu_index();
            gpuUsers++;
            f->gpu = true;
        } else if (gpuUsers == 0) {
            ncnn::destroy_gpu_instance();     // no Vulkan GPU: the CPU does it
        }
    }
    // gpuid, tta, tta temporal, uhd, threads, rife v2, rife v4
    f->rife.reset(new RIFE(gpuId, false, false, false, threads > 0 ? threads : 4, false, true));
    if (f->rife->load(std::string(modelDir)) != 0) {
        fg_destroy(f.release());
        return nullptr;
    }
    return f.release();
}

extern "C" int fg_interpolate(void *p, const uint8_t *a, const uint8_t *b, int w, int h, int stride, float t, uint8_t *out) {
    auto *f = (FrameGen *)p;
    if (!f || !f->rife || w <= 0 || h <= 0) return -1;
    rgbaToRgb(a, w, h, stride, f->rgbA);
    rgbaToRgb(b, w, h, stride, f->rgbB);
    f->rgbOut.resize((size_t)w * h * 3);
    ncnn::Mat in0(w, h, (void *)f->rgbA.data(), (size_t)3, 3);
    ncnn::Mat in1(w, h, (void *)f->rgbB.data(), (size_t)3, 3);
    ncnn::Mat outm(w, h, (void *)f->rgbOut.data(), (size_t)3, 3);
    int r = f->rife->process(in0, in1, t, outm);
    if (r != 0) return r;
    // process() may hand back one of the inputs (t = 0 or 1); copy whatever it points at
    const uint8_t *src = (const uint8_t *)outm.data;
    for (int y = 0; y < h; y++) {
        uint8_t *d = out + (size_t)y * stride;
        const uint8_t *s = src + (size_t)y * w * 3;
        for (int x = 0; x < w; x++) { d[0] = s[0]; d[1] = s[1]; d[2] = s[2]; d[3] = 255; d += 4; s += 3; }
    }
    return 0;
}

extern "C" int fg_uses_gpu(void *p) { return p && ((FrameGen *)p)->gpu ? 1 : 0; }

extern "C" void fg_destroy(void *p) {
    auto *f = (FrameGen *)p;
    if (!f) return;
    f->rife.reset();                          // its GPU objects go before the shared instance
    if (f->gpu) {
        std::lock_guard<std::mutex> g(gpuLock);
        if (--gpuUsers == 0) ncnn::destroy_gpu_instance();
    }
    delete f;
}
