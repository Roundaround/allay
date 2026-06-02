package com.example.sampleconsumer.datagen;

import java.util.concurrent.CompletableFuture;
import me.roundaround.allay.api.DataGen;
import me.roundaround.trove.datagen.AllayDataGenerator;
import me.roundaround.trove.datagen.ModOutput;
import me.roundaround.trove.datagen.Pack;
import me.roundaround.trove.datagen.provider.AllayLanguageProvider;
import net.minecraft.core.HolderLookup;

/**
 * Demo {@code @DataGen} provider (Allay's loader-neutral data-generation
 * feature). Allay's build-time bytecode scan records this class in
 * {@code ScanResult#datagenProviders}; the {@code runData} task then forks a
 * JVM that bootstraps the vanilla game (NO loader) and hands each discovered
 * provider to trove-datagen's {@code DatagenLauncher}, which constructs it by
 * its public no-arg constructor and calls
 * {@link #onInitializeDataGenerator(Pack)}.
 *
 * <p>This implementation registers a single {@link AllayLanguageProvider}
 * subclass that emits a couple of translation keys into
 * {@code assets/sampleconsumer/lang/en_us.json}. The language pipeline needs
 * no registered items/blocks, so it exercises the full datagen surface
 * loader-free against an unmodified vanilla registry set.
 */
@DataGen
public final class SampleDataGenerator implements AllayDataGenerator {

    @Override
    public void onInitializeDataGenerator(Pack pack) {
        pack.addProvider((ModOutput output, CompletableFuture<HolderLookup.Provider> registries) ->
                new SampleLanguageProvider(output, registries));
    }

    /**
     * Loader-neutral English (US) language provider. Overrides
     * {@link #generateTranslations} to add the demo keys via the builder; the
     * base class collects them into a sorted map and writes the JSON.
     */
    private static final class SampleLanguageProvider extends AllayLanguageProvider {

        private SampleLanguageProvider(
                ModOutput output, CompletableFuture<HolderLookup.Provider> registries) {
            super(output, "en_us", registries);
        }

        @Override
        public void generateTranslations(HolderLookup.Provider registries, TranslationBuilder builder) {
            builder.add("itemGroup.sampleconsumer.main", "Sample");
            builder.add("sampleconsumer.entity.mountable.tooltip", "Right-click to mount.");
        }
    }
}
