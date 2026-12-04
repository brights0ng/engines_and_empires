package dev.brights0ng.meteodyne.mixin.client;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import dev.brights0ng.meteodyne.Meteodyne;
import net.minecraft.resources.ResourceLocation;

/**
 * Hands Sodium (0.8) Meteodyne's fog include in place of its own {@code sodium:include/fog.glsl} (fog overhaul,
 * 2026-12-04): the same, plus the exponential fog a negative fog start asks for (see Meteodyne's vanilla
 * {@code fog.glsl}). Sodium reads its shader sources through its own class loader, not the resource manager, so a
 * resource of the same name can't override it reliably. Only applied with Sodium loaded ({@code MeteodyneMixinPlugin}).
 */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.gl.shader.ShaderLoader", remap = false)
public abstract class SodiumShaderLoaderMixin {

    private static final String FOG_INCLUDE = "include/fog.glsl";
    private static final String REPLACEMENT = "/assets/meteodyne/shaders/sodium_fog.glsl";

    @Inject(method = "getShaderSource", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private static void meteodyne$fogInclude(ResourceLocation name, CallbackInfoReturnable<String> cir) {
        if (!"sodium".equals(name.getNamespace()) || !FOG_INCLUDE.equals(name.getPath())) {
            return;
        }
        try (InputStream in = SodiumShaderLoaderMixin.class.getResourceAsStream(REPLACEMENT)) {
            if (in != null) {
                cir.setReturnValue(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
        } catch (IOException e) {
            Meteodyne.LOGGER.warn("Fog: couldn't read Meteodyne's Sodium fog include; Sodium's own is used", e);
        }
    }
}
