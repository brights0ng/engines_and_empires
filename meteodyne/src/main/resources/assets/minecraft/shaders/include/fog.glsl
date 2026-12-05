#version 150

// Meteodyne's fog (overhaul 2026-12-04, Bright: realistic and gradual instead of vanilla's abrupt band at the edge of
// the render distance). Vanilla's include, with one addition: a fog start at or below -1000 means exponential fog, with
// the extinction (per block) = (-start - 1000) / 1000 (FogModel.encodeStart), fading to full over the last fifth before
// the fog's end so chunk edges never show. Any other start (water's -8, lava, blindness, other mods, Meteodyne's
// in-cloud fog) keeps vanilla's linear ramp exactly. Keep in step with FogModel.terrainFog and Sodium's copy
// (meteodyne:shaders/sodium_fog.glsl).

float meteodyne_fog_amount(float vertexDistance, float fogStart, float fogEnd) {
    if (fogStart < -999.5) {
        float ext = max((-fogStart - 1000.0) / 1000.0, 0.0);
        float expFog = 1.0 - exp(-ext * max(vertexDistance, 0.0));
        float edge = smoothstep(fogEnd * 0.8, fogEnd, vertexDistance);
        return 1.0 - (1.0 - expFog) * (1.0 - edge);
    }
    if (vertexDistance <= fogStart) {
        return 0.0;
    }
    return vertexDistance < fogEnd ? smoothstep(fogStart, fogEnd, vertexDistance) : 1.0;
}

vec4 linear_fog(vec4 inColor, float vertexDistance, float fogStart, float fogEnd, vec4 fogColor) {
    float fogValue = meteodyne_fog_amount(vertexDistance, fogStart, fogEnd);
    if (fogValue <= 0.0) {
        return inColor;
    }
    return vec4(mix(inColor.rgb, fogColor.rgb, fogValue * fogColor.a), inColor.a);
}

float linear_fog_fade(float vertexDistance, float fogStart, float fogEnd) {
    return 1.0 - meteodyne_fog_amount(vertexDistance, fogStart, fogEnd);
}

float fog_distance(vec3 pos, int shape) {
    if (shape == 0) {
        return length(pos);
    } else {
        float distXZ = length(pos.xz);
        float distY = abs(pos.y);
        return max(distXZ, distY);
    }
}
