package dev.princeraj.springxray.error;

public class RepoNotFoundException extends RuntimeException {
    public RepoNotFoundException(String repo) {
        super("There is no public repo at github.com/" + repo + ". It may be private, renamed or misspelled; "
                + "Spring X-Ray can only read public repos.");
    }
}
