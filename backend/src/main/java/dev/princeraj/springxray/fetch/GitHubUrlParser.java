package dev.princeraj.springxray.fetch;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.princeraj.springxray.error.InvalidRepoUrlException;

/**
 * Turns whatever the user pastes into a {@link RepoRef}. Accepted forms:
 * <ul>
 *   <li>https://github.com/owner/repo</li>
 *   <li>github.com/owner/repo.git</li>
 *   <li>https://github.com/owner/repo/tree/some-branch</li>
 *   <li>owner/repo</li>
 * </ul>
 * Anything else (other hosts, SSH urls, path traversal tricks) is rejected.
 */
public final class GitHubUrlParser {

    // GitHub rules: owner = alnum + single hyphens (max 39); repo = alnum, '.', '-', '_' (max 100)
    private static final String OWNER = "([A-Za-z0-9](?:[A-Za-z0-9]|-(?=[A-Za-z0-9])){0,38})";
    private static final String REPO = "([A-Za-z0-9._-]{1,100}?)";
    private static final String BRANCH = "([A-Za-z0-9._/-]{1,200})";

    private static final Pattern FULL_URL = Pattern.compile(
            "^(?:https?://)?(?:www\\.)?github\\.com/" + OWNER + "/" + REPO
                    + "(?:\\.git)?(?:/tree/" + BRANCH + ")?/?$");

    private static final Pattern SHORT = Pattern.compile("^" + OWNER + "/" + REPO + "$");

    private GitHubUrlParser() {
    }

    public static RepoRef parse(String input) {
        if (input == null || input.isBlank()) {
            throw new InvalidRepoUrlException("Paste a GitHub repo URL, like github.com/owner/repo");
        }
        String s = input.trim();
        if (s.length() > 400) {
            throw new InvalidRepoUrlException("That URL is too long");
        }

        Matcher m = FULL_URL.matcher(s);
        if (m.matches()) {
            return build(m.group(1), m.group(2), m.group(3));
        }
        m = SHORT.matcher(s);
        if (m.matches()) {
            return build(m.group(1), m.group(2), null);
        }
        throw new InvalidRepoUrlException("Only public github.com repos are supported, like github.com/owner/repo");
    }

    private static RepoRef build(String owner, String repo, String branch) {
        if (repo.equals(".") || repo.equals("..")) {
            throw new InvalidRepoUrlException("That isn't a valid repo name");
        }
        if (branch != null && (branch.contains("..") || branch.startsWith("/") || branch.endsWith("/"))) {
            throw new InvalidRepoUrlException("That isn't a valid branch name");
        }
        return new RepoRef(owner, repo, branch);
    }
}
