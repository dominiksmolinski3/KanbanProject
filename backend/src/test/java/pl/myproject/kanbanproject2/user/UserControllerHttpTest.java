package pl.myproject.kanbanproject2.user;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;
import org.springframework.core.MethodParameter;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import pl.myproject.kanbanproject2.config.security.PasswordResetService;
import pl.myproject.kanbanproject2.exception.ExceptionIdentifier;
import pl.myproject.kanbanproject2.exception.GlobalException;
import pl.myproject.kanbanproject2.exception.GlobalExceptionHandler;
import pl.myproject.kanbanproject2.user.auth.DemoAccounts;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class UserControllerHttpTest {
    private static final Integer CALLER_ID = 1;
    private static final Integer OTHER_ID = 2;
    private static final String DEMO_EMAIL = "demo@example.test";

    private UserService userService;
    private UserMapper userMapper;
    private PasswordResetService passwordResetService;
    private MockMvc mvc;
    private User caller;

    private class PrincipalResolver implements HandlerMethodArgumentResolver {
        @Override
        public boolean supportsParameter(MethodParameter parameter) {
            return User.class.isAssignableFrom(parameter.getParameterType());
        }

        @Override
        public Object resolveArgument(MethodParameter parameter, ModelAndViewContainer mavContainer,
                                      NativeWebRequest webRequest, WebDataBinderFactory binderFactory) {
            return caller;
        }
    }

    @BeforeEach
    void setUp() {
        userService = mock(UserService.class);
        userMapper = mock(UserMapper.class);
        passwordResetService = mock(PasswordResetService.class);

        caller = new User();
        caller.setId(CALLER_ID);

        mvc = MockMvcBuilders.standaloneSetup(new UserController(userService, userMapper, passwordResetService,
                        new DemoAccounts(List.of(DEMO_EMAIL))))
                .setControllerAdvice(new GlobalExceptionHandler())
                .setCustomArgumentResolvers(new PrincipalResolver())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(
                        new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)))
                .build();
    }

    @Test
    @DisplayName("the listing answers 200 and never exposes the password field")
    void listAnswers200() throws Exception {
        when(userService.getVisibleUsers(caller))
                .thenReturn(List.of(new UserDto(1, "a@example.test", "a", 3, "en", false)));

        mvc.perform(get("/users"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].email").value("a@example.test"))
                .andExpect(jsonPath("$[0].wipLimit").value(3))
                .andExpect(jsonPath("$[0].password").doesNotExist());
    }

    @Test
    @DisplayName("patching another account is a 403 NOT_ACCOUNT_OWNER, and the service is not called")
    void patchingAnotherAccountIs403() throws Exception {
        mvc.perform(patch("/users/" + OTHER_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"attacker@evil.test\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("NOT_ACCOUNT_OWNER"));

        verifyNoInteractions(userService);
    }

    @Test
    @DisplayName("an email in the patch body is dropped before the service, so an address cannot be taken over")
    void emailInThePatchBodyIsIgnored() throws Exception {
        when(userService.patchUser(any(), eq(CALLER_ID)))
                .thenReturn(new UserDto(CALLER_ID, "owner@example.test", "Renamed", null, "en", false));

        mvc.perform(patch("/users/" + CALLER_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"invited@example.test\",\"name\":\"Renamed\"}"))
                .andExpect(status().isOk());

        verify(userService).patchUser(new PatchUserRequest("Renamed", null, null), CALLER_ID);
    }

    @Test
    @DisplayName("a negative WIP limit or a blank name is a 400 VALIDATION_ERROR, and the service is not called")
    void invalidPatchBodiesAre400() throws Exception {
        for (String body : List.of("{\"wipLimit\":-1}", "{\"name\":\"   \"}", "{\"name\":\"ab\"}")) {
            mvc.perform(patch("/users/" + CALLER_ID)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        }

        verifyNoInteractions(userService);
    }

    @Test
    @DisplayName("a shared demo account cannot be deleted by a caller signed in to it")
    void aDemoAccountIsNotDeleted() throws Exception {
        caller.setEmail(DEMO_EMAIL);

        mvc.perform(delete("/users/" + CALLER_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"the-password\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("DEMO_ACCOUNT_LOCKED"));

        verify(userService, never()).deleteUser(any());
    }

    @Test
    @DisplayName("deleting another account is a 403, and deleting one's own is a 204")
    void deleteChecksOwnership() throws Exception {
        mvc.perform(delete("/users/" + OTHER_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"the-password\"}"))
                .andExpect(status().isForbidden());
        verify(userService, never()).deleteUser(any());

        mvc.perform(delete("/users/" + CALLER_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"the-password\"}"))
                .andExpect(status().isNoContent());
        verify(passwordResetService).requireCurrentPassword(caller, "the-password");
        verify(userService).deleteUser(CALLER_ID);
    }

    @Test
    @DisplayName("deleting an account needs its current password: a token alone, or a wrong password, deletes nothing")
    void deleteNeedsTheCurrentPassword() throws Exception {
        doThrow(new GlobalException(ExceptionIdentifier.WRONG_PASSWORD))
                .when(passwordResetService).requireCurrentPassword(caller, "not-the-password");

        mvc.perform(delete("/users/" + CALLER_ID))
                .andExpect(status().isBadRequest());
        mvc.perform(delete("/users/" + CALLER_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"  \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        mvc.perform(delete("/users/" + CALLER_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"not-the-password\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("WRONG_PASSWORD"));

        verify(userService, never()).deleteUser(any());
    }

    @Test
    @DisplayName("an unauthenticated caller is refused rather than treated as the owner")
    void nullPrincipalIsRefused() throws Exception {
        caller = null;

        mvc.perform(delete("/users/" + CALLER_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"the-password\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("NOT_ACCOUNT_OWNER"));
    }

    @Test
    @DisplayName("the WIP status answers a record, so a caller reads fields rather than a bare boolean")
    void wipStatusAnswersARecord() throws Exception {
        when(userService.getWipStatus(caller, CALLER_ID)).thenReturn(new WipStatusDto(CALLER_ID, 5, 5, false));

        mvc.perform(get("/users/" + CALLER_ID + "/wip-status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(CALLER_ID))
                .andExpect(jsonPath("$.wipLimit").value(5))
                .andExpect(jsonPath("$.assignedCount").value(5))
                .andExpect(jsonPath("$.withinLimit").value(false));
    }

    @Test
    @DisplayName("the WIP limit route reaches the service with the parsed body")
    void wipLimitRoute() throws Exception {
        when(userService.updateWipLimit(eq(caller), eq(CALLER_ID), eq(5)))
                .thenReturn(new UserDto(CALLER_ID, "a@example.test", "a", 5, "en", false));

        mvc.perform(patch("/users/" + CALLER_ID + "/wip-limit")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.wipLimit").value(5));
    }

    @Test
    @DisplayName("a null WIP limit clears it, which is how the team bench removes one")
    void nullWipLimitClearsIt() throws Exception {
        when(userService.updateWipLimit(eq(caller), eq(CALLER_ID), isNull()))
                .thenReturn(new UserDto(CALLER_ID, "a@example.test", "a", null, "en", false));

        mvc.perform(patch("/users/" + CALLER_ID + "/wip-limit")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("null"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.wipLimit").doesNotExist());
    }

    @Test
    @DisplayName("a missing user reaches the client as a 404")
    void missingUserIs404() throws Exception {
        when(userService.getUserById(caller, 404))
                .thenThrow(new GlobalException(ExceptionIdentifier.USER_NOT_FOUND));

        mvc.perform(get("/users/404"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("USER_NOT_FOUND"));
    }
}
