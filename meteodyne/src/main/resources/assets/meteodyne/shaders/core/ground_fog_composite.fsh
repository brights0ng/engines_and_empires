#version 150

// Ground fog over the scene (GroundFogShells): the fog's colour at 1 - exp(-optical depth) for PATH (mode 0), or at
// the densest tier met (and the eye's own tier) for MAX_TIER (mode 1). The colour is white lit by the day, warm only
// looking toward a low sun (FogEffects.groundColour).

uniform sampler2D AccumSampler;
uniform mat4 InvViewProj;
uniform int Mode;
uniform float EyeStrength;
uniform vec4 GroundColor;  // rgb, unused
uniform vec4 SunColor;     // rgb, the most glow toward the sun (0-1)
uniform vec3 SunDir;

in vec2 ndc;

out vec4 fragColor;

void main() {
    vec4 acc = texture(AccumSampler, ndc * 0.5 + 0.5);
    float a = Mode == 1 ? max(acc.a, EyeStrength) : 1.0 - exp(-max(acc.r, 0.0));
    if (a <= 0.002) {
        discard;
    }
    vec4 p = InvViewProj * vec4(ndc, 0.0, 1.0);
    vec3 dir = normalize(p.xyz / p.w);
    float glow = SunColor.a * pow(max(0.0, dot(dir, SunDir)), 5.0);
    fragColor = vec4(mix(GroundColor.rgb, SunColor.rgb, glow), a);
}
