const int FOG_SHAPE_SPHERICAL = 0;
const int FOG_SHAPE_CYLINDRICAL = 1;

// Meteodyne's replacement for Sodium 0.8's include/fog.glsl (SodiumShaderLoaderMixin), the same as Sodium's except
// that a fog start at or below -1000 means exponential fog with extinction (-start - 1000) / 1000 (as Meteodyne's
// override of vanilla's fog.glsl; keep them in step). Water's start of -8 stays linear.

vec4 _linearFog(vec4 fragColor, float fragDistance, vec4 fogColor, float fogStart, float fogEnd) {
#ifdef USE_FOG
    float factor;
    if (fogStart < -999.5) {
        float ext = max((-fogStart - 1000.0) / 1000.0, 0.0);
        float expFog = 1.0 - exp(-ext * max(fragDistance, 0.0));
        float edge = smoothstep(fogEnd * 0.8, fogEnd, fragDistance);
        factor = 1.0 - (1.0 - expFog) * (1.0 - edge);
    } else {
        if (fragDistance <= fogStart) {
            return fragColor;
        }
        factor = fragDistance < fogEnd ? smoothstep(fogStart, fogEnd, fragDistance) : 1.0;
    }
    vec3 blended = mix(fragColor.rgb, fogColor.rgb, factor * fogColor.a);

    return vec4(blended, fragColor.a);
#else
    return fragColor;
#endif
}

float getFragDistance(int fogShape, vec3 position) {
    switch (fogShape) {
        case FOG_SHAPE_SPHERICAL: return length(position);
        case FOG_SHAPE_CYLINDRICAL: return max(length(position.xz), abs(position.y));
        default: return length(position);
    }
}
