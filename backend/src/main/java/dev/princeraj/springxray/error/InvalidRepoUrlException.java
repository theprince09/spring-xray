package dev.princeraj.springxray.error;

public class InvalidRepoUrlException extends RuntimeException {
    public InvalidRepoUrlException(String message) {
        super(message);
    }
}
