package me.roundaround.allay.runs;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The {@link RunConfigSpec} record sits inside the configuration cache
 * via Java serialization (see {@link GenerateRunConfigsTask#getSpecs()}).
 * Round-trip the type through {@link ObjectOutputStream} to lock down
 * the contract that every field is {@link java.io.Serializable}.
 */
class RunConfigSpecTest {

    @Test
    void roundTripsThroughJavaSerialization() throws IOException, ClassNotFoundException {
        Map<String, String> sysprops = new LinkedHashMap<>();
        sysprops.put("java.net.preferIPv6Addresses", "system");
        Map<String, String> env = new LinkedHashMap<>();
        env.put("MOD_CLASSES", "{source_roots}");

        RunConfigSpec spec = new RunConfigSpec(
                "runClient",
                "client",
                "Launches the client.",
                RunConfigSpec.Kind.CLIENT,
                "net.fabricmc.loader.impl.launch.knot.KnotClient",
                new File("/some/path/run"),
                List.of("-Xmx2G", "-Dfabric.development=true"),
                List.of("--enable-native-access=ALL-UNNAMED"),
                sysprops,
                env,
                List.of("--gameDir", "{assets_root}", "--username", "Player"),
                "runtimeClasspath",
                "test-mod.main",
                "test-mod");

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ObjectOutputStream oos = new ObjectOutputStream(baos)) {
            oos.writeObject(spec);
        }
        Object readBack;
        try (ObjectInputStream ois = new ObjectInputStream(new ByteArrayInputStream(baos.toByteArray()))) {
            readBack = ois.readObject();
        }
        assertEquals(spec, readBack);
    }

    @Test
    void recordCanonicalCopyDeepCopiesCollections() {
        // The compact constructor calls List.copyOf / Map.copyOf so the
        // spec is immune to caller-side mutations after construction.
        java.util.List<String> mutable = new java.util.ArrayList<>();
        mutable.add("first");

        RunConfigSpec spec = new RunConfigSpec(
                "runClient", "client", "desc",
                RunConfigSpec.Kind.CLIENT, "Main", new File("run"),
                mutable, List.of(), Map.of(), Map.of(), List.of(),
                "runtimeClasspath", "module", "project");

        mutable.add("second");
        assertEquals(1, spec.jvmArgs().size(), "spec snapshot is immune to caller mutation");
        assertEquals("first", spec.jvmArgs().get(0));
    }
}
