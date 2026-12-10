package dev.princeraj.springxray.fetch;

/**
 * A Spring config file (application*.yml / .properties, bootstrap*) or a committed .env file, held in memory.
 * Only read for rule checks; secret values found in it are masked before anything leaves the server.
 */
public record ConfigFile(String path, String content, boolean test) {

    public String fileName() {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    public boolean isEnvFile() {
        return fileName().startsWith(".env");
    }
}
