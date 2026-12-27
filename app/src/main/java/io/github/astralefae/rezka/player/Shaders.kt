package io.github.astralefae.rezka.player

import android.content.Context

/**
 * EASU and RCAS follow AMD FidelityFX Super Resolution 1.0 (MIT License, (c) 2021 Advanced Micro Devices).
 * The networks are Anime4K v4 (MIT License, (c) 2019-2021 bloc97), see assets/anime4k.txt.
 * Rows go from the bottom up here.
 */
internal object Shaders {
    const val VERTEX = """#version 300 es
void main() { gl_Position = vec4(float(gl_VertexID & 1) * 4.0 - 1.0, float(gl_VertexID >> 1) * 4.0 - 1.0, 0.0, 1.0); }"""

    /** Networks run at half precision: twice as fast on phones, and the error is far below one step of brightness. */
    private const val LIGHT = """#version 300 es
precision mediump float;
precision highp int;
precision mediump sampler2D;
out vec4 color;
"""
    private const val EXACT = """#version 300 es
precision highp float;
precision highp int;
precision mediump sampler2D;
uniform vec2 size;
out vec4 color;
float luma(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }
"""

    /** A frame of the decoder; [turn] is the matrix that comes with it. */
    const val DECODED = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
uniform samplerExternalOES t0;
uniform mat4 turn;
uniform vec2 size;
out vec4 color;
void main() { color = vec4(texture(t0, (turn * vec4(gl_FragCoord.xy / size, 0.0, 1.0)).xy).rgb, 1.0); }"""

    const val COPY = EXACT + "uniform sampler2D t0;\nvoid main() { color = vec4(texture(t0, gl_FragCoord.xy / size).rgb, 1.0); }"

    const val ADD = EXACT + """uniform sampler2D t0;
uniform sampler2D t1;
void main() {
  ivec2 p = ivec2(gl_FragCoord.xy);
  color = vec4(texelFetch(t0, p, 0).rgb + texelFetch(t1, p, 0).rgb, 1.0);
}"""

    /** The four channels are the brightness of the four pixels one becomes, the upper left first. */
    const val ADD_DOUBLE = EXACT + """uniform sampler2D t0;
uniform sampler2D t1;
void main() {
  ivec2 p = ivec2(gl_FragCoord.xy);
  int channel = (1 - (p.y & 1)) * 2 + (p.x & 1);
  color = vec4(texture(t0, gl_FragCoord.xy / size).rgb + texelFetch(t1, p >> 1, 0)[channel], 1.0);
}"""

    /** Enlarges along the edges; makes smaller by averaging. */
    const val SCALE = EXACT + """uniform sampler2D t0;
ivec2 last;
vec3 at(ivec2 p) { return texelFetch(t0, clamp(p, ivec2(0), last), 0).rgb; }
void edge(inout vec3 e, float w, float a, float b, float c, float d, float f) {
  float x = d - b;
  float y = f - a;
  float lx = clamp(abs(x) / max(max(abs(d - c), abs(c - b)), 1e-5), 0.0, 1.0);
  float ly = clamp(abs(y) / max(max(abs(f - c), abs(c - a)), 1e-5), 0.0, 1.0);
  e += vec3(x, y, lx * lx + ly * ly) * w;
}
const ivec2 OFF[12] = ivec2[12](ivec2(0, -1), ivec2(1, -1), ivec2(-1, 0), ivec2(0, 0), ivec2(1, 0), ivec2(2, 0),
  ivec2(-1, 1), ivec2(0, 1), ivec2(1, 1), ivec2(2, 1), ivec2(0, 2), ivec2(1, 2));
void main() {
  vec2 full = vec2(textureSize(t0, 0));
  last = ivec2(full) - 1;
  vec2 ratio = full / size;
  if (ratio.x > 1.001) {
    vec3 sum = vec3(0.0);
    for (int y = 0; y < 3; y++) for (int x = 0; x < 3; x++)
      sum += textureLod(t0, (gl_FragCoord.xy + (vec2(x, y) - 1.0) / 3.0) * ratio / full, 0.0).rgb;
    color = vec4(sum / 9.0, 1.0);
    return;
  }
  vec2 pos = gl_FragCoord.xy * ratio - 0.5;
  ivec2 o = ivec2(floor(pos));
  vec2 f = fract(pos);
  vec3 c[12];
  float l[12];
  for (int i = 0; i < 12; i++) { c[i] = at(o + OFF[i]); l[i] = luma(c[i]) * 2.0; }
  vec3 e = vec3(0.0);
  edge(e, (1.0 - f.x) * (1.0 - f.y), l[0], l[2], l[3], l[4], l[7]);
  edge(e, f.x * (1.0 - f.y), l[1], l[3], l[4], l[5], l[8]);
  edge(e, (1.0 - f.x) * f.y, l[3], l[6], l[7], l[8], l[10]);
  edge(e, f.x * f.y, l[4], l[7], l[8], l[9], l[11]);
  float d2 = dot(e.xy, e.xy);
  vec2 dir = d2 > 1.0 / 32768.0 ? e.xy / sqrt(d2) : vec2(1.0, 0.0);
  float len = e.z * e.z * 0.25;
  float stretch = 1.0 / max(abs(dir.x), abs(dir.y));
  vec2 len2 = vec2(1.0 + (stretch - 1.0) * len, 1.0 - 0.5 * len);
  float lob = 0.5 - 0.29 * len;
  float clip = 1.0 / lob;
  vec4 sum = vec4(0.0);
  for (int i = 0; i < 12; i++) {
    vec2 v = vec2(OFF[i]) - f;
    vec2 r = vec2(dot(v, dir), dot(v, vec2(-dir.y, dir.x))) * len2;
    float q = min(dot(r, r), clip);
    float a = lob * q - 1.0;
    float b = 0.4 * q - 1.0;
    sum += vec4(c[i], 1.0) * ((1.5625 * b * b - 0.5625) * a * a);
  }
  vec3 lo = min(min(c[3], c[4]), min(c[7], c[8]));
  vec3 hi = max(max(c[3], c[4]), max(c[7], c[8]));
  color = vec4(clamp(sum.rgb / sum.w, lo, hi), 1.0);
}"""

    /** Careful with noise, and with a little dither against stripes on smooth skies. */
    const val SHARPEN = EXACT + """uniform sampler2D t0;
const float STRENGTH = 0.5;
ivec2 last;
vec3 at(ivec2 p) { return texelFetch(t0, clamp(p, ivec2(0), last), 0).rgb; }
void main() {
  last = textureSize(t0, 0) - 1;
  ivec2 p = ivec2(gl_FragCoord.xy);
  vec3 e = at(p);
  vec3 b = at(p - ivec2(0, 1));
  vec3 d = at(p - ivec2(1, 0));
  vec3 f = at(p + ivec2(1, 0));
  vec3 h = at(p + ivec2(0, 1));
  vec3 lo = min(min(b, d), min(f, h));
  vec3 hi = max(max(b, d), max(f, h));
  float lb = luma(b); float ld = luma(d); float le = luma(e); float lf = luma(f); float lh = luma(h);
  float range = max(max(max(lb, ld), max(lf, lh)), le) - min(min(min(lb, ld), min(lf, lh)), le);
  float noise = 1.0 - 0.5 * clamp(abs((lb + ld + lf + lh) / 4.0 - le) / max(range, 1e-4), 0.0, 1.0);
  vec3 k = max(-lo / max(4.0 * hi, vec3(1e-4)), (1.0 - hi) / min(4.0 * lo - 4.0, vec3(-1e-4)));
  float lobe = clamp(max(k.r, max(k.g, k.b)), -0.1875, 0.0) * STRENGTH * noise;
  vec3 c = (lobe * (b + d + f + h) + e) / (4.0 * lobe + 1.0);
  float n = fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715)))) - 0.5;
  color = vec4(c + n / 255.0, 1.0);
}"""

    /** A 3x3 layer. [signed]: every input counts twice, its positive part and its negative part. */
    fun layer(weights: FloatArray, signed: Boolean) = buildString {
        append(LIGHT).append("uniform sampler2D t0;\nvoid main() {\n  ivec2 last = textureSize(t0, 0) - 1;\n  ivec2 p = ivec2(gl_FragCoord.xy);\n  vec4 v;\n  vec4 sum = ")
        append(vector("vec4", weights, weights.size - 4, 4)).append(";\n")
        for (point in 0 until 9) {
            val x = point / 3 - 1
            val y = 1 - point % 3 // the rows are upside down
            append("  v = texelFetch(t0, clamp(p + ivec2($x, $y), ivec2(0), last), 0);\n")
            append("  sum += ").append(vector("mat4", weights, point * 16, 16)).append(if (signed) " * max(v, 0.0);\n" else " * v;\n")
            if (signed) append("  sum += ").append(vector("mat4", weights, (point + 9) * 16, 16)).append(" * max(-v, 0.0);\n")
        }
        append("  color = sum;\n}")
    }

    /** The last layer: one point of every earlier layer. */
    fun gather(weights: FloatArray, inputs: Int) = buildString {
        append(LIGHT)
        repeat(inputs) { append("uniform sampler2D t$it;\n") }
        append("void main() {\n  ivec2 p = ivec2(gl_FragCoord.xy);\n  vec4 v;\n  vec4 sum = ").append(vector("vec4", weights, weights.size - 4, 4)).append(";\n")
        repeat(inputs) {
            append("  v = texelFetch(t$it, p, 0);\n")
            append("  sum += ").append(vector("mat4", weights, it * 32, 16)).append(" * max(v, 0.0);\n")
            append("  sum += ").append(vector("mat4", weights, it * 32 + 16, 16)).append(" * max(-v, 0.0);\n")
        }
        append("  color = sum;\n}")
    }

    // Pictures between the real ones. For two neighbouring frames the place every small block has moved to
    // is found, from a tiny copy of the picture to a larger one and in both directions; then any moment
    // between them is drawn by moving both frames towards it.

    const val HALVE = EXACT + """uniform sampler2D t0;
void main() {
  vec2 uv = gl_FragCoord.xy / size;
  vec2 d = 0.5 / size;
  vec4 c = texture(t0, uv) * 2.0;
  c += texture(t0, uv + d) + texture(t0, uv + vec2(-d.x, d.y)) + texture(t0, uv + vec2(d.x, -d.y)) + texture(t0, uv - d);
  color = c / 6.0;
}"""

    /** Vectors are kept in pixels of the original; one vector per 2x2 pixels of the level. t0 here, t1 there, t2 the coarser vectors. */
    const val SEARCH = EXACT + """uniform sampler2D t0;
uniform sampler2D t1;
uniform sampler2D t2;
uniform float scale; // pixels of the original in one here
uniform float first;
vec3 own[25];
vec2 at;
vec2 whole;
vec2 guess = vec2(0.0);
vec2 point(int i) { return (vec2(i % 5, i / 5) - 2.0) * 1.5; }
float cost(vec2 v) {
  float s = 0.0;
  for (int i = 0; i < 25; i++) s += dot(abs(own[i] - textureLod(t1, (at + point(i) + v) / whole, 0.0).rgb), vec3(1.0));
  return s / 75.0 + 0.0012 * min(length(v - guess), 8.0);
}
void main() {
  whole = vec2(textureSize(t0, 0));
  at = gl_FragCoord.xy / size * whole;
  for (int i = 0; i < 25; i++) own[i] = textureLod(t0, (at + point(i)) / whole, 0.0).rgb;
  vec2 best = vec2(0.0);
  float low;
  float jump = 1.0;
  if (first > 0.5) {
    low = cost(best) - 0.002;
    for (int y = -4; y <= 4; y++) for (int x = -5; x <= 5; x++) { vec2 v = vec2(x, y); float c = cost(v); if (c < low) { low = c; best = v; } }
    jump = 0.5;
  } else {
    ivec2 last = textureSize(t2, 0) - 1;
    guess = textureLod(t2, at / whole, 0.0).xy / scale;
    best = guess;
    low = cost(best);
    float zero = cost(vec2(0.0));
    if (zero < low) { low = zero; best = vec2(0.0); }
    ivec2 q = ivec2(at / whole * vec2(last + 1));
    for (int i = 0; i < 9; i++) {
      vec2 v = texelFetch(t2, clamp(q + ivec2(i % 3 - 1, i / 3 - 1), ivec2(0), last), 0).xy / scale;
      float c = cost(v);
      if (c < low) { low = c; best = v; }
    }
  }
  for (; jump > 0.2; jump *= 0.5) {
    vec2 start = best;
    for (int i = 0; i < 9; i++) if (i != 4) { vec2 v = start + jump * vec2(i % 3 - 1, i / 3 - 1); float c = cost(v); if (c < low) { low = c; best = v; } }
  }
  color = vec4(best * scale, low, 0.0);
}"""

    /** Takes the vector most like its neighbours: single wrong ones disappear, edges stay sharp. */
    const val MEDIAN = EXACT + """uniform sampler2D t0;
void main() {
  ivec2 last = textureSize(t0, 0) - 1;
  vec4 v[9];
  for (int i = 0; i < 9; i++) v[i] = texelFetch(t0, clamp(ivec2(gl_FragCoord.xy) + ivec2(i % 3 - 1, i / 3 - 1), ivec2(0), last), 0);
  vec4 best = v[4];
  float low = 1e9;
  for (int i = 0; i < 9; i++) {
    float s = 0.0;
    for (int j = 0; j < 9; j++) s += distance(v[i].xy, v[j].xy);
    if (i == 4) s *= 0.9;
    if (s < low) { low = s; best = v[i]; }
  }
  color = best;
}"""

    /** One number for the whole picture: 1 when the two frames are different scenes. t0 and t1 frames, t2 vectors. */
    const val CUT = EXACT + """uniform sampler2D t0;
uniform sampler2D t1;
uniform sampler2D t2;
void main() {
  float raw = 0.0;
  float left = 0.0;
  for (int y = 0; y < 18; y++) for (int x = 0; x < 32; x++) {
    vec2 uv = (vec2(x, y) + 0.5) / vec2(32.0, 18.0);
    raw += dot(abs(textureLod(t0, uv, 0.0).rgb - textureLod(t1, uv, 0.0).rgb), vec3(1.0 / 3.0));
    left += textureLod(t2, uv, 0.0).z;
  }
  raw /= 576.0;
  left /= 576.0;
  // What the movement can't explain: up to 0.005 for neighbours, from 0.024 for different scenes.
  bool cut = left > 0.018 || (left > 0.008 && left > 0.4 * raw);
  color = vec4(cut ? 1.0 : 0.0, raw, left, 0.0);
}"""

    /** t0, t1: frames. t2, t3: their small copies. t4, t5: vectors there and back. t6: [CUT]. */
    const val BETWEEN = EXACT + """uniform sampler2D t0;
uniform sampler2D t1;
uniform sampler2D t2;
uniform sampler2D t3;
uniform sampler2D t4;
uniform sampler2D t5;
uniform sampler2D t6;
uniform float moment; // 0..1
uniform vec2 full; // size of the original
float differ(vec2 p, vec2 q) {
  vec2 d = 2.0 / full;
  vec2 e = vec2(d.x, -d.y);
  vec3 s = 2.0 * abs(textureLod(t2, p, 0.0).rgb - textureLod(t3, q, 0.0).rgb);
  s += abs(textureLod(t2, p + d, 0.0).rgb - textureLod(t3, q + d, 0.0).rgb) + abs(textureLod(t2, p - d, 0.0).rgb - textureLod(t3, q - d, 0.0).rgb);
  s += abs(textureLod(t2, p + e, 0.0).rgb - textureLod(t3, q + e, 0.0).rgb) + abs(textureLod(t2, p - e, 0.0).rgb - textureLod(t3, q - e, 0.0).rgb);
  return dot(s, vec3(1.0)) / 18.0;
}
bool inside(vec2 p) { return all(greaterThanEqual(p, vec2(0.0))) && all(lessThanEqual(p, vec2(1.0))); }
vec4 candidate(vec2 p, vec2 q, float m, float bias) {
  if (!inside(p)) m = 1.0;
  if (!inside(q)) m = 0.0;
  return vec4(mix(textureLod(t0, p, 0.0).rgb, textureLod(t1, q, 0.0).rgb, m), 1.0) * exp(-60.0 * (differ(p, q) + bias));
}
void main() {
  vec2 x = gl_FragCoord.xy / size;
  float t = moment;
  if (t <= 0.001) { color = vec4(textureLod(t0, x, 0.0).rgb, 1.0); return; }
  if (t >= 0.999) { color = vec4(textureLod(t1, x, 0.0).rgb, 1.0); return; }
  if (texelFetch(t6, ivec2(0), 0).x > 0.5) { color = vec4((t < 0.5 ? textureLod(t0, x, 0.0) : textureLod(t1, x, 0.0)).rgb, 1.0); return; }
  vec4 sum = vec4(0.0);
  // The place itself and four near it: near an edge the right movement is often next door.
  for (int i = 0; i < 5; i++) {
    vec2 near = i < 4 ? 6.0 * vec2(i % 2 * 2 - 1, i / 2 * 2 - 1) / full : vec2(0.0);
    float bias = i < 4 ? 0.006 : 0.0;
    vec2 p = x;
    vec2 f = vec2(0.0);
    for (int k = 0; k < 3; k++) { f = textureLod(t4, p + near, 0.0).xy / full; p = x - t * f; }
    vec2 q = p + f;
    float lost = length((f + textureLod(t5, q, 0.0).xy / full) * full);
    sum += candidate(p, q, mix(t, 0.0, smoothstep(2.0, 6.0, lost) * 0.5), bias);
    q = x;
    for (int k = 0; k < 3; k++) { f = textureLod(t5, q + near, 0.0).xy / full; q = x - (1.0 - t) * f; }
    p = q + f;
    lost = length((f + textureLod(t4, p, 0.0).xy / full) * full);
    sum += candidate(p, q, mix(t, 1.0, smoothstep(2.0, 6.0, lost) * 0.5), bias);
  }
  // Things that stand still: captions, logos. Also what is left when no movement fits at all.
  sum += vec4(mix(textureLod(t0, x, 0.0).rgb, textureLod(t1, x, 0.0).rgb, t), 1.0) * exp(-60.0 * min(differ(x, x) + 0.012, 0.07));
  color = vec4(sum.rgb / max(sum.a, 1e-20), 1.0);
}"""

    private fun vector(type: String, weights: FloatArray, from: Int, count: Int) =
        (from until from + count).joinToString(", ", "$type(", ")") { weights[it].toString() }

    fun nets(context: Context): Map<String, List<FloatArray>> = context.assets.open("anime4k.txt").bufferedReader().use { parse(it.readLines()) }

    fun parse(lines: List<String>): Map<String, List<FloatArray>> {
        val nets = mutableMapOf<String, MutableList<FloatArray>>()
        var name = ""
        for (line in lines) when {
            line.isBlank() || line.startsWith("#") -> Unit
            line.startsWith("=") -> name = line.drop(1)
            else -> nets.getOrPut(name) { mutableListOf() } += line.split(' ').map { it.toFloat() }.toFloatArray()
        }
        return nets
    }
}
