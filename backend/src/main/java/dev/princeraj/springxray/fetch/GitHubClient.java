package dev.princeraj.springxray.fetch;

/** Everything we need from GitHub. An interface so tests can swap in a fake. */
public interface GitHubClient {

    /** The repo's default branch, e.g. "main", or null when GitHub rate-limits us. */
    String defaultBranch(RepoRef repo);

    /** The commit SHA the branch points at, or null when GitHub rate-limits us. Used as the cache key. */
    String latestCommitSha(RepoRef repo, String branch);

    /** The repo at {@code ref} (a commit SHA or a branch name) as zip bytes, capped at the configured size. */
    byte[] downloadZip(RepoRef repo, String ref);
}
