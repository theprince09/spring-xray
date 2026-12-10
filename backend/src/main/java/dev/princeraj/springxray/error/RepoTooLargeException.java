package dev.princeraj.springxray.error;

public class RepoTooLargeException extends RuntimeException {

    private RepoTooLargeException(String message) {
        super(message);
    }

    public static RepoTooLargeException zip(long maxBytes) {
        return new RepoTooLargeException("This repo is bigger than " + (maxBytes / (1024 * 1024))
                + " MB, which is the current limit.");
    }

    public static RepoTooLargeException files(int max) {
        return new RepoTooLargeException("This repo has more than " + max + " Java files, which is the current limit.");
    }

    public static RepoTooLargeException entries(int max) {
        return new RepoTooLargeException("This repo has more than " + max + " files, which is the current limit.");
    }
}
