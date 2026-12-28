#!/usr/bin/env bash
# Builds the frame generation code for this computer and makes one in-between picture with it, on the CPU: a square
# that is at 60 in one picture and at 80 in the next has to be at about 70. Needs the model (fetch-frame-gen.sh).
set -euo pipefail
cd "$(dirname "$0")/../.."
ROOT=$PWD; W=$(mktemp -d); trap 'rm -rf "$W"' EXIT; cd "$W"
curl -sSfL --retry 3 -o ncnn.zip https://github.com/Tencent/ncnn/releases/download/20250916/ncnn-20250916-ubuntu-2404.zip
echo "c83ea6a0c3f2013553fbe5b626e4a5c350df90606c1974739c66278eb6cc00f2  ncnn.zip" | sha256sum -c -
unzip -q ncnn.zip
cmake -S "$ROOT/app/app/src/main/cpp" -B build -DFG_HOST_TEST=ON -Dncnn_DIR="$W/ncnn-20250916-ubuntu-2404/lib/cmake/ncnn"
cmake --build build -j"$(nproc)"
python3 - <<'EOF'
W, H = 256, 128
def picture(name, x0):
    rows = []
    for y in range(H):
        for x in range(W):
            v = 220 if 40 <= y < 80 and x0 <= x < x0 + 40 else 40
            rows += (v, v, v, 255)
    open(name, "wb").write(bytes(rows))
picture("a.rgba", 60); picture("b.rgba", 80)
EOF
./build/fgtest "$ROOT/app/app/src/main/assets/rife-v4.6" 0 256 128 a.rgba b.rgba 0.5 out.rgba
python3 - <<'EOF'
row = open("out.rgba", "rb").read()[60 * 256 * 4:61 * 256 * 4:4]
on = [x for x, v in enumerate(row) if v > 130]
print("the square is at", on[0], "to", on[-1])
assert abs(on[0] - 70) <= 3 and abs(on[-1] - 109) <= 3, "it should be halfway, at 70 to 109"
EOF
