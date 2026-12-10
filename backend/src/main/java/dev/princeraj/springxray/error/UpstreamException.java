package dev.princeraj.springxray.error;

/** GitHub was unreachable, slow, or returned something unexpected. */
public class UpstreamException extends RuntimeException {
    public UpstreamException(String message) {
        super(message);
    }
}
