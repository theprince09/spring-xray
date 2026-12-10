package dev.princeraj.springxray.ai;

import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import dev.princeraj.springxray.analysis.Smell;
import dev.princeraj.springxray.error.AiUnavailableException;
import dev.princeraj.springxray.web.Guard;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

@RestController
@RequestMapping("/api")
public class ExplainController {

    private final ExplainService explain;
    private final Guard guard;

    public ExplainController(ExplainService explain, Guard guard) {
        this.explain = explain;
        this.guard = guard;
    }

    /** Sizes are capped so nobody can use this as a free general-purpose LLM proxy. */
    public record ExplainRequest(
            @NotNull Smell.Rule rule,
            @NotBlank @Size(max = 120) String title,
            @NotBlank @Size(max = 1200) String detail,
            @NotBlank @Size(max = 200) String className,
            @NotBlank @Size(max = 4000) String snippet) {
    }

    @PostMapping("/explain")
    public ExplainService.Explanation explain(@Valid @RequestBody ExplainRequest req, HttpServletRequest http) {
        if (!explain.enabled()) {
            throw new AiUnavailableException("AI explanations aren't switched on for this server.", false);
        }
        guard.checkExplainQuota(http);
        return explain.explain(req.rule(), req.title(), req.detail(), req.className(), req.snippet());
    }

    /** Lets the frontend hide the button instead of showing an error. */
    @GetMapping("/features")
    public Map<String, Boolean> features() {
        return Map.of("aiExplain", explain.enabled());
    }
}
