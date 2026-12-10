package dev.princeraj.springxray.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import dev.princeraj.springxray.TestZips;
import dev.princeraj.springxray.error.RepoNotFoundException;
import dev.princeraj.springxray.fetch.GitHubClient;

@SpringBootTest
@AutoConfigureMockMvc
@DirtiesContext
class ScanStreamControllerTest {

    private static final String SHA = "1111111111111111111111111111111111111111";

    @Autowired
    MockMvc mvc;

    @MockitoBean
    GitHubClient github;

    private String streamOf(String repo) throws Exception {
        MvcResult r = mvc.perform(post("/api/analyze/stream").contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM).content("{\"repoUrl\":\"" + repo + "\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();
        long until = System.currentTimeMillis() + 15_000;
        String body = "";
        while (System.currentTimeMillis() < until) {
            body = r.getResponse().getContentAsString();
            // Wait for the whole final event, not just its first line: the data line is written separately.
            int last = Math.max(body.lastIndexOf("event:result"), body.lastIndexOf("event:error"));
            if (last >= 0 && body.indexOf("\n\n", last) > 0) {
                break;
            }
            Thread.sleep(50);
        }
        return body;
    }

    @Test
    void streamsStagesFilesAndTheResultThenServesTheCacheFast() throws Exception {
        when(github.defaultBranch(any())).thenReturn("main");
        when(github.latestCommitSha(any(), eq("main"))).thenReturn(SHA);
        when(github.downloadZip(any(), eq(SHA))).thenReturn(TestZips.miniShop());

        String body = streamOf("acme/stream-shop");
        assertThat(body).contains("event:stage").contains("\"stage\":\"DOWNLOAD\"").contains("\"stage\":\"PARSE\"")
                .contains("event:files").contains("\"kind\":\"CONTROLLER\"").contains("event:result")
                .contains("\"health\"");
        assertThat(body.indexOf("\"stage\":\"PARSE\"")).isLessThan(body.indexOf("event:files"));
        assertThat(body.indexOf("event:files")).isLessThan(body.indexOf("event:result"));

        String again = streamOf("acme/stream-shop");
        assertThat(again).contains("\"stage\":\"CACHED\"").doesNotContain("event:files").contains("\"cached\":true");
    }

    @Test
    void failuresArriveAsAnErrorEvent() throws Exception {
        when(github.defaultBranch(any())).thenThrow(new RepoNotFoundException("No public repo at acme/nothing."));

        assertThat(streamOf("acme/nothing")).contains("event:error").contains("\"status\":404").contains("\"code\":\"REPO_NOT_FOUND\"")
                .contains("No public repo at acme/nothing.");
    }

    @Test
    void badUrlIsAPlain400BeforeAnyStream() throws Exception {
        mvc.perform(post("/api/analyze/stream").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"repoUrl\":\"https://gitlab.com/x/y\"}"))
                .andExpect(status().isBadRequest());
    }
}
