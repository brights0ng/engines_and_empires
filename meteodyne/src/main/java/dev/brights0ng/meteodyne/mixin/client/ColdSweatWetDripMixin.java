package dev.brights0ng.meteodyne.mixin.client;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import dev.brights0ng.meteodyne.rain.client.RainColour;
import net.minecraft.client.Minecraft;
import net.minecraft.client.particle.Particle;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.world.level.Level;

/**
 * Cold Sweat's drips off a wet player (vanilla's falling water drip, from its {@code WaterTempModifier}) take the
 * rain's colour instead of vanilla's strong blue (2026-12-05, Bright: only these and rain splashes; cave and dripstone
 * drips stay vanilla). The drip is made here and tinted, rather than through the level, so only Cold Sweat's change.
 * Only applied with Cold Sweat loaded ({@code MeteodyneMixinPlugin}).
 */
@Pseudo
@Mixin(targets = "com.momosoftworks.coldsweat.api.temperature.modifier.WaterTempModifier", remap = false)
public abstract class ColdSweatWetDripMixin {

    @WrapOperation(method = "tick", remap = false, require = 0, at = @At(value = "INVOKE", remap = false,
            target = "Lnet/minecraft/world/level/Level;addParticle(Lnet/minecraft/core/particles/ParticleOptions;DDDDDD)V"))
    private void meteodyne$rainColouredDrip(Level level, ParticleOptions particle, double x, double y, double z,
                                            double dx, double dy, double dz, Operation<Void> original) {
        if (level.isClientSide() && particle == ParticleTypes.FALLING_WATER) {
            Particle drip = Minecraft.getInstance().particleEngine.createParticle(particle, x, y, z, dx, dy, dz);
            if (drip != null) {
                drip.setColor(RainColour.R, RainColour.G, RainColour.B);
            }
            return;
        }
        original.call(level, particle, x, y, z, dx, dy, dz);
    }
}
