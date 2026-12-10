package dev.princeraj.springxray.error;

/** Every analysis slot stayed taken for the whole wait. */
public class ServerBusyException extends RuntimeException {
    public ServerBusyException() {
        super("The server is busy analyzing other repos. Try again in a few seconds.");
    }
}
