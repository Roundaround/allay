package me.roundaround.allay.dsl;

import org.gradle.api.provider.Property;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * User-defined constants that get baked into the generated
 * {@code Constants} class (SPEC §4.2 / §5.7). The always-included keys
 * (GROUP_ID, MOD_ID, etc.) are populated by the constants generator at
 * task time, not stored here.
 *
 * <p>Enable semantics:
 * <ul>
 *   <li>Default: enabled implicitly when at least one user value is added.</li>
 *   <li>{@code setEnabled(true)}: forcibly enabled even with no values.</li>
 *   <li>{@code setEnabled(false)}: forcibly disabled even with values.</li>
 * </ul>
 *
 * <p>Only String and the eight primitive wrapper types (Integer, Long,
 * Float, Double, Boolean, Byte, Short, Character) are accepted.
 * {@link #put(String, Object)} throws on anything else, so a typo at config
 * time fails fast instead of crashing in the code generator.
 *
 * <p>AL-035: the generated class's simple name is controlled by the
 * managed {@link #getClassName() className} Property. The default convention
 * is set by {@code ConstantsConfigurator} at apply time based on whether
 * this extension lives on an umbrella project ({@code "Constants"}) or on
 * a per-loader subproject inside an umbrella ({@code "{LoaderPascalCase}Constants"},
 * e.g. {@code "FabricConstants"}). Single-project consumers (no umbrella
 * parent) keep the {@code "Constants"} default for back-compat. The full
 * generated FQN is always
 * {@code {groupId}.{modId-with-dashes-as-dots}.generated.{className}}.
 */
public abstract class ConstantsExtension {

    private final Map<String, Object> values = new LinkedHashMap<>();
    private Boolean explicitEnabled;

    public void setEnabled(boolean enabled) {
        this.explicitEnabled = enabled;
    }

    public boolean isEnabled() {
        if (explicitEnabled != null) {
            return explicitEnabled;
        }
        return !values.isEmpty();
    }

    /**
     * Simple name of the generated class. Defaults to {@code "Constants"}
     * on a single-project consumer or on an umbrella project; to
     * {@code "{LoaderPascalCase}Constants"} on a per-loader subproject
     * whose parent is an umbrella (so the umbrella's {@code Constants} and
     * the loader's {@code FabricConstants}/{@code NeoForgeConstants}/etc.
     * land in different files). Default conventions are set by
     * {@code ConstantsConfigurator} at apply time.
     */
    public abstract Property<String> getClassName();

    public void put(String key, Object value) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("Constant key must be non-blank");
        }
        requireSupportedType(key, value);
        values.put(key, value);
    }

    public void putAll(Map<String, ?> entries) {
        for (Map.Entry<String, ?> entry : entries.entrySet()) {
            put(entry.getKey(), entry.getValue());
        }
    }

    public void clear() {
        values.clear();
    }

    public Map<String, Object> getValues() {
        // Map.copyOf does not preserve LinkedHashMap iteration order; wrap a
        // defensive LinkedHashMap copy so insertion order is guaranteed.
        return Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }

    private static void requireSupportedType(String key, Object value) {
        if (value instanceof String
                || value instanceof Integer
                || value instanceof Long
                || value instanceof Float
                || value instanceof Double
                || value instanceof Boolean
                || value instanceof Byte
                || value instanceof Short
                || value instanceof Character) {
            return;
        }
        String type = value == null ? "null" : value.getClass().getName();
        throw new IllegalArgumentException(
                "Constant '" + key + "' value type " + type
                        + " is not supported. Use String or one of: int, long, float, double, boolean, byte, short, char.");
    }
}
