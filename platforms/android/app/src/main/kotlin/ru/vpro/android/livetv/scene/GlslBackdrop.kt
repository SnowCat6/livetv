package ru.vpro.android.livetv.scene

/**
 * Шейдеры фона «О программе» — перенос формул нативного контура без изменений.
 *
 * Небо считается одним полноэкранным треугольником по `gl_VertexID`:
 * база, свечение и затемнение живут во фрагменте. Ленты — отдельный проход,
 * форма волны и цвет по горизонтали считаются в вершинном шейдере. Производные
 * во фрагменте нужны только для сглаживания кромки, `fwidth` остаётся.
 *
 * Автор: SnowCat.
 */
internal object GlslBackdrop {

    const val SKY_VS = """#version 300 es
out vec2 vUv;
void main(){
    vec2 p = vec2(
        float((gl_VertexID << 1) & 2),
        float(gl_VertexID & 2));
    gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
    vUv = vec2(p.x, 1.0 - p.y);
}"""

    const val SKY_FS = """#version 300 es
precision highp float;
in vec2 vUv;
uniform vec2 uSize;
uniform int uMode;
uniform vec2 uGlowCenter;
uniform float uGlowInvR;
uniform vec4 uGlowColor;
uniform vec4 uBgTop;
uniform vec4 uBgMid;
uniform vec4 uBgBottom;
uniform vec4 uScrimMid;
uniform vec4 uScrimBottom;
out vec4 o;

vec3 baseColor(float y){
    if (y <= 0.52) return mix(uBgTop.rgb, uBgMid.rgb, y / 0.52);
    return mix(uBgMid.rgb, uBgBottom.rgb, (y - 0.52) / 0.48);
}

void main(){
    vec3 color = baseColor(vUv.y);
    if (uMode >= 3) {
        vec2 dp = (vUv * uSize - uGlowCenter) * uGlowInvR;
        float d2 = dot(dp, dp);
        if (d2 < 1.0) {
            float k = 1.0 - d2;
            float a = uGlowColor.a * k * k * k;
            color = mix(color, uGlowColor.rgb, clamp(a, 0.0, 1.0));
        }
    }
    if (uMode >= 2 && vUv.y > 0.52) {
        float t = (vUv.y - 0.52) / 0.48;
        float a = (t <= 0.55)
            ? mix(0.0, uScrimMid.a, t / 0.55)
            : mix(uScrimMid.a, uScrimBottom.a, (t - 0.55) / 0.45);
        color = mix(color, uBgTop.rgb, clamp(a, 0.0, 1.0));
    }
    o = vec4(color, 1.0);
}"""

    const val WAVE_VS = """#version 300 es
layout(location=0) in vec2 aPos;
uniform vec2 uSize;
uniform float uTime;
uniform vec2 uOffset;
uniform vec4 uWave0;
uniform vec2 uWave1;
uniform float uPad;
uniform vec4 uLeft;
uniform vec4 uRight;
uniform int uMode;
uniform vec4 uBgTop;
uniform vec4 uScrimMid;
uniform vec4 uScrimBottom;
out float vV;
out float vRamp;
out vec3 vColor;
out float vScrim;
void main(){
    float sx = aPos.x;
    float x = sx * uSize.x;
    float u = sx + mod(uOffset.x / max(uSize.x, 1.0), 62.831853);
    float y = uWave0.x
        + sin(u * 7.4 + uTime * uWave0.z + uWave0.w) * uWave0.y
        + sin(u * 2.7 - uTime * 0.37 + uWave0.w) * uWave0.y * 0.38;
    float vv = aPos.y / max(uPad, 1.0);
    y += vv * uWave1.x + uOffset.y;
    gl_Position = vec4(
        x / max(uSize.x, 1.0) * 2.0 - 1.0,
        1.0 - y / max(uSize.y, 1.0) * 2.0,
        0.0, 1.0);
    vV = vv;
    vRamp = clamp(1.0 - abs(2.0 * sx - 1.0), 0.0, 1.0);
    vColor = mix(uLeft.rgb, uRight.rgb, clamp(sx * 2.0, 0.0, 1.0));
    float yn = y / max(uSize.y, 1.0);
    if (uMode >= 2 && yn > 0.52) {
        float t = (yn - 0.52) / 0.48;
        vScrim = (t <= 0.55)
            ? mix(0.0, uScrimMid.a, t / 0.55)
            : mix(uScrimMid.a, uScrimBottom.a, (t - 0.55) / 0.45);
    } else {
        vScrim = 0.0;
    }
}"""

    const val WAVE_FS = """#version 300 es
precision highp float;
in float vV;
in float vRamp;
in vec3 vColor;
in float vScrim;
uniform float uAlpha;
uniform float uCore;
uniform float uCoreOn;
uniform float uCoreScale;
uniform float uAA;
uniform float uEdge;
uniform float uHalfPx;
uniform vec4 uBgTop;
out vec4 o;
void main(){
    float fw = max(fwidth(vV), 0.0001);
    float v = abs(vV);
    float px = (v - 1.0) / fw;
    float cover = 1.0 - smoothstep(-0.75, 0.75, px);
    float a;
    if (uEdge > 0.5) {
        float w = 2.5 / max(uHalfPx, 1.0);
        float inner = smoothstep(1.0 - w, 1.0 - 0.5 * max(uAA, 0.0001), v);
        a = uAlpha * vRamp * inner * cover;
    } else {
        a = uAlpha * vRamp * cover;
        if (uCoreOn > 0.5) {
            float corePx = (v - uCore) / fw;
            float core = 1.0 - smoothstep(-0.75, 0.75, corePx);
            float ac = uAlpha * vRamp * core * uCoreScale;
            a = ac + a * (1.0 - ac);
        }
    }
    if (a <= 0.002) discard;
    o = vec4(mix(vColor, uBgTop.rgb, clamp(vScrim, 0.0, 1.0)), a);
}"""

    const val BLIT_FS = """#version 300 es
precision mediump float;
in vec2 vUv;
uniform sampler2D uTex;
out vec4 o;
void main(){ o = vec4(texture(uTex, vec2(vUv.x, 1.0 - vUv.y)).rgb, 1.0); }"""
}
