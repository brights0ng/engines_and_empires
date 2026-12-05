#version 150

// Ground fog over the scene (GroundFogShells): its colour at 1 - exp(-optical depth) for PATH (mode 0), or at the
// densest tier met (and the eye's own tier) for MAX_TIER (mode 1). The colour is the clouds' light through the day
// (CloudColours.groundFog), the same in every direction (Bright 2026-12-04: no glow toward the sun).

uniform sampler2D AccumSampler;
uniform int Mode;
uniform float EyeStrength;
uniform vec4 GroundColor;  // rgb, unused

in vec2 ndc;

out vec4 fragColor;

void main() {
    vec4 acc = texture(AccumSampler, ndc * 0.5 + 0.5);
    float a = Mode == 1 ? max(acc.a, EyeStrength) : 1.0 - exp(-max(acc.r, 0.0));
    if (a <= 0.002) {
        discard;
    }
    fragColor = vec4(GroundColor.rgb, a);
}
