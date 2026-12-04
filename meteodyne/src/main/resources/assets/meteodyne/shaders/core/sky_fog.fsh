#version 150

#moj_import <meteodyne:air_fog.glsl>

// The sky seen through the air's fog (fog overhaul, 2026-12-04, Bright: fogged clouds ended abruptly against a sky
// that had no fog). Each sky pixel turns to the fog colour by what doesn't get through the rain, snow and haze along
// its direction, the same sum the clouds use (air_fog.glsl), so clouds and sky fade together: the horizon fully, the
// sky overhead by the depth of the band above. The sun, moon and stars fade with it.

uniform mat4 InvViewProj;
uniform vec4 FogColor;

in vec2 ndc;

out vec4 fragColor;

void main() {
    vec4 p = InvViewProj * vec4(ndc, 0.0, 1.0);
    vec3 dir = normalize(p.xyz / p.w);
    float t = meteodyne_air_transmittance(dir * FogPath);
    float a = 1.0 - t;
    if (a <= 0.002) {
        discard;
    }
    fragColor = vec4(FogColor.rgb, a);
}
