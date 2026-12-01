package com.baseielts.platform.content.publicprojection;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;

@SpringBootTest(properties = {
        "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration",
        "spring.datasource.url=jdbc:postgresql://localhost/base_ielts_test",
        "spring.datasource.username=fixture",
        "spring.datasource.password=fixture"
})
@AutoConfigureMockMvc
class PublicProjectionDisabledTest {
    @Autowired private MockMvc mvc;
    @Autowired @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping mappings;

    @Test
    void applicationRegistersNoneOfThePublicProjectionRoutesOrSessions() throws Exception {
        var id = PublicProjectionContractTest.ID;
        var paths = List.of("/public/courses", "/public/courses/" + id + "/levels", "/public/levels/" + id + "/lessons",
                "/public/lessons/" + id, "/reading", "/reading/" + id, "/reading/slug/reading", "/exercises",
                "/reading/" + id + "/exercises", "/exercises/" + id, "/exercises/slug/exercise");
        assertThat(mappings.getHandlerMethods().values()).noneMatch(method ->
                method.getBeanType().getPackageName().startsWith("com.baseielts.platform.content.publicprojection"));
        var rejectedByBaseline = mvc.perform(post("/api/v1/m25-absent-control")).andReturn();
        for (String path : paths) {
            mvc.perform(get("/api/v1" + path)).andExpect(header().doesNotExist("Set-Cookie"))
                    .andExpect(result -> {
                        assertThat(result.getResponse().getStatus()).isIn(401, 403, 404);
                        assertThat(result.getHandler()).isNull();
                        assertThat(result.getRequest().getSession(false)).isNull();
                    });
            mvc.perform(post("/api/v1" + path)).andExpect(header().doesNotExist("Set-Cookie"))
                    .andExpect(result -> {
                        assertThat(result.getResponse().getStatus())
                                .isEqualTo(rejectedByBaseline.getResponse().getStatus());
                        assertThat(result.getHandler()).isNull();
                        // Unmapped POSTs still reach the existing servlet CSRF fallback.
                        assertThat(result.getRequest().getSession(false) != null)
                                .isEqualTo(rejectedByBaseline.getRequest().getSession(false) != null);
                    });
        }
    }
}
