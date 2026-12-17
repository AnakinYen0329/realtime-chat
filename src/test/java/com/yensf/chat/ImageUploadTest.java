package com.yensf.chat;

import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.*;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "app.storage.local-dir=target/test-uploads")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_EACH_TEST_METHOD)
class ImageUploadTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;

    private JsonNode register(String u) throws Exception {
        MvcResult r = mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + u + "\",\"email\":\"" + u
                                + "@example.com\",\"password\":\"password123\"}"))
                .andExpect(status().isCreated()).andReturn();
        return mapper.readTree(r.getResponse().getContentAsString());
    }

    private byte[] pngBytes() throws Exception {
        BufferedImage img = new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ImageIO.write(img, "png", bos);
        return bos.toByteArray();
    }

    @Test
    void uploadRealPngStoredAndServedFakeRejected() throws Exception {
        JsonNode a = register("uploader"), b = register("viewer");
        String tokenA = "Bearer " + a.get("token").asText();
        MvcResult room = mvc.perform(post("/api/rooms/direct").header("Authorization", tokenA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":" + b.get("user").get("id").asLong() + "}"))
                .andExpect(status().isOk()).andReturn();
        long roomId = mapper.readTree(room.getResponse().getContentAsString()).get("id").asLong();

        // Fake image (text renamed .png) is rejected by magic-byte/decode check.
        mvc.perform(multipart("/api/rooms/" + roomId + "/messages/image")
                        .file(new MockMultipartFile("file", "x.png", "image/png", "not an image".getBytes()))
                        .header("Authorization", tokenA))
                .andExpect(status().isBadRequest());

        MvcResult sent = mvc.perform(multipart("/api/rooms/" + roomId + "/messages/image")
                        .file(new MockMultipartFile("file", "x.png", "image/png", pngBytes()))
                        .param("caption", "hi").header("Authorization", tokenA))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.type").value("IMAGE"))
                .andExpect(jsonPath("$.imageUrl").value(org.hamcrest.Matchers.startsWith("/uploads/")))
                .andReturn();
        String url = mapper.readTree(sent.getResponse().getContentAsString()).get("imageUrl").asText();
        mvc.perform(get(url)).andExpect(status().isOk());
    }
}
