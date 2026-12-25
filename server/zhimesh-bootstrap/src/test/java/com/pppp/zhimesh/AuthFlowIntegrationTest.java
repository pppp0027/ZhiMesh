package com.pppp.zhimesh;

import com.pppp.zhimesh.kernel.constant.RedisKeyConstant;
import com.pppp.zhimesh.kernel.enums.UserStatusEnum;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;

import java.text.MessageFormat;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrlPattern;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AuthFlowIntegrationTest extends ApplicationIntegrationTest {

    @Test
    void passwordRecoverySendsARandomPasswordAndConsumesTheLink() throws Exception {
        Session session = login();
        String email = database.queryForObject(
                "select email from adi_user where id = ?", String.class, session.userId());
        mvc.perform(post("/auth/password/forgot").param("email", email)).andExpect(status().isOk());
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(mail).send(anyString(), body.capture(), eq(email));
        Matcher code = Pattern.compile("reset\\?code=([a-zA-Z0-9-]+)").matcher(body.getValue());
        Matcher password = Pattern.compile("[a-f0-9-]{36}").matcher(body.getValue());
        assertThat(code.find() && password.find()).isTrue();
        mvc.perform(get("/auth/password/reset").param("code", code.group(1))).andExpect(status().is3xxRedirection());
        assertThat(redis.hasKey(MessageFormat.format(RedisKeyConstant.FIND_MY_PASSWORD, code.group(1)))).isFalse();
        mvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(Map.of("email", email, "password", password.group()))))
                .andExpect(jsonPath("$.success").value(true));
    }

    @Test
    void registeredUserCanActivateAndAccessConfigWithValidTokenOnly() throws Exception {
        String captchaId = UUID.randomUUID().toString();
        String email = "user-" + UUID.randomUUID().toString().substring(0, 8) + "@example.test";
        String password = UUID.randomUUID().toString();
        mvc.perform(get("/auth/register/captcha").param("captchaId", captchaId))
                .andExpect(status().isOk());
        String captchaKey = MessageFormat.format(RedisKeyConstant.AUTH_REGISTER_CAPTCHA_ID, captchaId);
        String captcha = redis.opsForValue().get(captchaKey);
        assertThat(captcha).isNotBlank();

        mvc.perform(post("/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(Map.of("email", email, "password", password,
                                "captchaId", captchaId, "captchaCode", captcha))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.autoLogin").value(false));
        assertThat(redis.hasKey(captchaKey)).isFalse();
        assertThat(userStatus(email)).isEqualTo(UserStatusEnum.WAIT_CONFIRM.getValue());
        assertThat(database.queryForObject("""
                select count(*) from adi_character where user_id = (select id from adi_user where email = ?)
                """, Integer.class, email)).isEqualTo(1);

        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(mail).send(anyString(), body.capture(), eq(email));
        Matcher activation = Pattern.compile("/auth/active[?]code=([A-Za-z0-9_-]+)").matcher(body.getValue());
        assertThat(activation.find()).isTrue();
        mvc.perform(get("/auth/active").param("code", activation.group(1)))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrlPattern("**/active?active=success*"));
        assertThat(userStatus(email)).isEqualTo(UserStatusEnum.NORMAL.getValue());

        MockHttpServletResponse response = mvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(Map.of("email", email, "password", password))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.email").value(email))
                .andReturn().getResponse();
        String token = response.getHeader(AUTHORIZATION);
        assertThat(token).isNotBlank();
        assertThat(json.readTree(response.getContentAsByteArray()).at("/data/token").asText()).isEqualTo(token);
        String tokenKey = MessageFormat.format(RedisKeyConstant.USER_TOKEN, token);
        String cachedUser = redis.opsForValue().get(tokenKey);
        assertThat(cachedUser).isNotNull();
        assertThat(json.readTree(cachedUser).path("email").asText()).isEqualTo(email);
        assertThat(redis.getExpire(tokenKey)).isPositive();

        mvc.perform(get("/user/config").header(AUTHORIZATION, token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.userQuota.tokenByDay").isNumber());
        mvc.perform(get("/user/config")).andExpect(status().isUnauthorized());
        redis.delete(tokenKey);
        mvc.perform(get("/user/config").header(AUTHORIZATION, token)).andExpect(status().isUnauthorized());
    }

    private Integer userStatus(String email) {
        return database.queryForObject("select user_status from adi_user where email = ?", Integer.class, email);
    }
}
