package dev.princeraj.springxray.api;

import java.time.Duration;
import java.util.Locale;
import java.util.regex.Pattern;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import dev.princeraj.springxray.cache.AnalysisCache;
import dev.princeraj.springxray.cache.RecentRepo;

/**
 * README badge: GET /api/badge/{owner}/{repo}.svg shows the health grade from the latest analysis.
 * It never starts an analysis or calls GitHub, so it is cheap to serve and can't be used to burn quota.
 */
@RestController
public class BadgeController {

    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_.-]{1,100}");
    private static final String LABEL = "spring x-ray";

    private final AnalysisCache cache;

    public BadgeController(AnalysisCache cache) {
        this.cache = cache;
    }

    @GetMapping("/api/badge/{owner}/{file}")
    public ResponseEntity<String> badge(@PathVariable String owner, @PathVariable String file) {
        String name = file.toLowerCase(Locale.ROOT).endsWith(".svg") ? file.substring(0, file.length() - 4) : file;
        String svg;
        if (!NAME.matcher(owner).matches() || !NAME.matcher(name).matches()) {
            svg = svg(LABEL, "invalid repo", "#6B7785");
        } else {
            svg = cache.latest(owner, name)
                    .filter(r -> r.grade() != null)
                    .map(BadgeController::forRepo)
                    .orElseGet(() -> svg(LABEL, "not analyzed", "#6B7785"));
        }
        return ResponseEntity.ok()
                .header("Content-Type", "image/svg+xml;charset=utf-8")
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'")
                .cacheControl(CacheControl.maxAge(Duration.ofMinutes(30)).cachePublic())
                .body(svg);
    }

    private static String forRepo(RecentRepo r) {
        return svg(LABEL, "health " + r.grade() + " " + r.score() + "/100", color(r.grade()));
    }

    static String color(String grade) {
        return switch (grade) {
            case "A" -> "#1F7A4D";
            case "B" -> "#4E8A2E";
            case "C" -> "#A07A00";
            case "D" -> "#C0611A";
            default -> "#B3261E";
        };
    }

    /** A flat, shields.io-style badge. Widths are estimated from character count (Verdana 11px ≈ 6.8px/char). */
    static String svg(String label, String value, String color) {
        int lw = (int) Math.round(label.length() * 6.6) + 12;
        int vw = (int) Math.round(value.length() * 6.8) + 12;
        int w = lw + vw;
        String l = esc(label);
        String v = esc(value);
        return """
                <svg xmlns="http://www.w3.org/2000/svg" width="%1$d" height="20" role="img" aria-label="%2$s: %3$s">
                <title>%2$s: %3$s</title>
                <clipPath id="r"><rect width="%1$d" height="20" rx="3" fill="#fff"/></clipPath>
                <g clip-path="url(#r)">
                <rect width="%4$d" height="20" fill="#17222D"/>
                <rect x="%4$d" width="%5$d" height="20" fill="%6$s"/>
                </g>
                <g fill="#fff" text-anchor="middle" font-family="Verdana,Geneva,DejaVu Sans,sans-serif" font-size="11">
                <text x="%7$d" y="14">%2$s</text>
                <text x="%8$d" y="14">%3$s</text>
                </g>
                </svg>
                """.formatted(w, l, v, lw, vw, color, lw / 2, lw + vw / 2);
    }

    private static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
