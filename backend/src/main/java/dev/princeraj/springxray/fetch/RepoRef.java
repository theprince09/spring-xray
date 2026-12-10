package dev.princeraj.springxray.fetch;

/**
 * A public GitHub repository, optionally pinned to a branch.
 *
 * @param branch null when the user did not specify one; we then ask GitHub for the default branch
 */
public record RepoRef(String owner, String name, String branch) {

    public String fullName() {
        return owner + "/" + name;
    }

    public RepoRef withBranch(String b) {
        return new RepoRef(owner, name, b);
    }
}
