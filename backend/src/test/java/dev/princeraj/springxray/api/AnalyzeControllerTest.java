package dev.princeraj.springxray.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import dev.princeraj.springxray.TestZips;
import dev.princeraj.springxray.error.RepoNotFoundException;
import dev.princeraj.springxray.error.UpstreamException;
import dev.princeraj.springxray.fetch.GitHubClient;

@SpringBootTest
@AutoConfigureMockMvc
class AnalyzeControllerTest {

    @Autowired
    MockMvc mvc;

    @MockitoBean
    GitHubClient github;

    private org.springframework.test.web.servlet.ResultActions analyze(String json) throws Exception {
        return mvc.perform(post("/api/analyze").contentType(MediaType.APPLICATION_JSON).content(json));
    }

    @Test
    void analyzesARepo() throws Exception {
        when(github.defaultBranch(any())).thenReturn("main");
        when(github.downloadZip(any(), eq("main"))).thenReturn(TestZips.miniShop());

        analyze("{\"repoUrl\":\"https://github.com/acme/mini-shop\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.repo.owner").value("acme"))
                .andExpect(jsonPath("$.repo.branch").value("main"))
                .andExpect(jsonPath("$.repo.buildTool").value("maven"))
                .andExpect(jsonPath("$.repo.springBoot").value(true))
                .andExpect(jsonPath("$.stats.javaFiles").value(4))
                .andExpect(jsonPath("$.stats.mainFiles").value(3))
                .andExpect(jsonPath("$.stats.testFiles").value(1))
                .andExpect(jsonPath("$.stats.packages").value(2))
                .andExpect(jsonPath("$.graph.nodes.length()").value(3))
                .andExpect(jsonPath("$.graph.nodes[?(@.name=='OrderController')].kind").value("CONTROLLER"))
                .andExpect(jsonPath("$.graph.nodes[?(@.name=='ShopApplication')].kind").value("APPLICATION"))
                .andExpect(jsonPath("$.graph.kindCounts.SERVICE").value(1))
                .andExpect(jsonPath("$.smells").isArray())
                .andExpect(jsonPath("$.cached").value(false));
    }

    @Test
    void badUrlIs400WithReadableMessage() throws Exception {
        analyze("{\"repoUrl\":\"https://gitlab.com/a/b\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("Invalid repo URL"));
    }

    @Test
    void blankBodyIs400() throws Exception {
        analyze("{\"repoUrl\":\"\"}").andExpect(status().isBadRequest());
    }

    @Test
    void missingRepoIs404() throws Exception {
        when(github.defaultBranch(any())).thenThrow(new RepoNotFoundException("acme/nope"));
        analyze("{\"repoUrl\":\"acme/nope\"}")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").exists());
    }

    @Test
    void githubDownIs502() throws Exception {
        when(github.defaultBranch(any())).thenThrow(new UpstreamException("timeout"));
        analyze("{\"repoUrl\":\"acme/shop\"}").andExpect(status().isBadGateway());
    }
}
