package dev.princeraj.springxray.fetch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.princeraj.springxray.TestZips;
import dev.princeraj.springxray.config.XrayProperties;
import dev.princeraj.springxray.error.RepoNotFoundException;

class RepoFetchServiceTest {

    /** Fake GitHub: knows a fixed set of branches; defaultBranch null simulates a rate limit. */
    static class FakeGitHub implements GitHubClient {
        final String defaultBranch;
        final Map<String, byte[]> branches;
        final List<String> downloads = new ArrayList<>();
        String lastBranch;

        FakeGitHub(String defaultBranch, Map<String, byte[]> branches) {
            this.defaultBranch = defaultBranch;
            this.branches = branches;
        }

        @Override
        public String defaultBranch(RepoRef repo) {
            return defaultBranch;
        }

        @Override
        public String latestCommitSha(RepoRef repo, String branch) {
            lastBranch = branch;
            if (defaultBranch == null) {
                return null; // rate-limited
            }
            if (!branches.containsKey(branch)) {
                throw new RepoNotFoundException(repo.fullName());
            }
            return "a".repeat(39) + branch.length();
        }

        @Override
        public byte[] downloadZip(RepoRef repo, String ref) {
            String branch = ref.matches("[0-9a-f]{40}") ? lastBranch : ref;
            downloads.add(branch);
            byte[] zip = branches.get(branch);
            if (zip == null) {
                throw new RepoNotFoundException(repo.fullName());
            }
            return zip;
        }
    }

    private static RepoFetchService service(GitHubClient gh) {
        ZipJavaExtractor ex = new ZipJavaExtractor(new XrayProperties(
                new XrayProperties.Github("", "", "", Duration.ofSeconds(1), Duration.ofSeconds(1)),
                new XrayProperties.Limits(10_000_000, 1000, 100_000),
                new XrayProperties.Cors(List.of())));
        return new RepoFetchService(gh, ex);
    }

    @Test
    void usesDefaultBranchFromApi() {
        FakeGitHub gh = new FakeGitHub("develop", Map.of("develop", TestZips.miniShop()));
        RepoSnapshot snap = service(gh).fetch("github.com/acme/mini-shop");
        assertThat(snap.repo().branch()).isEqualTo("develop");
        assertThat(gh.downloads).containsExactly("develop");
    }

    @Test
    void usesBranchFromUrlWithoutAskingApi() {
        FakeGitHub gh = new FakeGitHub("main", Map.of("feature/x", TestZips.miniShop()));
        RepoSnapshot snap = service(gh).fetch("https://github.com/acme/mini-shop/tree/feature/x");
        assertThat(snap.repo().branch()).isEqualTo("feature/x");
    }

    @Test
    void whenRateLimitedGuessesMainThenMaster() {
        FakeGitHub gh = new FakeGitHub(null, Map.of("master", TestZips.miniShop()));
        RepoSnapshot snap = service(gh).fetch("acme/mini-shop");
        assertThat(gh.downloads).containsExactly("main", "master");
        assertThat(snap.repo().branch()).isEqualTo("master");
    }

    @Test
    void resolveGivesACacheableShaWhenTheApiAnswers() {
        FakeGitHub gh = new FakeGitHub("main", Map.of("main", TestZips.miniShop()));
        RepoFetchService.Resolved r = service(gh).resolve("acme/mini-shop");
        assertThat(r.cacheable()).isTrue();
        assertThat(r.sha()).hasSize(40);
        assertThat(gh.downloads).isEmpty(); // resolving never downloads
    }

    @Test
    void resolveIsNotCacheableWhenRateLimited() {
        FakeGitHub gh = new FakeGitHub(null, Map.of("main", TestZips.miniShop()));
        assertThat(service(gh).resolve("acme/mini-shop").cacheable()).isFalse();
    }

    @Test
    void notFoundWhenNoGuessWorks() {
        FakeGitHub gh = new FakeGitHub(null, Map.of());
        assertThatThrownBy(() -> service(gh).fetch("acme/mini-shop")).isInstanceOf(RepoNotFoundException.class);
    }
}
