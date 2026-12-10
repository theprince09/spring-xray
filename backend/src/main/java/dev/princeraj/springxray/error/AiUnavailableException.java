package dev.princeraj.springxray.error;

/** The AI provider isn't configured, is over quota, or didn't answer. */
public class AiUnavailableException extends RuntimeException {

    private final boolean configured;

    public AiUnavailableException(String message, boolean configured) {
        super(message);
        this.configured = configured;
    }

    public boolean configured() {
        return configured;
    }
}
