package me.roundaround.allay.util.toml;

/**
 * Thrown by {@link TomlParser} when the input cannot be parsed.
 * Message carries 1-based line / column so the consumer can locate
 * the offending construct quickly.
 */
public final class TomlException extends RuntimeException {

    public TomlException(String message, int line, int column) {
        super("TOML parse error at line " + line + " column " + column + ": " + message);
    }

    public TomlException(String message) {
        super(message);
    }
}
