package dev.princeraj.springxray.fetch;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import dev.princeraj.springxray.config.XrayProperties;
import dev.princeraj.springxray.error.RepoNotFoundException;
import dev.princeraj.springxray.error.RepoTooLargeException;
import dev.princeraj.springxray.error.UpstreamException;

/** Talks to GitHub with the JDK's own HttpClient: no extra dependency needed. */
@Component
public class HttpGitHubClient implements GitHubClient {

    private static final Logger log = LoggerFactory.getLogger(HttpGitHubClient.class);
    private static final Pattern DEFAULT_BRANCH = Pattern.compile("\"default_branch\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern PRIVATE = Pattern.compile("\"private\"\\s*:\\s*true");
    private static final Pattern SHA = Pattern.compile("[0-9a-f]{40}");

    private final XrayProperties.Github cfg;
    private final long maxZipBytes;
    private final HttpClient http;

    public HttpGitHubClient(XrayProperties props) {
        this.cfg = props.github();
        this.maxZipBytes = props.limits().maxZipBytes();
        this.http = HttpClient.newBuilder()
                .connectTimeout(cfg.connectTimeout())
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    @Override
    public String defaultBranch(RepoRef repo) {
        URI uri = URI.create(cfg.apiBase() + "/repos/" + enc(repo.owner()) + "/" + enc(repo.name()));
        HttpRequest req = base(uri).header("Accept", "application/vnd.github+json").GET().build();

        HttpResponse<String> res = send(req, HttpResponse.BodyHandlers.ofString());
        switch (res.statusCode()) {
            case 200 -> {
                if (PRIVATE.matcher(res.body()).find()) {
                    throw new RepoNotFoundException(repo.fullName());
                }
                Matcher m = DEFAULT_BRANCH.matcher(res.body());
                if (m.find()) {
                    return m.group(1);
                }
                throw new UpstreamException("GitHub didn't tell us the default branch");
            }
            case 404 -> throw new RepoNotFoundException(repo.fullName());
            case 403, 429 -> {
                // Unauthenticated limit is 60 req/hr per IP. Fall back to guessing instead of failing.
                log.warn("GitHub API rate-limited for {}, will guess the branch", repo.fullName());
                return null;
            }
            default -> throw new UpstreamException("GitHub API returned " + res.statusCode());
        }
    }

    @Override
    public String latestCommitSha(RepoRef repo, String branch) {
        URI uri = URI.create(cfg.apiBase() + "/repos/" + enc(repo.owner()) + "/" + enc(repo.name())
                + "/commits/" + encBranch(branch));
        // This media type makes GitHub answer with just the 40-character SHA.
        HttpRequest req = base(uri).header("Accept", "application/vnd.github.sha").GET().build();
        HttpResponse<String> res = send(req, HttpResponse.BodyHandlers.ofString());
        return switch (res.statusCode()) {
            case 200 -> {
                String sha = res.body().trim();
                yield SHA.matcher(sha).matches() ? sha : null;
            }
            case 404, 422 -> throw new RepoNotFoundException(repo.fullName() + " (branch " + branch + ")");
            case 403, 429 -> null;
            default -> throw new UpstreamException("GitHub API returned " + res.statusCode());
        };
    }

    @Override
    public byte[] downloadZip(RepoRef repo, String ref) {
        String path = SHA.matcher(ref).matches() ? ref : "refs/heads/" + encBranch(ref);
        URI uri = URI.create(cfg.codeloadBase() + "/" + enc(repo.owner()) + "/" + enc(repo.name()) + "/zip/" + path);
        String branch = ref;
        HttpRequest req = base(uri).timeout(cfg.downloadTimeout()).GET().build();

        HttpResponse<InputStream> res = send(req, HttpResponse.BodyHandlers.ofInputStream());
        try (InputStream in = res.body()) {
            if (res.statusCode() == 404) {
                throw new RepoNotFoundException(repo.fullName() + " (branch " + branch + ")");
            }
            if (res.statusCode() != 200) {
                throw new UpstreamException("GitHub download returned " + res.statusCode());
            }
            long declared = res.headers().firstValueAsLong("Content-Length").orElse(-1);
            if (declared > maxZipBytes) {
                throw RepoTooLargeException.zip(maxZipBytes);
            }
            return readCapped(in);
        } catch (IOException e) {
            throw new UpstreamException("Download from GitHub failed: " + e.getMessage());
        }
    }

    /** Reads at most maxZipBytes; a repo that lies about its size still can't fill our memory. */
    private byte[] readCapped(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(1 << 20);
        byte[] buf = new byte[64 * 1024];
        long total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            total += n;
            if (total > maxZipBytes) {
                throw RepoTooLargeException.zip(maxZipBytes);
            }
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private HttpRequest.Builder base(URI uri) {
        HttpRequest.Builder b = HttpRequest.newBuilder(uri)
                .timeout(cfg.connectTimeout())
                .header("User-Agent", "spring-xray")
                .header("X-GitHub-Api-Version", "2022-11-28");
        if (cfg.hasToken()) {
            b.header("Authorization", "Bearer " + cfg.token());
        }
        return b;
    }

    private <T> HttpResponse<T> send(HttpRequest req, HttpResponse.BodyHandler<T> handler) {
        try {
            return http.send(req, handler);
        } catch (IOException e) {
            throw new UpstreamException("Couldn't reach GitHub: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new UpstreamException("Request to GitHub was interrupted");
        }
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    /** Branch names may contain '/', which must stay a path separator. */
    private static String encBranch(String branch) {
        String[] parts = branch.split("/");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) {
                sb.append('/');
            }
            sb.append(enc(parts[i]));
        }
        return sb.toString();
    }
}
