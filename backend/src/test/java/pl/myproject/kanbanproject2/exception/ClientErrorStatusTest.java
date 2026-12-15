package pl.myproject.kanbanproject2.exception;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.MalformedJwtException;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Validation;
import org.apache.tomcat.util.http.InvalidParameterException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ClientErrorStatusTest {
    record Body(String name, int size) {
    }

    @RestController
    @RequestMapping("/probe")
    static class ProbeController {

        @PostMapping
        public String accept(@RequestBody Body body) {
            return body.name();
        }

        @GetMapping("/{id}")
        public String byId(@PathVariable Integer id) {
            return String.valueOf(id);
        }

        @GetMapping("/search")
        public String search(@RequestParam String term) {
            return term;
        }

        @GetMapping("/query")
        public String query() {
            throw new InvalidParameterException("Invalid chunk starting at byte [0] and ending at byte [1] with a value of [=] ignored");
        }

        @PostMapping("/limit")
        public String limit(@RequestBody @jakarta.validation.constraints.PositiveOrZero Integer value) {
            return String.valueOf(value);
        }

        @PostMapping("/upload")
        public String upload(@RequestPart("file") MultipartFile file) {
            return file.getOriginalFilename();
        }

        @PostMapping("/library")
        public String library() {
            throw new IllegalArgumentException("password cannot be more than 72 bytes");
        }

        @PostMapping("/conflict")
        public String conflict() {
            throw new DataIntegrityViolationException(
                    "duplicate key value violates unique constraint \"users_email_key\": "
                            + "Key (email)=(taken@example.test) already exists");
        }
    }

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new ProbeController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(new ObjectMapper()))
                .build();
    }

    @Test
    @DisplayName("a body that is not JSON is 400, not 500")
    void unparseableBodyIs400() throws Exception {
        mvc.perform(post("/probe")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\\\"name\\\":\\\"x\\\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
    }

    @Test
    @DisplayName("a query string with a nameless parameter is 400, not 500")
    void namelessQueryParameterIs400() throws Exception {
        mvc.perform(get("/probe/query"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_REQUEST"));
    }

    @Test
    @DisplayName("an empty body on a route that requires one is 400")
    void missingBodyIs400() throws Exception {
        mvc.perform(post("/probe").contentType(MediaType.APPLICATION_JSON).content(""))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
    }

    @Test
    @DisplayName("a value of the wrong JSON type is 400")
    void wrongFieldTypeIs400() throws Exception {
        mvc.perform(post("/probe")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"x\",\"size\":\"not a number\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
    }

    @Test
    @DisplayName("the malformed-body message says nothing about the target type")
    void malformedBodyMessageLeaksNothing() throws Exception {
        var body = mvc.perform(post("/probe")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"x\",\"size\":\"not a number\"}"))
                .andReturn().getResponse().getContentAsString();

        assertThat(body)
                .doesNotContain("Body")
                .doesNotContain("size")
                .doesNotContain("com.fasterxml");
    }

    @Test
    @DisplayName("an IllegalArgumentException from a library is 400, and its message stays on the server")
    void aLibraryRefusalIsNotEchoed() throws Exception {
        String body = mvc.perform(post("/probe/library"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_REQUEST"))
                .andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain("72 bytes");
    }

    @Test
    @DisplayName("a path variable that will not convert is 400")
    void typeMismatchIs400() throws Exception {
        mvc.perform(get("/probe/abc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_REQUEST"));
    }

    @Test
    @DisplayName("a missing required parameter is 400 and names the parameter")
    void missingParameterIs400() throws Exception {
        mvc.perform(get("/probe/search"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MISSING_PARAMETER"))
                .andExpect(jsonPath("$.message").value("Required parameter is missing: term"));
    }

    @Test
    @DisplayName("the wrong method on a mapped path is 405")
    void wrongMethodIs405() throws Exception {
        mvc.perform(delete("/probe"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.code").value("METHOD_NOT_ALLOWED"));
    }

    @Test
    @DisplayName("a content type nothing can read is 415")
    void unsupportedMediaTypeIs415() throws Exception {
        mvc.perform(post("/probe").contentType(MediaType.TEXT_PLAIN).content("hello"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));
    }

    @Test
    @DisplayName("a constraint on a scalar body is 400 VALIDATION_ERROR, not the catch-all 500")
    void methodValidationIs400() throws Exception {
        mvc.perform(post("/probe/limit").contentType(MediaType.APPLICATION_JSON).content("-1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        mvc.perform(post("/probe/limit").contentType(MediaType.APPLICATION_JSON).content("0"))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("a write the database refuses is 409 DATA_CONFLICT and repeats none of the stored values")
    void dataIntegrityViolationIs409() throws Exception {
        var body = mvc.perform(post("/probe/conflict"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DATA_CONFLICT"))
                .andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain("taken@example.test").doesNotContain("users_email_key");
    }

    @Test
    @DisplayName("an unmapped API path is 404")
    void noResourceIs404() {
        var response = new GlobalExceptionHandler()
                .handleNoResource(new NoResourceFoundException(HttpMethod.GET, "/api/nope", "/api/nope"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(response.getBody().code()).isEqualTo("NOT_FOUND");
    }

    @Test
    @DisplayName("a path no controller maps is 404, the way it surfaces with static resources turned off")
    void noHandlerIs404() throws Exception {
        mvc.perform(delete("/probe/7/"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    @Test
    @DisplayName("an upload without its file part is 400")
    void missingPartIs400() throws Exception {
        mvc.perform(multipart("/probe/upload")
                        .file(new MockMultipartFile("other", "a.txt", "text/plain", new byte[]{1})))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MISSING_PARAMETER"));
    }

    @Test
    @DisplayName("an upload route sent something other than multipart is 400")
    void notMultipartIs400() throws Exception {
        mvc.perform(post("/probe/upload").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
    }

    @Test
    @DisplayName("an upload over the multipart limit is 413")
    void oversizedUploadIs413() {
        var response = new GlobalExceptionHandler()
                .handleUploadTooLarge(new MaxUploadSizeExceededException(10L * 1024 * 1024));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE);
        assertThat(response.getBody().code()).isEqualTo("PAYLOAD_TOO_LARGE");
    }

    @Test
    @DisplayName("an expired bearer token is 401, not the catch-all 500")
    void expiredJwtIs401() {
        var response = new GlobalExceptionHandler()
                .handleInvalidJwt(new ExpiredJwtException(null, null, "JWT expired"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(response.getBody().code()).isEqualTo("INVALID_CREDENTIALS");
    }

    @Test
    @DisplayName("a malformed bearer token is the same 401 and says nothing more")
    void malformedJwtIs401() {
        var response = new GlobalExceptionHandler()
                .handleInvalidJwt(new MalformedJwtException("not a JWT"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(response.getBody().code()).isEqualTo("INVALID_CREDENTIALS");
        assertThat(response.getBody().message()).doesNotContain("JWT").doesNotContain("malformed");
    }

    @Test
    @DisplayName("a violation on a handler parameter is 400 and reports the constraint")
    void constraintViolationIs400() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var violations = factory.getValidator().validate(new Constrained(""));
            var response = new GlobalExceptionHandler()
                    .handleConstraintViolation(new ConstraintViolationException(violations));

            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(response.getBody().code()).isEqualTo("VALIDATION_ERROR");
            assertThat(response.getBody().message()).contains("email");
        }
    }

    @Test
    @DisplayName("a constraint violation carrying no violations still answers 400 with a message")
    void emptyConstraintViolationIs400() {
        var response = new GlobalExceptionHandler()
                .handleConstraintViolation(new ConstraintViolationException("none", Set.of()));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody().message()).isEqualTo("The request is not valid");
    }

    record Constrained(@jakarta.validation.constraints.NotBlank String email) {
    }
}
