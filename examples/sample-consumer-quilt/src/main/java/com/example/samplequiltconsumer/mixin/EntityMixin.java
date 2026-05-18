package com.example.samplequiltconsumer.mixin;

import com.example.samplequiltconsumer.Mountable;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Demo of the {@code @Mixin} + {@code implements InjectedInterface}
 * pattern (SPEC §5.13). The {@code updateInterfaceInjections} task
 * resolves {@code com.example.samplequiltconsumer.Mountable} as
 * injected into the targeted game class because both sides of the
 * contract appear together: this mixin targets a class AND implements
 * an {@code @InjectedInterface}-annotated interface.
 *
 * <p>Placeholder target — replace
 * {@code com.example.samplequiltconsumer.placeholder.GameEntity} with
 * an actual game class FQN (e.g.
 * {@code net.minecraft.world.entity.Entity}) once you're targeting
 * real Minecraft surfaces.
 */
@Mixin(com.example.samplequiltconsumer.placeholder.GameEntity.class)
public abstract class EntityMixin implements Mountable {

    private boolean mounted = false;

    @Override
    public void mount() {
        this.mounted = true;
    }

    @Override
    public boolean isMounted() {
        return this.mounted;
    }
}
