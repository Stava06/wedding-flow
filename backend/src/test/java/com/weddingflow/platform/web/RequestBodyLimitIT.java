package com.weddingflow.platform.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.WeddingApi;
import com.weddingflow.support.WeddingApi.Response;
import com.weddingflow.support.WeddingApi.User;

/** API.md §A4 on the BFF chain, end to end: 256 KB of JSON at most, and only after authentication. */
class RequestBodyLimitIT extends AbstractPostgresIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    WeddingApi api;

    @BeforeEach
    void setUp() {
        api = new WeddingApi(mvc, json);
    }

    @Test
    void a_json_body_over_256_kb_is_413_payload_too_large_and_creates_nothing() throws Exception {
        User owner = api.signIn("limit");
        String padded = json.writeValueAsString(WeddingApi.weddingBody(Map.of()));
        String tooLarge = padded.substring(0, padded.length() - 1)
                + ",\"x\":\"" + "a".repeat(RequestBodyLimitFilter.MAX_JSON) + "\"}";

        Response response = api.perform(owner, api.unsafe(MockMvcRequestBuilders.post("/api/v1/weddings"))
                .contentType(MediaType.APPLICATION_JSON).content(tooLarge));

        assertThat(response.status()).isEqualTo(413);
        assertThat(response.problem()).isEqualTo("payload-too-large");
        assertThat(response.raw().getContentType()).isEqualTo("application/problem+json");
        assertThat(WeddingApi.count("SELECT count(*) FROM wedding.wedding_member WHERE user_id = ?", owner.id()))
                .isZero();
    }

    @Test
    void a_body_just_under_the_cap_is_read_and_validated_as_usual() throws Exception {
        User owner = api.signIn("limit");
        String body = "{\"displayName\":\"" + "a".repeat(RequestBodyLimitFilter.MAX_JSON - 100) + "\"}";

        Response response = api.perform(owner, api.unsafe(MockMvcRequestBuilders.post("/api/v1/weddings"))
                .contentType(MediaType.APPLICATION_JSON).content(body));

        assertThat(response.status()).isEqualTo(400);
        assertThat(response.problem()).isEqualTo("validation-failed");
    }

    @Test
    void an_anonymous_oversized_body_is_refused_as_unauthenticated_before_it_is_read() throws Exception {
        Response response = api.perform(null, api.unsafe(MockMvcRequestBuilders.post("/api/v1/weddings"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"x\":\"" + "a".repeat(400 * 1024) + "\"}"));

        assertThat(response.status()).isEqualTo(401);
        assertThat(response.problem()).isEqualTo("unauthenticated");
    }
}
