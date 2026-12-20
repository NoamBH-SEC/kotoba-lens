#!/usr/bin/env bash
# AI frame generation for the Video screen: ncnn (Tencent, BSD) and the RIFE 4.6 model (MIT, from
# rife-ncnn-vulkan). Fetched at build time rather than kept in the repository; pinned versions and checksums.
set -euo pipefail
curl -sSfL -o ncnn.zip https://github.com/Tencent/ncnn/releases/download/20250916/ncnn-20250916-android-vulkan.zip
echo "27e94224e63a74359e4cbf37b9ad86bdeff9d751f737ab7a32971c01ff048ee8  ncnn.zip" | sha256sum -c -
unzip -q ncnn.zip -d ncnn-tmp
mkdir -p app/app/src/main/cpp/ncnn
mv ncnn-tmp/ncnn-20250916-android-vulkan/arm64-v8a app/app/src/main/cpp/ncnn/
rm -rf ncnn.zip ncnn-tmp
M=app/app/src/main/assets/rife-v4.6
mkdir -p $M
for f in flownet.param flownet.bin; do
  curl -sSfL -o $M/$f https://raw.githubusercontent.com/nihui/rife-ncnn-vulkan/a7532fc3f9f8f008cd6eecd6f2ffe2a9698e0cf7/models/rife-v4.6/$f
done
ls -la $M app/app/src/main/cpp/ncnn/arm64-v8a/lib
