package dev.princeraj.springxray.fetch;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import dev.princeraj.springxray.error.RepoNotFoundException;

/** URL in, in-memory snapshot of the repo's Java sources out, in two steps so the cache can sit between them. */
@Service
public class RepoFetchService {

    private static final Logger log = LoggerFactory.getLogger(RepoFetchService.class);

    /**
     * Where the repo stands right now. {@code sha} is null when GitHub rate-limited the lookup;
     * then {@code ref.branch()} may also be null and the download guesses main/master.
     */
    public record Resolved(RepoRef ref, String sha) {

        public boolean cacheable() {
            return sha != null;
        }
    }

    private final GitHubClient github;
    private final ZipJavaExtractor extractor;

    public RepoFetchService(GitHubClient github, ZipJavaExtractor extractor) {
        this.github = github;
        this.extractor = extractor;
    }

    /** Cheap: one or two small API calls, no download. */
    public Resolved resolve(String repoUrl) {
        RepoRef ref = GitHubUrlParser.parse(repoUrl);
        String branch = ref.branch() != null ? ref.branch() : github.defaultBranch(ref);
        if (branch == null) {
            return new Resolved(ref, null); // rate-limited: no branch, no SHA
        }
        RepoRef withBranch = ref.withBranch(branch);
        return new Resolved(withBranch, github.latestCommitSha(withBranch, branch));
    }

    /** Expensive: downloads and unpacks the repo. */
    public RepoSnapshot download(Resolved r) {
        if (r.ref().branch() != null) {
            return download(r.ref(), r.sha() != null ? r.sha() : r.ref().branch());
        }
        for (String guess : List.of("main", "master")) {
            try {
                return download(r.ref().withBranch(guess), guess);
            } catch (RepoNotFoundException e) {
                log.debug("No branch {} on {}", guess, r.ref().fullName());
            }
        }
        throw new RepoNotFoundException(r.ref().fullName());
    }

    /** Both steps at once, for callers that don't cache. */
    public RepoSnapshot fetch(String repoUrl) {
        return download(resolve(repoUrl));
    }

    private RepoSnapshot download(RepoRef ref, String zipRef) {
        byte[] zip = github.downloadZip(ref, zipRef);
        log.info("Downloaded {}@{} ({} KB)", ref.fullName(), zipRef, zip.length / 1024);
        return extractor.extract(ref, zip);
    }
}
