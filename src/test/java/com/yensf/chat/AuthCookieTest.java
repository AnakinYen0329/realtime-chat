package com.yensf.chat;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_EACH_TEST_METHOD)
class AuthCookieTest {
    @Autowired MockMvc mvc;

    private MvcResult register() throws Exception {
        return mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"cookieuser\",\"email\":\"c@example.com\","
                                + "\"password\":\"password123\"}"))
                .andExpect(status().isCreated()).andReturn();
    }

    private String cookieValue(MvcResult r, String name) {
        List<String> headers = r.getResponse().getHeaders("Set-Cookie");
        return headers.stream().filter(h -> h.startsWith(name + "=")).findFirst()
                .map(h -> h.substring(name.length() + 1).split(";")[0])
                .orElseThrow(() -> new AssertionError("missing cookie " + name + " in " + headers));
    }

    @Test
    void loginSetsHttpOnlyCookiesAndCookieAuthenticates() throws Exception {
        MvcResult r = register();
        List<String> headers = r.getResponse().getHeaders("Set-Cookie");
        assertThat(headers).anyMatch(h -> h.startsWith("access_token=") && h.contains("HttpOnly"));
        assertThat(headers).anyMatch(h -> h.startsWith("refresh_token=") && h.contains("HttpOnly")
                && h.contains("Path=/api/auth"));
        // No Authorization header: the access cookie alone authenticates.
        mvc.perform(get("/api/me").cookie(new Cookie("access_token", cookieValue(r, "access_token"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.username").value("cookieuser"));
        mvc.perform(get("/api/me")).andExpect(status().isUnauthorized());
    }

    @Test
    void refreshRotatesAndReuseRevokesFamily() throws Exception {
        String first = cookieValue(register(), "refresh_token");
        MvcResult rotated = mvc.perform(post("/api/auth/refresh")
                        .cookie(new Cookie("refresh_token", first)))
                .andExpect(status().isOk()).andReturn();
        String second = cookieValue(rotated, "refresh_token");
        assertThat(second).isNotEqualTo(first);
        // Reusing the rotated-out token is theft signal: family revoked...
        mvc.perform(post("/api/auth/refresh").cookie(new Cookie("refresh_token", first)))
                .andExpect(status().isUnauthorized());
        // ...so even the newest token no longer works.
        mvc.perform(post("/api/auth/refresh").cookie(new Cookie("refresh_token", second)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void logoutRevokesRefreshAndClearsCookies() throws Exception {
        String refresh = cookieValue(register(), "refresh_token");
        MvcResult out = mvc.perform(post("/api/auth/logout")
                        .cookie(new Cookie("refresh_token", refresh)))
                .andExpect(status().isNoContent()).andReturn();
        assertThat(out.getResponse().getHeaders("Set-Cookie"))
                .anyMatch(h -> h.startsWith("access_token=;") || h.startsWith("access_token=") && h.contains("Max-Age=0"));
        mvc.perform(post("/api/auth/refresh").cookie(new Cookie("refresh_token", refresh)))
                .andExpect(status().isUnauthorized());
    }
}
