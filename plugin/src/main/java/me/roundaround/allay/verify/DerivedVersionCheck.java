package me.roundaround.allay.verify;

/**
 * One assertion's outcome in {@code allayVerifyDerivedVersions}.
 *
 * @param name     Stable identifier, used in the report and in failure text.
 * @param status   Whether the check passed, failed, or had nothing to check.
 * @param emitted  What the build actually produced.
 * @param expected What the Minecraft version's own metadata says it should
 *                 have produced. Null for shape assertions with no single
 *                 correct literal.
 * @param detail   Why it failed, or why it was skipped. Null on a pass.
 */
public record DerivedVersionCheck(
        String name,
        Status status,
        String emitted,
        String expected,
        String detail) {

    public enum Status {
        PASS,
        FAIL,
        /** Nothing of Allay's to check — a consumer override supplied the value. */
        SKIP
    }

    public static DerivedVersionCheck pass(String name, String emitted, String expected) {
        return new DerivedVersionCheck(name, Status.PASS, emitted, expected, null);
    }

    public static DerivedVersionCheck fail(String name, String emitted, String expected, String detail) {
        return new DerivedVersionCheck(name, Status.FAIL, emitted, expected, detail);
    }

    public static DerivedVersionCheck skip(String name, String detail) {
        return new DerivedVersionCheck(name, Status.SKIP, null, null, detail);
    }

    public boolean failed() {
        return status == Status.FAIL;
    }
}
