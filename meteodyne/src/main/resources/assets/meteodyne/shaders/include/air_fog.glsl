// The air's fog along a line of sight (fog overhaul, 2026-12-04; FogModel.transmittance in Java, keep in step).
// Each band is (extinction per block, bottom y, top y, unused); extinction 0 = none. CameraY is the camera's world
// height; FogPath cuts lines toward the sky off (as far as the clouds are drawn). What gets through is
// exp(-sum of extinction x the line's length inside each band).

uniform vec4 FogBandA;
uniform vec4 FogBandB;
uniform float CameraY;
uniform float FogPath;

float meteodyne_band_share(vec4 band, float y0, float dy) {
    if (abs(dy) < 1e-6) {
        return (y0 >= band.y && y0 < band.z) ? 1.0 : 0.0;
    }
    float t0 = (band.y - y0) / dy;
    float t1 = (band.z - y0) / dy;
    float lo = max(0.0, min(t0, t1));
    float hi = min(1.0, max(t0, t1));
    return max(0.0, hi - lo);
}

// What gets through along ray (from the camera, blocks), 0-1.
float meteodyne_air_transmittance(vec3 ray) {
    float len = length(ray);
    if (len <= 0.0 || (FogBandA.x <= 0.0 && FogBandB.x <= 0.0)) {
        return 1.0;
    }
    float k = min(1.0, FogPath / len);
    float dy = ray.y * k;
    float l = len * k;
    float tau = 0.0;
    if (FogBandA.x > 0.0) {
        tau += FogBandA.x * l * meteodyne_band_share(FogBandA, CameraY, dy);
    }
    if (FogBandB.x > 0.0) {
        tau += FogBandB.x * l * meteodyne_band_share(FogBandB, CameraY, dy);
    }
    return exp(-tau);
}
