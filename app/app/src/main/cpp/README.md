# Frame generation (RIFE)

`rife*.{cpp,h,comp}`, `warp*.{cpp,comp}` and `rife_ops.h` come from
[rife-ncnn-vulkan](https://github.com/nihui/rife-ncnn-vulkan) at commit `a7532fc3f9f8f008cd6eecd6f2ffe2a9698e0cf7`
(MIT, see `LICENSE-rife-ncnn-vulkan.txt`). Leave them as they are, so they can be compared with the original. Two lines
differ, both for the newer ncnn used here:

- `rife.cpp`: `set_vulkan_device` is only called when there is a GPU (newer ncnn crashes otherwise).
- `warp.cpp`: the pack8 GPU shader is never used (newer ncnn has no pack8 on the GPU).

The other files (`framegen*`, `fgtest.cpp`, `CMakeLists.txt`) are this app's own. ncnn itself and the model are fetched
when the app is built: `.github/scripts/fetch-frame-gen.sh`.
