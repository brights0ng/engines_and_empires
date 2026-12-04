#version 150

// A full-screen quad at the far plane (SkyFogRenderer): Position is in clip space; drawn with depth test LEQUAL, it
// covers only what nothing nearer has written depth over, i.e. the sky.

in vec3 Position;

out vec2 ndc;

void main() {
    gl_Position = vec4(Position.xy, 1.0, 1.0);
    ndc = Position.xy;
}
