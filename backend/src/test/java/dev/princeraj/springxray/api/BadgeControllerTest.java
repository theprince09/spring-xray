package dev.princeraj.springxray.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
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

import dev.princeraj.springxray.TestZips;
import dev.princeraj.springxray.fetch.GitHubClient;

@SpringBootTest
@AutoConfigureMockMvc
@DirtiesContext
class BadgeControllerTest {

    private static final String SHA = "abcdefabcdefabcdefabcdefabcdefabcdefabcd";

    @Autowired
    MockMvc mvc;

    @MockitoBean
    GitHubClient github;

    @Test
    void showsTheGradeOfTheLatestAnalysis() throws Exception {
        when(github.defaultBranch(any())).thenReturn("main");
        when(github.latestCommitSha(any(), eq("main"))).thenReturn(SHA);
        when(github.downloadZip(any(), eq(SHA))).thenReturn(TestZips.miniShop());

        String grade = com.jayway.jsonpath.JsonPath.read(
                mvc.perform(post("/api/analyze").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"repoUrl\":\"acme/badge-shop\"}"))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.health.score").isNumber())
                        .andExpect(jsonPath("$.security.findings").isArray())
                        .andReturn().getResponse().getContentAsString(), "$.health.grade");

        String svg = mvc.perform(get("/api/badge/Acme/badge-shop.svg"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "image/svg+xml;charset=utf-8"))
                .andExpect(header().string("Cache-Control", "max-age=1800, public"))
                .andReturn().getResponse().getContentAsString();
        assertThat(svg).startsWith("<svg").contains("health " + grade + " ");
    }

    @Test
    void unknownOrInvalidReposGetAGreyBadge() throws Exception {
        assertThat(mvc.perform(get("/api/badge/nobody/nothing.svg")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).contains("not analyzed");
        assertThat(mvc.perform(get("/api/badge/bad%20name/x.svg")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).contains("invalid repo");
    }
}
