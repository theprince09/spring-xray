package dev.princeraj.springxray.ai;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest
@AutoConfigureMockMvc
class ExplainControllerTest {

    private static final String BODY = """
            {"rule":"FIELD_INJECTION","title":"Field injection","detail":"OrderService gets 2 dependencies",
             "className":"OrderService","snippet":"@Autowired private OrderRepository orders;"}
            """;

    @Autowired
    MockMvc mvc;

    @MockitoBean
    AiClient ai;

    private ResultActions explain(String body) throws Exception {
        return mvc.perform(post("/api/explain").contentType(MediaType.APPLICATION_JSON).content(body));
    }

    @Test
    void explainsAndCachesTheAnswer() throws Exception {
        when(ai.enabled()).thenReturn(true);
        when(ai.generate(anyString(), anyString())).thenReturn("Use constructor injection.\n```java\nclass X {}\n```");

        explain(BODY).andExpect(status().isOk())
                .andExpect(jsonPath("$.text").value(org.hamcrest.Matchers.startsWith("Use constructor injection.")))
                .andExpect(jsonPath("$.cached").value(false));
        explain(BODY).andExpect(status().isOk()).andExpect(jsonPath("$.cached").value(true));
        verify(ai, times(1)).generate(anyString(), anyString());
    }

    @Test
    void saysSoWhenAiIsNotConfigured() throws Exception {
        when(ai.enabled()).thenReturn(false);
        explain(BODY).andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.configured").value(false));
        mvc.perform(get("/api/features")).andExpect(jsonPath("$.aiExplain").value(false));
    }

    @Test
    void rejectsOversizedOrUnknownInput() throws Exception {
        when(ai.enabled()).thenReturn(true);
        String huge = BODY.replace("@Autowired private OrderRepository orders;", "x".repeat(5000));
        explain(huge).andExpect(status().isBadRequest());
        explain(BODY.replace("FIELD_INJECTION", "WRITE_ME_A_POEM")).andExpect(status().isBadRequest());
    }
}
