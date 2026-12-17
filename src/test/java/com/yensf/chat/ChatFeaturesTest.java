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
class ChatFeaturesTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;

    private JsonNode register(String username) throws Exception {
        MvcResult r = mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + username + "\",\"email\":\"" + username
                                + "@example.com\",\"password\":\"password123\"}"))
                .andExpect(status().isCreated()).andReturn();
        return mapper.readTree(r.getResponse().getContentAsString());
    }
    private String token(JsonNode a) { return "Bearer " + a.get("token").asText(); }
    private long uid(JsonNode a) { return a.get("user").get("id").asLong(); }
    private JsonNode json(MvcResult r) throws Exception {
        return mapper.readTree(r.getResponse().getContentAsString());
    }
    private long directRoom(JsonNode a, JsonNode b) throws Exception {
        return json(mvc.perform(post("/api/rooms/direct").header("Authorization", token(a))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"userId\":" + uid(b) + "}")).andReturn()).get("id").asLong();
    }
    private JsonNode send(JsonNode a, long roomId, String body) throws Exception {
        return json(mvc.perform(post("/api/rooms/" + roomId + "/messages")
                .header("Authorization", token(a)).contentType(MediaType.APPLICATION_JSON)
                .content(body)).andExpect(status().isCreated()).andReturn());
    }

    @Test
    void editAndDeleteOwnMessageOnly() throws Exception {
        JsonNode a = register("alice"), b = register("bob");
        long room = directRoom(a, b);
        long msgId = send(a, room, "{\"content\":\"hello\"}").get("id").asLong();

        mvc.perform(patch("/api/rooms/" + room + "/messages/" + msgId)
                        .header("Authorization", token(b)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"hacked\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(patch("/api/rooms/" + room + "/messages/" + msgId)
                        .header("Authorization", token(a)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"hello v2\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").value("hello v2"))
                .andExpect(jsonPath("$.editedAt").exists())
                .andExpect(jsonPath("$.event").value("UPDATED"));

        mvc.perform(delete("/api/rooms/" + room + "/messages/" + msgId)
                        .header("Authorization", token(b)))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/api/rooms/" + room + "/messages/" + msgId)
                        .header("Authorization", token(a)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deleted").value(true))
                .andExpect(jsonPath("$.content").value(""));

        // History keeps a deleted placeholder; unread no longer counts it.
        JsonNode hist = json(mvc.perform(get("/api/rooms/" + room + "/messages")
                .header("Authorization", token(b))).andReturn());
        assertThat(hist.get("messages").get(0).get("deleted").asBoolean()).isTrue();
        JsonNode rooms = json(mvc.perform(get("/api/rooms").header("Authorization", token(b))).andReturn());
        assertThat(rooms.get(0).get("unreadCount").asLong()).isEqualTo(0);
        // Deleted message cannot be edited back.
        mvc.perform(patch("/api/rooms/" + room + "/messages/" + msgId)
                        .header("Authorization", token(a)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"back\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void imageMessageRequiresHttpsUrl() throws Exception {
        JsonNode a = register("alice"), b = register("bob");
        long room = directRoom(a, b);
        JsonNode img = send(a, room,
                "{\"type\":\"IMAGE\",\"imageUrl\":\"https://example.com/cat.png\",\"content\":\"cat\"}");
        assertThat(img.get("type").asText()).isEqualTo("IMAGE");
        assertThat(img.get("imageUrl").asText()).isEqualTo("https://example.com/cat.png");
        mvc.perform(post("/api/rooms/" + room + "/messages").header("Authorization", token(a))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"IMAGE\",\"imageUrl\":\"http://example.com/cat.png\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/rooms/" + room + "/messages").header("Authorization", token(a))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"IMAGE\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void clientMessageIdMakesSendIdempotent() throws Exception {
        JsonNode a = register("alice"), b = register("bob");
        long room = directRoom(a, b);
        String body = "{\"content\":\"hi\",\"clientMessageId\":\"abc-123\"}";
        long first = send(a, room, body).get("id").asLong();
        long retry = send(a, room, body).get("id").asLong();
        assertThat(retry).isEqualTo(first);
        JsonNode hist = json(mvc.perform(get("/api/rooms/" + room + "/messages")
                .header("Authorization", token(b))).andReturn());
        assertThat(hist.get("messages")).hasSize(1);
    }

    @Test
    void friendRequestAcceptAndUnfriend() throws Exception {
        JsonNode a = register("alice"), b = register("bob");
        JsonNode req = json(mvc.perform(post("/api/friends/requests")
                        .header("Authorization", token(a)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":" + uid(b) + "}"))
                .andExpect(status().isCreated()).andReturn());
        long fid = req.get("friendshipId").asLong();
        assertThat(req.get("status").asText()).isEqualTo("PENDING");

        // Requester cannot accept their own request.
        mvc.perform(post("/api/friends/requests/" + fid + "/accept")
                        .header("Authorization", token(a)))
                .andExpect(status().isForbidden());
        JsonNode bFriends = json(mvc.perform(get("/api/friends")
                .header("Authorization", token(b))).andReturn());
        assertThat(bFriends.get("incoming")).hasSize(1);

        mvc.perform(post("/api/friends/requests/" + fid + "/accept")
                        .header("Authorization", token(b)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACCEPTED"));
        JsonNode aFriends = json(mvc.perform(get("/api/friends")
                .header("Authorization", token(a))).andReturn());
        assertThat(aFriends.get("friends")).hasSize(1);

        mvc.perform(delete("/api/friends/" + fid).header("Authorization", token(a)))
                .andExpect(status().isNoContent());
        JsonNode after = json(mvc.perform(get("/api/friends")
                .header("Authorization", token(a))).andReturn());
        assertThat(after.get("friends")).hasSize(0);
    }

    @Test
    void mutualFriendRequestAutoAccepts() throws Exception {
        JsonNode a = register("alice"), b = register("bob");
        mvc.perform(post("/api/friends/requests").header("Authorization", token(a))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":" + uid(b) + "}"))
                .andExpect(status().isCreated());
        mvc.perform(post("/api/friends/requests").header("Authorization", token(b))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":" + uid(a) + "}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("ACCEPTED"));
    }

    @Test
    void blockStopsDirectChatAndSearch() throws Exception {
        JsonNode a = register("alice"), b = register("bob");
        long room = directRoom(a, b);
        mvc.perform(post("/api/blocks/" + uid(b)).header("Authorization", token(a)))
                .andExpect(status().isNoContent());
        // Existing direct room: neither side can send any more.
        mvc.perform(post("/api/rooms/" + room + "/messages").header("Authorization", token(a))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"hi\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/rooms/" + room + "/messages").header("Authorization", token(b))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"hi\"}"))
                .andExpect(status().isForbidden());
        // Blocked user disappears from search both ways.
        JsonNode found = json(mvc.perform(get("/api/users?q=bob")
                .header("Authorization", token(a))).andReturn());
        assertThat(found).hasSize(0);
        // Unblock restores sending.
        mvc.perform(delete("/api/blocks/" + uid(b)).header("Authorization", token(a)))
                .andExpect(status().isNoContent());
        send(a, room, "{\"content\":\"hi again\"}");
    }

    @Test
    void groupRenameRemoveAndLeaveWithOwnershipTransfer() throws Exception {
        JsonNode a = register("alice"), b = register("bob"), c = register("carol");
        JsonNode room = json(mvc.perform(post("/api/rooms/group").header("Authorization", token(a))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"team\",\"memberIds\":[" + uid(b) + "," + uid(c) + "]}"))
                .andExpect(status().isCreated()).andReturn());
        long roomId = room.get("id").asLong();
        assertThat(room.get("members").get(0).get("role").asText()).isEqualTo("OWNER");

        // Non-owner cannot rename or remove.
        mvc.perform(patch("/api/rooms/" + roomId).header("Authorization", token(b))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"new\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/api/rooms/" + roomId + "/members/" + uid(c))
                        .header("Authorization", token(b)))
                .andExpect(status().isForbidden());
        mvc.perform(patch("/api/rooms/" + roomId).header("Authorization", token(a))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"renamed\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.name").value("renamed"));

        // Owner removes carol; carol can no longer read.
        mvc.perform(delete("/api/rooms/" + roomId + "/members/" + uid(c))
                        .header("Authorization", token(a)))
                .andExpect(status().isOk());
        mvc.perform(get("/api/rooms/" + roomId + "/messages").header("Authorization", token(c)))
                .andExpect(status().isForbidden());

        // Owner leaves -> bob becomes owner and can rename.
        mvc.perform(post("/api/rooms/" + roomId + "/leave").header("Authorization", token(a)))
                .andExpect(status().isNoContent());
        mvc.perform(patch("/api/rooms/" + roomId).header("Authorization", token(b))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"bob team\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.name").value("bob team"));
    }

    @Test
    void searchMatchesDisplayName() throws Exception {
        JsonNode a = register("alice");
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"dave99\",\"email\":\"dave@example.com\","
                                + "\"password\":\"password123\",\"displayName\":\"小明\"}"))
                .andExpect(status().isCreated());
        JsonNode found = json(mvc.perform(get("/api/users").param("q", "小明")
                .header("Authorization", token(a))).andReturn());
        assertThat(found).hasSize(1);
        assertThat(found.get(0).get("username").asText()).isEqualTo("dave99");
    }

    @Test
    void markReadClampsToRoomMax() throws Exception {
        JsonNode a = register("alice"), b = register("bob");
        long room = directRoom(a, b);
        long msgId = send(a, room, "{\"content\":\"one\"}").get("id").asLong();
        JsonNode ev = json(mvc.perform(post("/api/rooms/" + room + "/read")
                        .header("Authorization", token(b)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"messageId\":999999}"))
                .andExpect(status().isOk()).andReturn());
        assertThat(ev.get("lastReadMessageId").asLong()).isEqualTo(msgId);
        // A later message is still unread (clamp did not skip it).
        send(a, room, "{\"content\":\"two\"}");
        JsonNode rooms = json(mvc.perform(get("/api/rooms").header("Authorization", token(b))).andReturn());
        assertThat(rooms.get(0).get("unreadCount").asLong()).isEqualTo(1);
    }

    @Test
    void reactionsToggleReplaceAndAggregate() throws Exception {
        JsonNode a = register("alice"), b = register("bob"), c = register("carol");
        long room = directRoom(a, b);
        long msgId = send(a, room, "{\"content\":\"hi\"}").get("id").asLong();
        String url = "/api/rooms/" + room + "/messages/" + msgId + "/reactions";

        // Non-member cannot react; unsupported emoji rejected.
        mvc.perform(post(url).header("Authorization", token(c))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"emoji\":\"👍\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post(url).header("Authorization", token(b))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"emoji\":\"💣\"}"))
                .andExpect(status().isBadRequest());

        mvc.perform(post(url).header("Authorization", token(b))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"emoji\":\"👍\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reactions[0].emoji").value("👍"))
                .andExpect(jsonPath("$.reactions[0].count").value(1))
                .andExpect(jsonPath("$.reactions[0].reactedByMe").value(true));
        // Different emoji replaces (still one reaction from bob).
        JsonNode replaced = json(mvc.perform(post(url).header("Authorization", token(b))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"emoji\":\"❤️\"}"))
                .andExpect(status().isOk()).andReturn());
        assertThat(replaced.get("reactions").size()).isEqualTo(1);
        assertThat(replaced.get("reactions").get(0).get("emoji").asText()).isEqualTo("❤️");
        // Alice adds same emoji -> count 2, reactedByMe only for her view in history.
        mvc.perform(post(url).header("Authorization", token(a))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"emoji\":\"❤️\"}"))
                .andExpect(jsonPath("$.reactions[0].count").value(2));
        // Same emoji again removes bob's.
        mvc.perform(post(url).header("Authorization", token(b))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"emoji\":\"❤️\"}"))
                .andExpect(jsonPath("$.reactions[0].count").value(1))
                .andExpect(jsonPath("$.reactions[0].reactedByMe").value(false));
        // Deleting the message clears reactions.
        mvc.perform(delete("/api/rooms/" + room + "/messages/" + msgId)
                        .header("Authorization", token(a)))
                .andExpect(jsonPath("$.reactions").isEmpty());
    }

    @Test
    void replyQuotesSameRoomMessageOnly() throws Exception {
        JsonNode a = register("alice"), b = register("bob"), c = register("carol");
        long room = directRoom(a, b);
        long otherRoom = directRoom(a, c);
        long msgId = send(a, room, "{\"content\":\"original question\"}").get("id").asLong();
        long foreignId = send(a, otherRoom, "{\"content\":\"elsewhere\"}").get("id").asLong();

        JsonNode reply = send(b, room,
                "{\"content\":\"answer\",\"replyToId\":" + msgId + "}");
        assertThat(reply.get("replyToId").asLong()).isEqualTo(msgId);
        assertThat(reply.get("replyToPreview").asText()).isEqualTo("original question");
        assertThat(reply.get("replyToSender").asText()).isNotBlank();

        // Quoting a message from another room is rejected.
        mvc.perform(post("/api/rooms/" + room + "/messages")
                        .header("Authorization", token(b)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"x\",\"replyToId\":" + foreignId + "}"))
                .andExpect(status().isBadRequest());
    }
}
