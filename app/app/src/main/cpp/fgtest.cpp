// Computer test for framegen: fgtest <modeldir> <gpu 0/1> <w> <h> <a.rgba> <b.rgba> <t> <out.rgba>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <vector>
#include "framegen.h"

static bool readAll(const char *p, std::vector<uint8_t> &v) {
    FILE *f = fopen(p, "rb");
    if (!f) return false;
    size_t n = fread(v.data(), 1, v.size(), f);
    fclose(f);
    return n == v.size();
}

int main(int argc, char **argv) {
    if (argc < 9) { fprintf(stderr, "usage\n"); return 2; }
    int w = atoi(argv[3]), h = atoi(argv[4]);
    std::vector<uint8_t> a((size_t)w * h * 4), b(a.size()), o(a.size());
    if (!readAll(argv[5], a) || !readAll(argv[6], b)) { fprintf(stderr, "read failed\n"); return 1; }
    void *fg = fg_create(argv[1], atoi(argv[2]), 4);
    if (!fg) { fprintf(stderr, "load failed\n"); return 1; }
    printf("gpu=%d\n", fg_uses_gpu(fg));
    for (int i = 0; i < 3; i++) {
        auto t0 = std::chrono::steady_clock::now();
        int r = fg_interpolate(fg, a.data(), b.data(), w, h, w * 4, (float)atof(argv[7]), o.data());
        auto ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
        printf("run %d: r=%d %.1f ms\n", i, r, ms);
    }
    FILE *f = fopen(argv[8], "wb");
    fwrite(o.data(), 1, o.size(), f);
    fclose(f);
    fg_destroy(fg);
    return 0;
}
