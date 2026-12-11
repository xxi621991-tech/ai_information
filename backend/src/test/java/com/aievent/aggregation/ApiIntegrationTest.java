package com.aievent.aggregation;

import com.aievent.aggregation.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.http.MediaType.APPLICATION_JSON;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ApiIntegrationTest {
    @Autowired MockMvc mockMvc;
    @Autowired UserRepository users;

    @Test
    void registerLoginAndListEvents() throws Exception {
        String email = "tester@example.com";
        users.findByEmailIgnoreCase(email).ifPresent(users::delete);
        String register = "{\"email\":\"" + email + "\",\"password\":\"password123\"}";
        mockMvc.perform(post("/api/auth/register").contentType(APPLICATION_JSON).content(register))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.token").isString()).andExpect(jsonPath("$.role").value("USER"));

        mockMvc.perform(post("/api/auth/login").contentType(APPLICATION_JSON).content(register))
                .andExpect(status().isOk()).andExpect(jsonPath("$.token").isString());

        mockMvc.perform(get("/api/events").param("category", "paper"))
                .andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].category").value("paper"));
    }

    @Test
    void rejectsWeakPassword() throws Exception {
        mockMvc.perform(post("/api/auth/register").contentType(APPLICATION_JSON)
                        .content("{\"email\":\"weak@example.com\",\"password\":\"123\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void readsEventDetailAndDateRange() throws Exception {
        mockMvc.perform(get("/api/events/1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(1))
                .andExpect(jsonPath("$.title").isNotEmpty());

        mockMvc.perform(get("/api/events")
                        .param("dateFrom", "2000-01-01")
                        .param("dateTo", "2100-01-01"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(5)));
    }
}
