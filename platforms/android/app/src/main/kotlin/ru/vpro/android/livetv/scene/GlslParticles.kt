package ru.vpro.android.livetv.scene

/**
 * Шейдеры мелких слоёв: звёзды, пыль, искры, кольца, росчерки и спрайты.
 *
 * Звёзды — точки с круглым профилем; пыль и искры — инстансные квадраты с
 * диском во фрагменте; кольца — тот же квадрат с кольцевым SDF; росчерки —
 * готовые треугольники, собранные на CPU; спрайт корабля — один текстурный
 * квадрат с поворотом. Никакого текста в GL нет.
 *
 * Автор: SnowCat.
 */
internal object GlslParticles {

    const val STAR_VS = """#version 300 es
layout(location=0) in vec2 aPos;
layout(location=1) in float aSize;
layout(location=2) in vec4 aColor;
uniform vec2 uViewport;
out vec4 vColor;
void main(){
    gl_Position = vec4(aPos.x / max(uViewport.x, 1.0) * 2.0 - 1.0,
                       1.0 - aPos.y / max(uViewport.y, 1.0) * 2.0, 0.0, 1.0);
    gl_PointSize = max(aSize, 1.0);
    vColor = aColor;
}"""

    const val STAR_FS = """#version 300 es
precision mediump float;
in vec4 vColor;
out vec4 o;
void main(){
    vec2 d = gl_PointCoord * 2.0 - 1.0;
    float r = length(d);
    float a = (1.0 - smoothstep(0.55, 1.0, r)) * vColor.a;
    if (a <= 0.002) discard;
    o = vec4(vColor.rgb, a);
}"""

    const val DISC_VS = """#version 300 es
layout(location=0) in vec2 aCorner;
layout(location=1) in vec4 aInst;
layout(location=2) in vec4 aColor;
uniform vec2 uViewport;
out vec2 vUv;
out vec4 vColor;
void main(){
    vec2 p = aInst.xy + aCorner * aInst.z * 0.5;
    gl_Position = vec4(p.x / max(uViewport.x, 1.0) * 2.0 - 1.0,
                       1.0 - p.y / max(uViewport.y, 1.0) * 2.0, 0.0, 1.0);
    vUv = aCorner;
    vColor = vec4(aColor.rgb, aColor.a * aInst.w);
}"""

    const val DISC_FS = """#version 300 es
precision mediump float;
in vec2 vUv;
in vec4 vColor;
out vec4 o;
void main(){
    float r = length(vUv);
    float a = (1.0 - smoothstep(0.60, 1.0, r)) * vColor.a;
    if (a <= 0.002) discard;
    o = vec4(vColor.rgb, a);
}"""

    const val RING_VS = """#version 300 es
layout(location=0) in vec2 aCorner;
layout(location=1) in vec4 aRing;
layout(location=2) in vec4 aColor;
uniform vec2 uViewport;
out float vReach;
out float vRadius;
out float vWidth;
out vec4 vColor;
void main(){
    float extent = aRing.z + aRing.w;
    vec2 p = aRing.xy + aCorner * extent;
    gl_Position = vec4(p.x / max(uViewport.x, 1.0) * 2.0 - 1.0,
                       1.0 - p.y / max(uViewport.y, 1.0) * 2.0, 0.0, 1.0);
    vReach = length(aCorner) * extent;
    vRadius = aRing.z;
    vWidth = aRing.w;
    vColor = aColor;
}"""

    const val RING_FS = """#version 300 es
precision mediump float;
in float vReach;
in float vRadius;
in float vWidth;
in vec4 vColor;
out vec4 o;
void main(){
    float aa = max(fwidth(vReach), 0.0001);
    float edge = abs(vReach - vRadius);
    float a = 1.0 - smoothstep(vWidth * 0.5 - aa, vWidth * 0.5 + aa, edge);
    a *= vColor.a;
    if (a <= 0.002) discard;
    o = vec4(vColor.rgb, a);
}"""

    const val STREAK_VS = """#version 300 es
layout(location=0) in vec2 aPos;
layout(location=1) in vec4 aColor;
uniform vec2 uViewport;
out vec4 vColor;
void main(){
    gl_Position = vec4(aPos.x / max(uViewport.x, 1.0) * 2.0 - 1.0,
                       1.0 - aPos.y / max(uViewport.y, 1.0) * 2.0, 0.0, 1.0);
    vColor = aColor;
}"""

    const val STREAK_FS = """#version 300 es
precision mediump float;
in vec4 vColor;
out vec4 o;
void main(){ o = vColor; }"""

    const val SPRITE_VS = """#version 300 es
layout(location=0) in vec2 aCorner;
uniform vec2 uViewport;
uniform vec2 uCenter;
uniform vec2 uHalf;
uniform float uAngle;
out vec2 vUv;
void main(){
    float ca = cos(uAngle);
    float sa = sin(uAngle);
    vec2 p = vec2(aCorner.x * uHalf.x * ca - aCorner.y * uHalf.y * sa,
                  aCorner.x * uHalf.x * sa + aCorner.y * uHalf.y * ca);
    p += uCenter;
    gl_Position = vec4(p.x / max(uViewport.x, 1.0) * 2.0 - 1.0,
                       1.0 - p.y / max(uViewport.y, 1.0) * 2.0, 0.0, 1.0);
    // Bitmap загружается верхней строкой в v=0, поэтому верх кадра — это v=0.
    vUv = vec2(aCorner.x * 0.5 + 0.5, aCorner.y * 0.5 + 0.5);
}"""

    const val SPRITE_FS = """#version 300 es
precision mediump float;
in vec2 vUv;
uniform sampler2D uTex;
uniform float uAlpha;
out vec4 o;
void main(){
    vec4 c = texture(uTex, vUv);
    if (c.a * uAlpha <= 0.002) discard;
    o = vec4(c.rgb, c.a * uAlpha);
}"""

    const val FLAME_VS = """#version 300 es
layout(location=0) in vec2 aCorner;
uniform vec2 uViewport;
uniform vec2 uCenter;
uniform vec2 uHalf;
uniform float uAngle;
out vec2 vUv;
void main(){
    float ca = cos(uAngle);
    float sa = sin(uAngle);
    vec2 p = vec2(aCorner.x * uHalf.x * ca - aCorner.y * uHalf.y * sa,
                  aCorner.x * uHalf.x * sa + aCorner.y * uHalf.y * ca);
    p += uCenter;
    gl_Position = vec4(p.x / max(uViewport.x, 1.0) * 2.0 - 1.0,
                       1.0 - p.y / max(uViewport.y, 1.0) * 2.0, 0.0, 1.0);
    vUv = aCorner;
}"""

    const val FLAME_FS = """#version 300 es
precision mediump float;
in vec2 vUv;
uniform float uAlpha;
uniform vec3 uColor;
out vec4 o;
void main(){
    vec2 q = vec2(vUv.x * 1.55, vUv.y * 0.55);
    float a = (1.0 - smoothstep(0.15, 1.0, length(q))) * uAlpha;
    if (a <= 0.002) discard;
    o = vec4(uColor, a);
}"""
}
