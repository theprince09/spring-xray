package dev.princeraj.springxray.api;

import java.util.List;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import dev.princeraj.springxray.cache.AnalysisCache;
import dev.princeraj.springxray.cache.RecentRepo;
import dev.princeraj.springxray.service.AnalysisService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@RestController
@RequestMapping("/api")
public class AnalyzeController {

    private final AnalysisService analysis;
    private final AnalysisCache cache;

    public AnalyzeController(AnalysisService analysis, AnalysisCache cache) {
        this.analysis = analysis;
        this.cache = cache;
    }

    public record AnalyzeRequest(@NotBlank @Size(max = 400) String repoUrl) {
    }

    @PostMapping("/analyze")
    public AnalyzeResponse analyze(@Valid @RequestBody AnalyzeRequest req, HttpServletRequest http) {
        return analysis.analyze(req.repoUrl(), http);
    }

    /** Recently analyzed public repos, for the landing page. */
    @GetMapping("/recent")
    public ResponseEntity<List<RecentRepo>> recent() {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(java.time.Duration.ofSeconds(60)).cachePublic())
                .body(cache.recent());
    }
}
