package dev.princeraj.springxray.api;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import dev.princeraj.springxray.analysis.ScanListener;
import dev.princeraj.springxray.api.AnalyzeController.AnalyzeRequest;
import dev.princeraj.springxray.error.GlobalExceptionHandler;
import dev.princeraj.springxray.fetch.GitHubUrlParser;
import dev.princeraj.springxray.service.AnalysisService;
import dev.princeraj.springxray.web.Guard;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

/**
 * POST /api/analyze/stream: the same analysis as /api/analyze, sent as Server-Sent Events so the UI can show the
 * scan as it happens. Events, in order:
 * <ul>
 * <li>{@code stage}: {stage, message}, e.g. DOWNLOAD, PARSE, ANALYZE</li>
 * <li>{@code files}: {done, total, files: [{path, classes: [{name, kind}], failed}]}, batched</li>
 * <li>{@code result}: the full AnalyzeResponse, or {@code error}: a ProblemDetail. Then the stream ends.</li>
 * </ul>
 * A bad URL fails before the stream starts, with a normal 400.
 */
@RestController
public class ScanStreamController implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(ScanStreamController.class);
    private static final long TIMEOUT_MS = Duration.ofMinutes(4).toMillis();
    private static final int BATCH = 30;
    private static final long FLUSH_NANOS = Duration.ofMillis(60).toNanos();

    private final AnalysisService analysis;
    private final Guard guard;
    private final GlobalExceptionHandler errors;
    private final ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();

    public ScanStreamController(AnalysisService analysis, Guard guard, GlobalExceptionHandler errors) {
        this.analysis = analysis;
        this.guard = guard;
        this.errors = errors;
    }

    @PostMapping(value = "/api/analyze/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<SseEmitter> stream(@Valid @RequestBody AnalyzeRequest req, HttpServletRequest http) {
        GitHubUrlParser.parse(req.repoUrl());       // a bad URL is a plain 400, not a stream
        String ip = guard.clientIp(http);           // read now: the request object isn't ours after we return
        SseEmitter emitter = new SseEmitter(TIMEOUT_MS);
        Events events = new Events(emitter);
        pool.submit(() -> {
            try {
                AnalyzeResponse res = analysis.analyze(req.repoUrl(), ip, events);
                events.flush();
                events.send("result", res);
                emitter.complete();
            } catch (Exception e) {
                ProblemDetail pd = errors.describe(e);
                events.flush();
                events.send("error", pd);
                emitter.complete();
            }
        });
        return ResponseEntity.ok()
                .header("Cache-Control", "no-cache, no-transform")
                .header("X-Accel-Buffering", "no")     // ask proxies not to buffer the stream
                .body(emitter);
    }

    /** Turns scan callbacks into SSE events, batching file events so a 3,000-file repo stays light. */
    private static final class Events implements ScanListener {
        private final SseEmitter emitter;
        private final List<Map<String, Object>> pending = new ArrayList<>();
        private int done;
        private int total;
        private long lastFlush = System.nanoTime();
        private volatile boolean gone;

        Events(SseEmitter emitter) {
            this.emitter = emitter;
            emitter.onCompletion(() -> gone = true);
            emitter.onTimeout(() -> gone = true);
            emitter.onError(t -> gone = true);
        }

        @Override
        public void stage(Stage stage, String message) {
            flush();
            send("stage", Map.of("stage", stage, "message", message));
        }

        @Override
        public void parsed(String path, List<Found> found, boolean failed, int done, int total) {
            this.done = done;
            this.total = total;
            pending.add(Map.of("path", shortPath(path), "classes", found, "failed", failed));
            if (pending.size() >= BATCH || System.nanoTime() - lastFlush > FLUSH_NANOS || done == total) {
                flush();
            }
        }

        void flush() {
            if (pending.isEmpty()) {
                return;
            }
            send("files", Map.of("done", done, "total", total, "files", List.copyOf(pending)));
            pending.clear();
            lastFlush = System.nanoTime();
        }

        void send(String name, Object data) {
            if (gone) {
                return;      // the browser left; the analysis still finishes and lands in the cache
            }
            try {
                emitter.send(SseEmitter.event().name(name).data(data, MediaType.APPLICATION_JSON));
            } catch (IOException | IllegalStateException e) {
                gone = true;
                log.debug("Scan stream closed by the client: {}", e.getMessage());
            }
        }

        /** src/main/java/com/acme/shop/OrderController.java → com/acme/shop/OrderController.java */
        private static String shortPath(String p) {
            int i = p.indexOf("src/main/java/");
            return i >= 0 ? p.substring(i + "src/main/java/".length()) : p;
        }
    }

    @Override
    public void destroy() {
        pool.shutdownNow();
    }
}
