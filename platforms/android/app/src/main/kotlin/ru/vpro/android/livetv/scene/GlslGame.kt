package ru.vpro.android.livetv.scene

/**
 * Шейдеры трёхмерных камней. Освещение: точечный источник в корабле с
 * квадратичным затуханием в радиусах камня, полусферический ambient неба и
 * грунта, дальнее заполнение и широкий блик. Теневые камни не проваливаются в
 * чёрное, поверхность читается объёмной.
 *
 * Автор: SnowCat.
 */
internal object GlslGame {

    const val ASTEROID_VS = """#version 300 es
layout(location=0) in vec3 aPos;
layout(location=1) in vec3 aNormal;
layout(location=2) in float aShade;
layout(location=3) in vec4 aInst;
uniform vec2 uSize;
uniform vec2 uShip;
uniform float uTilt;
out vec3 vNormal;
out vec3 vPos;
out vec3 vLight;
out float vShade;
void main(){
    float ca = cos(aInst.w);
    float sa = sin(aInst.w);
    vec3 p = vec3(aPos.x * ca + aPos.z * sa, aPos.y, -aPos.x * sa + aPos.z * ca);
    vec3 n = vec3(aNormal.x * ca + aNormal.z * sa, aNormal.y,
                  -aNormal.x * sa + aNormal.z * ca);
    float ct = cos(uTilt);
    float st = sin(uTilt);
    p = vec3(p.x, p.y * ct - p.z * st, p.y * st + p.z * ct);
    n = vec3(n.x, n.y * ct - n.z * st, n.y * st + n.z * ct);
    vec2 screen = aInst.xy + vec2(p.x, -p.y) * aInst.z;
    gl_Position = vec4(screen.x / max(uSize.x, 1.0) * 2.0 - 1.0,
                       1.0 - screen.y / max(uSize.y, 1.0) * 2.0,
                       0.0, 1.0);
    float radius = max(aInst.z, 1.0);
    vLight = vec3((uShip.x - aInst.x) / radius,
                  -(uShip.y - aInst.y) / radius,
                  1.7);
    vPos = p;
    vNormal = n;
    vShade = aShade;
}"""

    const val ASTEROID_FS = """#version 300 es
precision highp float;
in vec3 vNormal;
in vec3 vPos;
in vec3 vLight;
in float vShade;
uniform float uLightPower;
out vec4 o;
void main(){
    vec3 n = normalize(vNormal);
    vec3 toLight = vLight - vPos;
    float dist = length(toLight);
    vec3 l = toLight / max(dist, 0.0001);
    float ndl = max(dot(n, l), 0.0);
    float atten = 1.0 / (1.0 + 0.30 * dist * dist);

    float hemi = n.y * 0.5 + 0.5;
    vec3 ambient = mix(vec3(0.080, 0.075, 0.090), vec3(0.200, 0.250, 0.330), hemi);
    vec3 fillDir = normalize(vec3(-0.45, 0.55, 0.72));
    float fill = max(dot(n, fillDir), 0.0);

    vec3 bump = vec3(
        cos(vPos.x * 9.0) * sin(vPos.y * 13.0) * sin(vPos.z * 17.0),
        sin(vPos.x * 9.0) * cos(vPos.y * 13.0) * sin(vPos.z * 17.0),
        sin(vPos.x * 9.0) * sin(vPos.y * 13.0) * cos(vPos.z * 17.0));
    n = normalize(n + bump * 0.14);
    float mottle = 0.92 + 0.08 * sin(vPos.x * 9.0 + vPos.y * 13.0)
        * sin(vPos.z * 17.0);
    vec3 albedo = vec3(0.300, 0.330, 0.380) * vShade * mottle;
    float dust = 0.15 + 0.10 * sin(vPos.y * 7.0 + vShade * 11.0);
    albedo = mix(albedo, vec3(0.360, 0.300, 0.240), dust);

    vec3 shipColor = vec3(0.850, 0.930, 1.000);
    vec3 color = albedo * (ambient * 2.2
        + vec3(0.300, 0.340, 0.420) * fill * 0.9
        + shipColor * ndl * atten * uLightPower);

    vec3 halfDir = normalize(l + vec3(0.0, 0.0, 1.0));
    float spec = pow(max(dot(n, halfDir), 0.0), 22.0) * atten * uLightPower;
    color += shipColor * spec * 0.30;

    float rim = pow(1.0 - clamp(n.z, 0.0, 1.0), 3.0);
    color += vec3(0.240, 0.340, 0.440) * rim * 0.55;
    o = vec4(color, 1.0);
}"""
}
