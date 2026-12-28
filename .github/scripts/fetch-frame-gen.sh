#!/usr/bin/env bash
# AI frame generation for the Video screen: ncnn (Tencent, BSD) and the RIFE 4.6 model (MIT, from
# rife-ncnn-vulkan). Fetched at build time rather than kept in the repository; pinned versions and checksums.
set -euo pipefail
curl -sSfL --retry 3 -o ncnn.zip https://github.com/Tencent/ncnn/releases/download/20250916/ncnn-20250916-android-vulkan.zip
echo "27e94224e63a74359e4cbf37b9ad86bdeff9d751f737ab7a32971c01ff048ee8  ncnn.zip" | sha256sum -c -
unzip -q ncnn.zip -d ncnn-tmp
mkdir -p app/app/src/main/cpp/ncnn
mv ncnn-tmp/ncnn-20250916-android-vulkan/arm64-v8a app/app/src/main/cpp/ncnn/
rm -rf ncnn.zip ncnn-tmp
M=app/app/src/main/assets/rife-v4.6
mkdir -p $M
for f in flownet.param flownet.bin; do
  curl -sSfL --retry 3 -o $M/$f https://raw.githubusercontent.com/nihui/rife-ncnn-vulkan/a7532fc3f9f8f008cd6eecd6f2ffe2a9698e0cf7/models/rife-v4.6/$f
done
sha256sum -c - <<EOF
724569596bcd1e7b9fa50455c604777ebed99746d2ef40aa86e31b5725f1053c  $M/flownet.param
f334ed2260149ce0188a6dcf049844e8b0cdd912e01cbcfb63553157d2508958  $M/flownet.bin
EOF
ls -la $M app/app/src/main/cpp/ncnn/arm64-v8a/lib
