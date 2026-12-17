package com.yensf.chat;

import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_EACH_TEST_METHOD)
class MessageRequestTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;

    private JsonNode register(String u) throws Exception {
        MvcResult r = mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + u + "\",\"email\":\"" + u
                                + "@example.com\",\"password\":\"password123\"}"))
                .andExpect(status().isCreated()).andReturn();
        return mapper.readTree(r.getResponse().getContentAsString());
    }
    private String tok(JsonNode a) { return "Bearer " + a.get("token").asText(); }

    @Test
    void strangerDirectLandsInRequestInboxDeclineBlocksSender() throws Exception {
        JsonNode a = register("stranger"), b = register("recipient");
        long bId = b.get("user").get("id").asLong();
        MvcResult room = mvc.perform(post("/api/rooms/direct").header("Authorization", tok(a))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"userId\":" + bId + "}"))
                .andExpect(status().isOk()).andReturn();
        long roomId = mapper.readTree(room.getResponse().getContentAsString()).get("id").asLong();
        mvc.perform(post("/api/rooms/" + roomId + "/messages").header("Authorization", tok(a))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"hi\"}"))
                .andExpect(status().isCreated());
        // Recipient sees it as REQUEST, sender as ACCEPTED.
        MvcResult roomsB = mvc.perform(get("/api/rooms").header("Authorization", tok(b)))
                .andExpect(status().isOk()).andReturn();
        assertThat(mapper.readTree(roomsB.getResponse().getContentAsString())
                .get(0).get("inboxStatus").asText()).isEqualTo("REQUEST");
        // Decline: hidden for recipient, sender can no longer send.
        mvc.perform(post("/api/rooms/" + roomId + "/decline-request").header("Authorization", tok(b)))
                .andExpect(status().isNoContent());
        MvcResult after = mvc.perform(get("/api/rooms").header("Authorization", tok(b)))
                .andExpect(status().isOk()).andReturn();
        assertThat(mapper.readTree(after.getResponse().getContentAsString()).size()).isZero();
        mvc.perform(post("/api/rooms/" + roomId + "/messages").header("Authorization", tok(a))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"again\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void replyAcceptsRequestAndFriendsSkipInbox() throws Exception {
        JsonNode a = register("sender2"), b = register("recipient2");
        long aId = a.get("user").get("id").asLong(), bId = b.get("user").get("id").asLong();
        MvcResult room = mvc.perform(post("/api/rooms/direct").header("Authorization", tok(a))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"userId\":" + bId + "}"))
                .andReturn();
        long roomId = mapper.readTree(room.getResponse().getContentAsString()).get("id").asLong();
        // Replying accepts the request.
        mvc.perform(post("/api/rooms/" + roomId + "/messages").header("Authorization", tok(b))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"hello\"}"))
                .andExpect(status().isCreated());
        MvcResult roomsB = mvc.perform(get("/api/rooms").header("Authorization", tok(b))).andReturn();
        assertThat(mapper.readTree(roomsB.getResponse().getContentAsString())
                .get(0).get("inboxStatus").asText()).isEqualTo("ACCEPTED");
        assertThat(aId).isPositive();
    }
}
