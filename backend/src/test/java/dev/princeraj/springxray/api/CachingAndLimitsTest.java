package dev.princeraj.springxray.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import dev.princeraj.springxray.TestZips;
import dev.princeraj.springxray.fetch.GitHubClient;

@SpringBootTest(properties = { "xray.rate.analyses-per-window=2", "xray.rate.trust-forwarded-for=true" })
@AutoConfigureMockMvc
@DirtiesContext
class CachingAndLimitsTest {

    private static final String SHA = "0123456789abcdef0123456789abcdef01234567";

    @Autowired
    MockMvc mvc;

    @MockitoBean
    GitHubClient github;

    private ResultActions analyze(String repo, String ip) throws Exception {
        return mvc.perform(post("/api/analyze").header("X-Forwarded-For", ip + ", 10.0.0.1")
                .contentType(MediaType.APPLICATION_JSON).content("{\"repoUrl\":\"" + repo + "\"}"));
    }

    @Test
    void sameCommitIsServedFromCacheAndDoesNotCountAgainstTheLimit() throws Exception {
        when(github.defaultBranch(any())).thenReturn("main");
        when(github.latestCommitSha(any(), eq("main"))).thenReturn(SHA);
        when(github.downloadZip(any(), eq(SHA))).thenReturn(TestZips.miniShop());

        analyze("acme/cached-shop", "1.1.1.1")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cached").value(false))
                .andExpect(jsonPath("$.repo.commitSha").value(SHA))
                .andExpect(jsonPath("$.repo.blobUrl").value("https://github.com/acme/cached-shop/blob/" + SHA + "/"));

        for (int i = 0; i < 4; i++) {
            analyze("https://github.com/acme/cached-shop", "1.1.1.1")
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.cached").value(true))
                    .andExpect(jsonPath("$.graph.nodes.length()").value(3));
        }
        verify(github, times(1)).downloadZip(any(), anyString());

        mvc.perform(get("/api/recent"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].name").value("cached-shop"))
                .andExpect(jsonPath("$[0].controllers").value(1));
    }

    @Test
    void freshAnalysesAreRateLimitedPerIp() throws Exception {
        when(github.defaultBranch(any())).thenReturn("main");
        when(github.latestCommitSha(any(), anyString())).thenReturn(null); // not cacheable: every call is fresh
        when(github.downloadZip(any(), anyString())).thenReturn(TestZips.miniShop());

        analyze("acme/limited", "2.2.2.2").andExpect(status().isOk());
        analyze("acme/limited", "2.2.2.2").andExpect(status().isOk());
        analyze("acme/limited", "2.2.2.2")
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.title").value("Slow down"));

        // a different client still gets through
        analyze("acme/limited", "3.3.3.3").andExpect(status().isOk());
    }

    @Test
    void malformedJsonIsA400NotA500() throws Exception {
        mvc.perform(post("/api/analyze").contentType(MediaType.APPLICATION_JSON).content("{not json"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void unknownPathIsA404() throws Exception {
        mvc.perform(get("/api/nope")).andExpect(status().isNotFound());
    }
}
