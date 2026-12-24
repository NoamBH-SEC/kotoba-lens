package com.kotobalens.video.enhance

/**
 * The two steps every picture of a finished video goes through on the phone's graphics chip (OpenGL ES 3.0). Kept
 * apart from the Android code so they can be tried on a computer: a browser's WebGL 2 runs exactly the same text.
 */
object Shaders {
    const val VERTEX = """#version 300 es
in vec2 pos;
out vec2 uv;
uniform float flip;
void main() {
    uv = vec2(pos.x * 0.5 + 0.5, 0.5 + 0.5 * flip * pos.y);
    gl_Position = vec4(pos, 0.0, 1.0);
}"""

    // Catmull-Rom scaling in 9 reads
    private const val BICUBIC = """
vec4 bicubic(sampler2D t, vec2 p, vec2 size) {
    vec2 sp = p * size;
    vec2 tc = floor(sp - 0.5) + 0.5;
    vec2 f = sp - tc;
    vec2 w0 = f * (-0.5 + f * (1.0 - 0.5 * f));
    vec2 w1 = 1.0 + f * f * (-2.5 + 1.5 * f);
    vec2 w2 = f * (0.5 + f * (2.0 - 1.5 * f));
    vec2 w3 = f * f * (-0.5 + 0.5 * f);
    vec2 w12 = w1 + w2;
    vec2 t0 = (tc - 1.0) / size;
    vec2 t3 = (tc + 2.0) / size;
    vec2 t12 = (tc + w2 / w12) / size;
    return texture(t, vec2(t0.x, t0.y)) * w0.x * w0.y
         + texture(t, vec2(t12.x, t0.y)) * w12.x * w0.y
         + texture(t, vec2(t3.x, t0.y)) * w3.x * w0.y
         + texture(t, vec2(t0.x, t12.y)) * w0.x * w12.y
         + texture(t, vec2(t12.x, t12.y)) * w12.x * w12.y
         + texture(t, vec2(t3.x, t12.y)) * w3.x * w12.y
         + texture(t, vec2(t0.x, t3.y)) * w0.x * w3.y
         + texture(t, vec2(t12.x, t3.y)) * w12.x * w3.y
         + texture(t, vec2(t3.x, t3.y)) * w3.x * w3.y;
}
"""

    /**
     * Step 1, noise: blends the picture with what the earlier ones showed of the same things. The earlier result is
     * moved to fit first (the whole picture's movement, and a mesh for what moves by itself); where it still doesn't
     * fit, only this picture counts, lightly smoothed. The alpha channel holds how many pictures went in (/ 16).
     */
    const val DENOISE = """#version 300 es
precision highp float;
precision highp sampler2D;
uniform sampler2D cur;
uniform sampler2D hist;
uniform sampler2D mesh;
uniform vec2 size;
uniform vec4 move;       // a, b, tx, ty: where a point was in the earlier picture
uniform float have;      // 1: there is an earlier picture that fits
uniform float light;     // the earlier picture is made this much brighter to match
uniform float noise;     // grain, 0..1
uniform float most;      // at most this many pictures are blended
in vec2 uv;
out vec4 color;
$BICUBIC
const vec3 Y = vec3(0.299, 0.587, 0.114);
void main() {
    vec2 px = 1.0 / size;
    float aspect = size.x / size.y;
    vec3 c = texture(cur, uv).rgb;
    // Around this spot: the average, the spread, and an average of only what looks alike
    vec3 m = vec3(0.0), m2 = vec3(0.0), alike = vec3(0.0);
    float aw = 0.0;
    float g = 2.2 * noise + 0.006;
    for (int y = -1; y <= 1; y++) for (int x = -1; x <= 1; x++) {
        vec3 s = texture(cur, uv + vec2(x, y) * px).rgb;
        m += s; m2 += s * s;
        vec3 d = s - c;
        float w = exp(-dot(d, d) / (3.0 * g * g)) * ((x == 0 && y == 0) ? 1.0 : 0.7);
        alike += s * w; aw += w;
    }
    m /= 9.0;
    vec3 dev = sqrt(max(m2 / 9.0 - m * m, 0.0));
    alike /= aw;
    vec3 single = mix(c, alike, smoothstep(0.004, 0.02, noise) * 0.8);

    vec2 p = (uv - 0.5) * vec2(aspect, 1.0);
    // (the mesh's outer points lie on the picture's edge, so its texels are read from middle to middle)
    vec2 gridSize = vec2(textureSize(mesh, 0));
    vec2 own = texture(mesh, (uv * (gridSize - 1.0) + 0.5) / gridSize).rg;
    vec2 q = vec2(move.x * p.x - move.y * p.y, move.y * p.x + move.x * p.y) + move.zw + own;
    vec2 at = q / vec2(aspect, 1.0) + 0.5;
    vec2 edge = min(at, 1.0 - at) * size;
    float inside = have * step(1.0, min(edge.x, edge.y));

    vec4 h = bicubic(hist, at, size);
    vec3 old = h.rgb * light;
    float count = texture(hist, at).a * 16.0;
    // Does it fit? Compared as small averages, so grain doesn't count as a difference
    vec3 hm = (texture(hist, at).rgb * 2.0 + texture(hist, at + vec2(px.x, 0.0)).rgb + texture(hist, at - vec2(px.x, 0.0)).rgb
             + texture(hist, at + vec2(0.0, px.y)).rgb + texture(hist, at - vec2(0.0, px.y)).rgb) / 6.0 * light;
    vec3 cm = (c * 2.0 + texture(cur, uv + vec2(px.x, 0.0)).rgb + texture(cur, uv - vec2(px.x, 0.0)).rgb
             + texture(cur, uv + vec2(0.0, px.y)).rgb + texture(cur, uv - vec2(0.0, px.y)).rgb) / 6.0;
    vec3 diff = abs(hm - cm);
    float d = max(dot(diff, Y), 0.5 * max(diff.r, diff.b));
    float detail = dot(dev, Y);
    // Differences up to the grain are expected, and a little more where there are edges
    float expected = noise * 0.55 + max(detail - noise, 0.0) * 0.10 + 0.004;
    float r = max(d - expected, 0.0) / (expected * 1.2);
    float fit = inside * exp(-r * r);
    // Never outside what is around this spot now: stops trails
    vec3 room = dev * 1.25 + noise * 0.5 + 0.004;
    old = clamp(old, m - room, m + room);

    float n = min(count * fit + 1.0, most);
    vec3 fresh = mix(single, c, clamp((n - 1.0) / 3.0, 0.0, 1.0));     // enough pictures: no need to smooth this one
    color = vec4(mix(old, fresh, 1.0 / n), n / 16.0);
}"""

    /**
     * Step 2: the steadied, straightened, enlarged and sharpened picture with its colours set.
     */
    const val FINISH = """#version 300 es
precision highp float;
precision highp sampler2D;
uniform sampler2D tex;
uniform vec2 size;       // of tex
uniform vec4 steady;     // a, b, tx, ty: from the steady picture to where it is in this one (the crop is in a and b)
uniform vec4 wobble;     // how a point moves while the rows are read from top to bottom: per picture height
uniform vec2 outSize;
uniform float sharp;
uniform float grain;     // noise still left, 0..1
uniform float gain;
uniform vec3 white;      // white balance
uniform vec4 look;       // black point, 1 / (white point - black point), gamma, saturation
uniform float seed;
in vec2 uv;
out vec4 color;
$BICUBIC
const vec3 Y = vec3(0.299, 0.587, 0.114);
float hash(vec2 p) { vec3 q = fract(vec3(p.xyx) * 0.1031); q += dot(q, q.yzx + 33.33); return fract((q.x + q.y) * q.z); }
void main() {
    float aspect = size.x / size.y;
    vec2 p = (uv - 0.5) * vec2(outSize.x / outSize.y, 1.0);
    vec2 q = vec2(steady.x * p.x - steady.y * p.y, steady.y * p.x + steady.x * p.y) + steady.zw;
    // The camera reads the picture row by row, so a movement bends it: undone here
    vec2 v = vec2(wobble.x * q.x - wobble.y * q.y, wobble.y * q.x + wobble.x * q.y) + wobble.zw;
    q -= v * q.y;
    vec2 at = clamp(q / vec2(aspect, 1.0) + 0.5, 0.5 / size, 1.0 - 0.5 / size);
    vec3 c = clamp(bicubic(tex, at, size).rgb, 0.0, 1.0);

    // Sharper: fine detail (a pixel around) and texture (two pixels around), only what stands out from the grain
    vec2 px = 1.0 / size;
    vec3 n1 = texture(tex, at + vec2(0.0, -px.y)).rgb, n2 = texture(tex, at + vec2(0.0, px.y)).rgb;
    vec3 n3 = texture(tex, at + vec2(px.x, 0.0)).rgb, n4 = texture(tex, at - vec2(px.x, 0.0)).rgb;
    vec3 f1 = texture(tex, at + vec2(1.7, 1.7) * px).rgb, f2 = texture(tex, at + vec2(-1.7, 1.7) * px).rgb;
    vec3 f3 = texture(tex, at + vec2(1.7, -1.7) * px).rgb, f4 = texture(tex, at + vec2(-1.7, -1.7) * px).rgb;
    float y = dot(c, Y);
    float near = dot(n1 + n2 + n3 + n4, Y) * 0.25;
    float far = dot(f1 + f2 + f3 + f4, Y) * 0.25;
    float lo = min(min(min(dot(n1, Y), dot(n2, Y)), min(dot(n3, Y), dot(n4, Y))), y);
    float hi = max(max(max(dot(n1, Y), dot(n2, Y)), max(dot(n3, Y), dot(n4, Y))), y);
    float fine = y - near, broad = (near + y) * 0.5 - far;
    float t = grain * 1.2 + 0.002;
    fine *= smoothstep(t, 3.0 * t, abs(fine));
    broad *= smoothstep(t * 0.7, 2.5 * t, abs(broad));
    float contrast = hi - lo;
    float calm = 1.0 - smoothstep(0.18, 0.65, contrast);          // strong edges are sharp enough
    float want = y + sharp * calm * (1.6 * fine + 0.5 * broad);
    float over = 0.25 * contrast + 0.004;                         // hardly past what is around: no halos
    want = clamp(want, lo - over, hi + over);
    c += want - y;

    c *= gain * white;
    c = max((c - look.x) * look.y, 0.0);
    // Highlights bend over softly instead of being cut off
    c = mix(c, 1.0 - 0.12 * exp(-(c - 0.88) / 0.12), step(0.88, c));
    c = pow(c, vec3(look.z));
    float l = dot(c, Y);
    float colourful = max(max(c.r, c.g), c.b) - min(min(c.r, c.g), c.b);
    c = l + (c - l) * (1.0 + (look.w - 1.0) * (1.0 - smoothstep(0.3, 0.8, colourful)));
    c += (hash(gl_FragCoord.xy + seed) - 0.5) / 255.0;            // breaks up steps in skies and walls
    color = vec4(clamp(c, 0.0, 1.0), 1.0);
}"""
}
