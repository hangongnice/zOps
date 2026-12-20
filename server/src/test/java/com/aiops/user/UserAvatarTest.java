package com.aiops.user;

import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.security.SecurityService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Base64;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class UserAvatarTest {
    static final String PATH = "/api/users/me/avatar";
    @Autowired MockMvc mvc;
    @Autowired SecurityService jwt;
    @Autowired UserRepositories.UserRepo users;
    @Autowired UserService accounts;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;

    private SysUser user() {
        SysUser u = new SysUser();
        u.setUsername("avatar-" + UUID.randomUUID().toString().substring(0,8));
        u.setRole(SysUser.ROLE_USER);
        u.setStatus(1);
        u.setPassword("unused");
        return users.saveAndFlush(u);
    }

    private byte[] picture(String format, int width, int height, Color color) throws Exception {
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        var g = image.createGraphics();
        try { g.setColor(color); g.fillRect(0,0,width,height); } finally { g.dispose(); }
        var out = new ByteArrayOutputStream();
        ImageIO.write(image, format, out);
        return out.toByteArray();
    }

    @Test
    void profilePhotoPersistsAcrossReadsAndIsScopedToTheSignedInAccount() throws Exception {
        SysUser first = user(), other = user();
        String a = "Bearer " + jwt.issue(first.getUsername(), 0), b = "Bearer " + jwt.issue(other.getUsername(), 0);
        mvc.perform(put(PATH).contentType("image/png").content(picture("png",3,3,Color.BLACK))).andExpect(status().isUnauthorized());
        var upload = mvc.perform(put(PATH).header("Authorization", a).contentType("image/jpeg")
                .content(picture("jpeg",60,20,Color.BLUE)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.username").value(first.getUsername())).andReturn();
        String uri = json.readTree(upload.getResponse().getContentAsByteArray()).path("data").path("image").asText();
        assertTrue(uri.startsWith("data:image/png;base64,"));
        var normalized = ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(uri.substring(uri.indexOf(',')+1))));
        assertEquals(160, normalized.getWidth());
        assertEquals(160, normalized.getHeight());
        mvc.perform(get(PATH).header("Authorization", a)).andExpect(status().isOk())
            .andExpect(header().string("Cache-Control","private, no-store")).andExpect(jsonPath("$.data.image").value(uri));
        mvc.perform(get(PATH).header("Authorization", b).param("userId",first.getId().toString()))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.image").doesNotExist());
        mvc.perform(put(PATH).header("Authorization", b).param("userId",first.getId().toString()).contentType("image/png")
            .content(picture("png",4,8,Color.RED))).andExpect(status().isOk());
        mvc.perform(get(PATH).header("Authorization", a)).andExpect(jsonPath("$.data.image").value(uri));
        mvc.perform(delete(PATH).header("Authorization", b).param("expectedAccount",first.getUsername())).andExpect(status().isConflict());
        mvc.perform(delete(PATH).header("Authorization", a)).andExpect(jsonPath("$.data.image").doesNotExist());
        mvc.perform(get(PATH).header("Authorization", a)).andExpect(jsonPath("$.data.image").doesNotExist());
        mvc.perform(get(PATH).header("Authorization", b)).andExpect(jsonPath("$.data.image").isString());
        accounts.delete(other.getId(),"admin");
        assertEquals(0,db.queryForObject("select count(*) from user_avatar where user_id=?",Integer.class, other.getId()));
    }

    @Test
    void corruptOversizeAndDisguisedUploadsDoNotReplaceSavedImage() throws Exception {
        var u = user();
        String auth = "Bearer " + jwt.issue(u.getUsername(),0);
        mvc.perform(put(PATH).header("Authorization",auth).contentType("image/png").content(picture("png",5,5,Color.GREEN)))
            .andExpect(status().isOk());
        mvc.perform(put(PATH).header("Authorization",auth).contentType("image/png").content("<svg/>")).andExpect(status().isBadRequest());
        mvc.perform(put(PATH).header("Authorization",auth).contentType("image/svg+xml").content("<svg/>")).andExpect(status().isUnsupportedMediaType());
        mvc.perform(put(PATH).header("Authorization",auth).contentType("multipart/form-data; boundary=unused").content("body")).andExpect(status().isUnsupportedMediaType());
        mvc.perform(put(PATH).header("Authorization",auth).contentType("image/png").content(picture("jpeg",3,3,Color.BLACK))).andExpect(status().isBadRequest());
        mvc.perform(put(PATH).header("Authorization",auth).contentType("image/png").content(picture("png",4097,1,Color.BLACK))).andExpect(status().isBadRequest());
        mvc.perform(get(PATH).header("Authorization",auth)).andExpect(jsonPath("$.data.image").isString());
        byte[] tooLarge = new byte[UserAvatarService.MAX_BYTES+1];
        assertEquals(413,assertThrows(BizException.class,()->UserAvatarService.normalize(new ByteArrayInputStream(tooLarge),-1,"image/png")).getCode());
    }
}
