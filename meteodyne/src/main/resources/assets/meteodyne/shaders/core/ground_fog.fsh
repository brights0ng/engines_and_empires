#version 150

// Ground fog over everything already drawn (fog pass 2, Bright 2026-12-04: a gradient, not on or off; only ground
// fog takes its white colour). Each pixel's distance comes from the depth buffer; what the fog stops along the line
// to it is exp(-extinction x the line's length inside the fog layer), so terrain fades gradually with distance, a
// valley's fog shows from the hill above, and the layer's top is soft. The sky counts out to FogPath. Its colour is
// white lit by the day, warm only looking toward a low sun.

uniform sampler2D DepthSampler;
uniform mat4 InvViewProj;
uniform vec4 GroundBand;   // extinction per block, bottom y, top y, unused
uniform float CameraY;
uniform float FogPath;
uniform vec4 GroundColor;  // rgb, unused
uniform vec4 SunColor;     // rgb, the most glow toward the sun (0-1)
uniform vec3 SunDir;

in vec2 ndc;

out vec4 fragColor;

void main() {
    float depth = texture(DepthSampler, ndc * 0.5 + 0.5).r;
    vec4 p = InvViewProj * vec4(ndc, depth * 2.0 - 1.0, 1.0);
    vec3 ray = p.xyz / p.w;
    float len = length(ray);
    if (len <= 0.0) {
        discard;
    }
    vec3 dir = ray / len;
    if (depth >= 1.0 || len > FogPath) {
        len = FogPath;
    }
    float dy = dir.y * len;
    float share;
    if (abs(dy) < 1e-4) {
        share = (CameraY >= GroundBand.y && CameraY < GroundBand.z) ? 1.0 : 0.0;
    } else {
        float t0 = (GroundBand.y - CameraY) / dy;
        float t1 = (GroundBand.z - CameraY) / dy;
        share = max(0.0, min(1.0, max(t0, t1)) - max(0.0, min(t0, t1)));
    }
    float a = 1.0 - exp(-GroundBand.x * len * share);
    if (a <= 0.002) {
        discard;
    }
    float glow = SunColor.a * pow(max(0.0, dot(dir, SunDir)), 5.0);
    fragColor = vec4(mix(GroundColor.rgb, SunColor.rgb, glow), a);
}
