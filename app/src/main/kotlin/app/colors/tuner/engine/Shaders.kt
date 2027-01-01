package app.colors.tuner.engine

/**
 * GLSL ES 2.0 on purpose: it runs on everything from Mali-400 up. All texture coordinates are
 * varyings computed in the vertex shader, which avoids slow dependent reads on old GPUs, and each
 * effect is compiled in only when it is used.
 */
internal object Shaders {
    const val VERTEX = """
attribute vec2 aPos;
uniform mat4 uTex;
uniform vec2 uTexel;
varying vec2 vC;
varying vec2 vScreen;
#ifdef SHARPEN
varying vec2 vL;
varying vec2 vR;
varying vec2 vU;
varying vec2 vD;
#endif
void main() {
    gl_Position = vec4(aPos, 0.0, 1.0);
    vec2 p = aPos * 0.5 + 0.5;
    vScreen = p;
    vC = (uTex * vec4(p, 0.0, 1.0)).xy;
#ifdef SHARPEN
    vL = (uTex * vec4(p - vec2(uTexel.x, 0.0), 0.0, 1.0)).xy;
    vR = (uTex * vec4(p + vec2(uTexel.x, 0.0), 0.0, 1.0)).xy;
    vU = (uTex * vec4(p + vec2(0.0, uTexel.y), 0.0, 1.0)).xy;
    vD = (uTex * vec4(p - vec2(0.0, uTexel.y), 0.0, 1.0)).xy;
#endif
}
"""

    const val MAIN = """
#extension GL_OES_EGL_image_external : require
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
uniform samplerExternalOES uSrc;
uniform mat3 uColor;
uniform float uOffset;
varying vec2 vC;
varying vec2 vScreen;
#ifdef SHARPEN
uniform float uSharpen;
varying vec2 vL;
varying vec2 vR;
varying vec2 vU;
varying vec2 vD;
#endif
#ifdef HDR
uniform sampler2D uBase;
uniform float uHdr;
#endif
#ifdef EXTENDED
uniform float uPeak;
#endif
const vec3 W = vec3(0.2126, 0.7152, 0.0722);
void main() {
    vec3 src = texture2D(uSrc, vC).rgb;
    vec3 c = src;
#ifdef SHARPEN
    float around = dot(texture2D(uSrc, vL).rgb + texture2D(uSrc, vR).rgb
                     + texture2D(uSrc, vU).rgb + texture2D(uSrc, vD).rgb, W) * 0.25;
    c += clamp(uSharpen * (dot(c, W) - around), -0.15, 0.15);
#endif
#ifdef HDR
    float b = texture2D(uBase, vScreen).r;
    float inv = 1.0 - b;
    float gain = 1.0 + uHdr * (0.6 * inv * inv * b / (b + 0.08) - 0.15 * b * b);
    float luma = dot(c, W);
    float detail = uHdr * 0.45 * (luma - b);
    c = c * gain + detail;
    float y = luma * gain + detail;
    float chroma = max(c.r, max(c.g, c.b)) - min(c.r, min(c.g, c.b));
    c = y + (c - y) * (1.0 + uHdr * 0.35 * (1.0 - min(chroma, 1.0)));
#endif
    c = clamp(uColor * c + uOffset, 0.0, 1.0);
#ifdef EXTENDED
    c *= 1.0 + (uPeak - 1.0) * smoothstep(0.6, 1.0, max(c.r, max(c.g, c.b)));
#endif
    // Pure black in: leave a transparent hole. DRM-protected layers are captured as solid black,
    // so the real picture underneath stays visible.
    float a = step(0.002, max(src.r, max(src.g, src.b)));
#ifdef CORRECT
    // The most transparent layer that turns src into c when blended over it, see filter.cpp.
    vec3 up = step(src, c);
    vec3 q = (mix(c, 1.0 - c, up) + 0.001) / (mix(src, 1.0 - src, up) + 0.001);
    float o = floor((1.0 - min(1.0, min(q.r, min(q.g, q.b)))) * 255.0 + 0.5) / 255.0;
    c = clamp(c - (1.0 - o) * src, 0.0, o);
    gl_FragColor = vec4(c, o) * a;
#else
    gl_FragColor = vec4(c * a, a);
#endif
}
"""

    /** Luma downsample to 1/8 size; the bilinear taps cover most of each 8x8 block. */
    const val DOWNSAMPLE = """
#extension GL_OES_EGL_image_external : require
precision mediump float;
uniform samplerExternalOES uSrc;
varying vec2 vL;
varying vec2 vR;
varying vec2 vU;
varying vec2 vD;
void main() {
    vec3 c = texture2D(uSrc, vL).rgb + texture2D(uSrc, vR).rgb + texture2D(uSrc, vU).rgb + texture2D(uSrc, vD).rgb;
    gl_FragColor = vec4(vec3(dot(c, vec3(0.2126, 0.7152, 0.0722)) * 0.25), 1.0);
}
"""

    /** Second halving plus a wide tent blur, again only four fetches per (tiny) pixel. */
    const val BLUR = """
precision mediump float;
uniform sampler2D uSrc;
varying vec2 vL;
varying vec2 vR;
varying vec2 vU;
varying vec2 vD;
void main() {
    gl_FragColor = (texture2D(uSrc, vL) + texture2D(uSrc, vR) + texture2D(uSrc, vU) + texture2D(uSrc, vD)) * 0.25;
}
"""

    const val PROBE = """
#extension GL_OES_EGL_image_external : require
precision mediump float;
uniform samplerExternalOES uSrc;
uniform vec2 uAt;
uniform mat4 uTexF;
void main() { gl_FragColor = vec4(texture2D(uSrc, (uTexF * vec4(uAt, 0.0, 1.0)).xy).rgb, 1.0); }
"""
}
