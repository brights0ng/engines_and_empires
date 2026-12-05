#version 150

// Ground fog's tier faces (GroundFogShells, GroundFogVolume). Vertices are relative to the fog region's corner in x
// and z and in world height in y; RegionOffset moves them relative to the camera. The tier is in the colour's red.

in vec3 Position;
in vec4 Color;

uniform mat4 ModelViewMat;
uniform mat4 ProjMat;
uniform vec3 RegionOffset;

out vec3 viewVector;
flat out int tier;

void main() {
    vec3 pos = Position + RegionOffset;
    gl_Position = ProjMat * ModelViewMat * vec4(pos, 1.0);
    viewVector = pos;
    tier = int(Color.r * 255.0 + 0.5);
}
