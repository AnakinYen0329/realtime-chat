package com.yensf.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_EACH_TEST_METHOD)
class ChatApiTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;

    private JsonNode register(String username) throws Exception {
        MvcResult r = mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + username + "\",\"email\":\"" + username
                                + "@example.com\",\"password\":\"password123\"}"))
                .andExpect(status().isCreated()).andReturn();
        return mapper.readTree(r.getResponse().getContentAsString());
    }
    private String token(JsonNode auth) { return "Bearer " + auth.get("token").asText(); }
    private long userId(JsonNode auth) { return auth.get("user").get("id").asLong(); }

    private JsonNode json(MvcResult r) throws Exception {
        return mapper.readTree(r.getResponse().getContentAsString());
    }

    @Test
    void registerThenLoginAndMe() throws Exception {
        JsonNode a = register("alice");
        mvc.perform(get("/api/me").header("Authorization", token(a)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value("alice"));
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"alice\",\"password\":\"password123\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.token").exists());
        // login by email also works
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"alice@example.com\",\"password\":\"password123\"}"))
                .andExpect(status().isOk());
    }

    @Test
    void duplicateUsernameConflictAndWrongPassword401() throws Exception {
        register("alice");
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"alice\",\"email\":\"other@example.com\",\"password\":\"password123\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CONFLICT"));
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"alice\",\"password\":\"wrong-password\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void unauthenticatedIs401WithUnifiedErrorShape() throws Exception {
        mvc.perform(get("/api/rooms"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void shortPasswordValidationError() throws Exception {
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"alice\",\"email\":\"a@example.com\",\"password\":\"short\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.details.password").exists());
    }

    @Test
    void directRoomIsReusedForSamePair() throws Exception {
        JsonNode a = register("alice"), b = register("bob");
        MvcResult r1 = mvc.perform(post("/api/rooms/direct").header("Authorization", token(a))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":" + userId(b) + "}"))
                .andExpect(status().isOk()).andReturn();
        MvcResult r2 = mvc.perform(post("/api/rooms/direct").header("Authorization", token(b))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":" + userId(a) + "}"))
                .andExpect(status().isOk()).andReturn();
        assertThat(json(r1).get("id").asLong()).isEqualTo(json(r2).get("id").asLong());
        assertThat(json(r1).get("name").asText()).isEqualTo("bob"); // other person's name
    }

    @Test
    void cannotChatWithSelf() throws Exception {
        JsonNode a = register("alice");
        mvc.perform(post("/api/rooms/direct").header("Authorization", token(a))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":" + userId(a) + "}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void sendMessageUnreadThenMarkRead() throws Exception {
        JsonNode a = register("alice"), b = register("bob");
        long roomId = json(mvc.perform(post("/api/rooms/direct").header("Authorization", token(a))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":" + userId(b) + "}")).andReturn()).get("id").asLong();

        mvc.perform(post("/api/rooms/" + roomId + "/messages").header("Authorization", token(a))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"hello\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.content").value("hello"))
                .andExpect(jsonPath("$.senderUsername").value("alice"));

        // bob sees 1 unread, alice 0
        JsonNode bobRooms = json(mvc.perform(get("/api/rooms").header("Authorization", token(b)))
                .andExpect(status().isOk()).andReturn());
        assertThat(bobRooms.get(0).get("unreadCount").asLong()).isEqualTo(1);
        assertThat(bobRooms.get(0).get("lastMessage").get("content").asText()).isEqualTo("hello");
        JsonNode aliceRooms = json(mvc.perform(get("/api/rooms").header("Authorization", token(a))).andReturn());
        assertThat(aliceRooms.get(0).get("unreadCount").asLong()).isEqualTo(0);

        mvc.perform(post("/api/rooms/" + roomId + "/read").header("Authorization", token(b)))
                .andExpect(status().isOk());
        JsonNode after = json(mvc.perform(get("/api/rooms").header("Authorization", token(b))).andReturn());
        assertThat(after.get(0).get("unreadCount").asLong()).isEqualTo(0);
    }

    @Test
    void historyCursorPagination() throws Exception {
        JsonNode a = register("alice"), b = register("bob");
        long roomId = json(mvc.perform(post("/api/rooms/direct").header("Authorization", token(a))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":" + userId(b) + "}")).andReturn()).get("id").asLong();
        for (int i = 1; i <= 5; i++) {
            mvc.perform(post("/api/rooms/" + roomId + "/messages").header("Authorization", token(a))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"content\":\"msg" + i + "\"}"))
                    .andExpect(status().isCreated());
        }
        JsonNode page1 = json(mvc.perform(get("/api/rooms/" + roomId + "/messages?size=2")
                .header("Authorization", token(b))).andExpect(status().isOk()).andReturn());
        assertThat(page1.get("messages")).hasSize(2);
        assertThat(page1.get("messages").get(0).get("content").asText()).isEqualTo("msg5");
        assertThat(page1.get("hasMore").asBoolean()).isTrue();

        long before = page1.get("nextBeforeId").asLong();
        JsonNode page2 = json(mvc.perform(get("/api/rooms/" + roomId + "/messages?size=2&beforeId=" + before)
                .header("Authorization", token(b))).andReturn());
        assertThat(page2.get("messages").get(0).get("content").asText()).isEqualTo("msg3");

        JsonNode page3 = json(mvc.perform(get("/api/rooms/" + roomId + "/messages?size=2&beforeId="
                + page2.get("nextBeforeId").asLong()).header("Authorization", token(b))).andReturn());
        assertThat(page3.get("messages")).hasSize(1);
        assertThat(page3.get("messages").get(0).get("content").asText()).isEqualTo("msg1");
        assertThat(page3.get("hasMore").asBoolean()).isFalse();
    }

    @Test
    void nonMemberCannotReadOrSend() throws Exception {
        JsonNode a = register("alice"), b = register("bob"), c = register("carol");
        long roomId = json(mvc.perform(post("/api/rooms/direct").header("Authorization", token(a))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":" + userId(b) + "}")).andReturn()).get("id").asLong();
        mvc.perform(get("/api/rooms/" + roomId + "/messages").header("Authorization", token(c)))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/rooms/" + roomId + "/messages").header("Authorization", token(c))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"sneak\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/rooms/99999/messages").header("Authorization", token(c)))
                .andExpect(status().isNotFound());
    }

    @Test
    void groupRoomAddMemberAndSearchUsers() throws Exception {
        JsonNode a = register("alice"), b = register("bob"), c = register("carol");
        JsonNode room = json(mvc.perform(post("/api/rooms/group").header("Authorization", token(a))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"team\",\"memberIds\":[" + userId(b) + "]}"))
                .andExpect(status().isCreated()).andReturn());
        assertThat(room.get("members")).hasSize(2);
        long roomId = room.get("id").asLong();

        JsonNode updated = json(mvc.perform(post("/api/rooms/" + roomId + "/members")
                        .header("Authorization", token(a)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":" + userId(c) + "}"))
                .andExpect(status().isOk()).andReturn());
        assertThat(updated.get("members")).hasSize(3);

        JsonNode found = json(mvc.perform(get("/api/users?q=bo").header("Authorization", token(a)))
                .andExpect(status().isOk()).andReturn());
        assertThat(found).hasSize(1);
        assertThat(found.get(0).get("username").asText()).isEqualTo("bob");
        assertThat(found.get(0).get("online").asBoolean()).isFalse();
    }

    @Test
    void blankMessageRejected() throws Exception {
        JsonNode a = register("alice"), b = register("bob");
        long roomId = json(mvc.perform(post("/api/rooms/direct").header("Authorization", token(a))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":" + userId(b) + "}")).andReturn()).get("id").asLong();
        mvc.perform(post("/api/rooms/" + roomId + "/messages").header("Authorization", token(a))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"   \"}"))
                .andExpect(status().isBadRequest());
    }
}
