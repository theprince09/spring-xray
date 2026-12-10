package dev.princeraj.springxray.error;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Every error leaves as RFC 9457 ProblemDetail JSON with a human-readable "detail". */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(InvalidRepoUrlException.class)
    ProblemDetail invalidUrl(InvalidRepoUrlException e) {
        return problem(HttpStatus.BAD_REQUEST, "Invalid repo URL", e.getMessage(), "INVALID_URL");
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ProblemDetail invalidBody(MethodArgumentNotValidException e) {
        return problem(HttpStatus.BAD_REQUEST, "Invalid request", "Paste a GitHub repo URL, like github.com/owner/repo", "INVALID_URL");
    }

    @ExceptionHandler(org.springframework.http.converter.HttpMessageNotReadableException.class)
    ProblemDetail unreadable(Exception e) {
        return problem(HttpStatus.BAD_REQUEST, "Invalid request", "The request body isn't valid JSON.", "BAD_REQUEST");
    }

    @ExceptionHandler(RepoNotFoundException.class)
    ProblemDetail notFound(RepoNotFoundException e) {
        return problem(HttpStatus.NOT_FOUND, "Repo not found", e.getMessage(), "REPO_NOT_FOUND");
    }

    @ExceptionHandler(RepoTooLargeException.class)
    ProblemDetail tooLarge(RepoTooLargeException e) {
        return problem(HttpStatus.PAYLOAD_TOO_LARGE, "Repo too large", e.getMessage(), "REPO_TOO_LARGE");
    }

    @ExceptionHandler(NotJavaException.class)
    ProblemDetail notJava(NotJavaException e) {
        return problem(HttpStatus.UNPROCESSABLE_ENTITY, "Not a Java project", e.getMessage(), "NOT_JAVA");
    }

    @ExceptionHandler(UpstreamException.class)
    ProblemDetail upstream(UpstreamException e) {
        log.warn("GitHub problem: {}", e.getMessage());
        return problem(HttpStatus.BAD_GATEWAY, "GitHub unavailable",
                "Couldn't fetch the repo from GitHub right now. Try again in a minute.", "GITHUB_UNAVAILABLE");
    }

    @ExceptionHandler(RateLimitedException.class)
    ResponseEntity<ProblemDetail> rateLimited(RateLimitedException e) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, String.valueOf(e.retryAfter().toSeconds()))
                .body(problem(HttpStatus.TOO_MANY_REQUESTS, "Slow down", e.getMessage(), "RATE_LIMITED"));
    }

    @ExceptionHandler(ServerBusyException.class)
    ResponseEntity<ProblemDetail> busy(ServerBusyException e) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header(HttpHeaders.RETRY_AFTER, "10")
                .body(problem(HttpStatus.SERVICE_UNAVAILABLE, "Server busy", e.getMessage(), "SERVER_BUSY"));
    }

    @ExceptionHandler(AiUnavailableException.class)
    ProblemDetail aiUnavailable(AiUnavailableException e) {
        ProblemDetail pd = problem(HttpStatus.SERVICE_UNAVAILABLE, "AI unavailable", e.getMessage(), "AI_UNAVAILABLE");
        pd.setProperty("configured", e.configured());
        return pd;
    }

    /** Last resort: log the real error, show a calm one. Never leak stack traces or internals. */
    @ExceptionHandler(Exception.class)
    ProblemDetail unexpected(Exception e) throws Exception {
        if (e instanceof org.springframework.web.ErrorResponse) {
            throw e; // let Spring render its own 404/405/415 responses
        }
        log.error("Unexpected error", e);
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, "Something went wrong",
                "The analysis failed unexpectedly. Try again, and if it keeps happening, open an issue with the repo link.", "INTERNAL");
    }

    /**
     * The same ProblemDetail the handlers above produce, for errors that happen after a response has started
     * (the live scan stream sends them as an "error" event instead of an HTTP status).
     */
    public ProblemDetail describe(Throwable t) {
        Throwable e = t instanceof java.util.concurrent.CompletionException && t.getCause() != null ? t.getCause() : t;
        if (e instanceof InvalidRepoUrlException x) {
            return invalidUrl(x);
        }
        if (e instanceof RepoNotFoundException x) {
            return notFound(x);
        }
        if (e instanceof RepoTooLargeException x) {
            return tooLarge(x);
        }
        if (e instanceof NotJavaException x) {
            return notJava(x);
        }
        if (e instanceof UpstreamException x) {
            return upstream(x);
        }
        if (e instanceof RateLimitedException x) {
            ProblemDetail pd = rateLimited(x).getBody();
            pd.setProperty("retryAfter", x.retryAfter().toSeconds());
            return pd;
        }
        if (e instanceof ServerBusyException x) {
            return busy(x).getBody();
        }
        log.error("Unexpected error during a streamed analysis", e);
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, "Something went wrong",
                "The analysis failed unexpectedly. Try again, and if it keeps happening, open an issue with the repo link.", "INTERNAL");
    }

    /** {@code code} is stable for the frontend to pick the right next step; the texts can change freely. */
    private static ProblemDetail problem(HttpStatus status, String title, String detail, String code) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(status, detail);
        pd.setTitle(title);
        pd.setProperty("code", code);
        return pd;
    }
}
