package com.company.aiasset;

import com.company.aiasset.user.User;
import com.company.aiasset.user.UserRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
public abstract class PlatformApiTest {
    @Autowired protected MockMvc mvc;
    @Autowired protected ObjectMapper json;
    @Autowired protected JdbcTemplate jdbc;
    @Autowired protected UserRepository users;
    @Autowired protected PasswordEncoder passwordEncoder;

    protected User user(User.Role role) {
        String name = "trae-test-" + UUID.randomUUID();
        return users.saveAndFlush(new User(name, name, passwordEncoder.encode(UUID.randomUUID().toString()), role));
    }

    protected ResultActions session(MockHttpServletRequestBuilder request, User user) throws Exception {
        return mvc.perform(request.sessionAttr("USER_ID", user.getId()));
    }

    protected ResultActions session(MockHttpServletRequestBuilder request, User user, Object body) throws Exception {
        return session(request.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(body)), user);
    }

    protected JsonNode body(MvcResult response) throws Exception {
        return json.readTree(response.getResponse().getContentAsByteArray());
    }

    protected String createAsset(User owner, String type, String slug, String scope, String techStack,
                                 List<String> tags) throws Exception {
        var request = json.createObjectNode().put("name", slug).put("slug", slug).put("type", type).put("scope", scope);
        if (techStack != null) request.put("techStack", techStack);
        request.set("tags", json.valueToTree(tags));
        return body(session(post("/api/assets"), owner, request).andExpect(status().isCreated()).andReturn())
                .get("id").asText();
    }

    protected String createProject(User owner, String slug, List<String> techStacks) throws Exception {
        return body(session(post("/api/projects"), owner,
                Map.of("name", slug, "slug", slug, "techStacks", techStacks))
                .andExpect(status().isCreated()).andReturn()).get("id").asText();
    }

    protected void saveBody(String assetId, String markdown, User owner) throws Exception {
        session(put("/api/assets/{id}/draft", assetId), owner, json.createObjectNode().put("body", markdown))
                .andExpect(status().isOk());
    }

    protected JsonNode publish(String assetId, User owner) throws Exception {
        return body(session(post("/api/assets/{id}/publish", assetId), owner)
                .andExpect(status().isOk()).andReturn());
    }

    protected void newDraft(String assetId, User owner) throws Exception {
        session(post("/api/assets/{id}/versions", assetId), owner).andExpect(status().isCreated());
    }

    protected void databaseRejects(String sql, String message, Object... values) {
        jdbc.execute((ConnectionCallback<Void>) connection -> {
            var savepoint = connection.setSavepoint();
            try (var statement = connection.prepareStatement(sql)) {
                for (int i = 0; i < values.length; i++) statement.setObject(i + 1, values[i]);
                assertThatThrownBy(statement::executeUpdate).isInstanceOfSatisfying(SQLException.class, error -> {
                    assertThat(error.getSQLState()).isEqualTo("23000");
                    assertThat(error.getMessage()).contains(message);
                });
            } finally {
                connection.rollback(savepoint);
                connection.releaseSavepoint(savepoint);
            }
            return null;
        });
    }
}
