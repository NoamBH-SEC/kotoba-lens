// Kotoba Lens frame generation: makes in-between video frames with RIFE v4.6 (ncnn).
// A small C interface over rife-ncnn-vulkan (MIT, nihui), used by the Android app through JNI.
#pragma once
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

// Loads the model from a folder holding flownet.param and flownet.bin.
// gpu: 1 to use the phone's GPU (Vulkan), 0 for the CPU. Returns null if it fails.
void *fg_create(const char *modelDir, int gpu, int threads);

// Makes the frame at time t (0 < t < 1) between frame a and frame b.
// a, b and out are RGBA pixels, w x h, rows of `stride` bytes. Returns 0 on success.
int fg_interpolate(void *fg, const uint8_t *a, const uint8_t *b, int w, int h, int stride, float t, uint8_t *out);

// True if the GPU is being used.
int fg_uses_gpu(void *fg);

void fg_destroy(void *fg);

#ifdef __cplusplus
}
#endif
