#version 150

// Ground fog's tier faces (Bright 2026-12-04: voxel tiers; plan claude/ground-fog-shells-plan.md), drawn into a float
// image with additive red and MAX alpha.
// Red: the face's signed distance times its tier's extinction step, cut at the scene's depth, + for a face the ray
// leaves the tier through, - for one it enters by. Over a closed tier that sums to the step times the ray's path
// inside the tier before the terrain, so the image holds the optical depth (PATH, mode 0).
// Alpha: the tier's strength if the face is in front of the scene (the ray meets the tier), for MAX_TIER (mode 1).

uniform sampler2D DepthSampler;
uniform mat4 InvViewProj;
uniform vec2 ScreenSize;
uniform vec4 TierStep;
uniform vec4 TierStrength;

in vec3 viewVector;
flat in int tier;

out vec4 fragColor;

float pick(vec4 v, int k) {
    return k == 0 ? v.x : k == 1 ? v.y : k == 2 ? v.z : v.w;
}

void main() {
    float faceDistance = length(viewVector);
    vec2 uv = gl_FragCoord.xy / ScreenSize;
    float depth = texture(DepthSampler, uv).r;
    vec4 p = InvViewProj * vec4(uv * 2.0 - 1.0, depth * 2.0 - 1.0, 1.0);
    float scene = length(p.xyz / p.w);
    float d = min(faceDistance, scene);
    float sgn = gl_FrontFacing ? -1.0 : 1.0;
    float met = faceDistance < scene ? pick(TierStrength, tier) : 0.0;
    fragColor = vec4(sgn * pick(TierStep, tier) * d, 0.0, 0.0, met);
}
