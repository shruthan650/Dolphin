package com.dolphin;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ClassIntegrationTest extends IntegrationTestSupport {

    private final Map<String, Object> classRequest = Map.of(
            "className", "5th Semester CS-IoT", "semester", 5, "branch", "CS-IoT", "section", "A");

    @Test
    void teacherCreatesClassWithGeneratedCodeAndOwnId() throws Exception {
        Account teacher = createTeacher();
        mvc.perform(auth(withJson(post("/api/classes"), Map.of(
                        "className", "5th Semester CS-IoT", "semester", 5, "branch", "CS-IoT", "section", "A",
                        "teacherId", "someone-else", "classCode", "DOLPHIN-HACKED")), teacher))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.teacherId").value(teacher.id()))
                .andExpect(jsonPath("$.classCode", matchesPattern("DOLPHIN-[A-Z0-9]{8}")))
                .andExpect(jsonPath("$.studentCount").value(0));

        mvc.perform(auth(get("/api/classes/mine"), teacher))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)));
    }

    @Test
    void studentCannotCreateClass() throws Exception {
        mvc.perform(auth(withJson(post("/api/classes"), classRequest), registerStudent()))
                .andExpect(status().isForbidden());
    }

    @Test
    void invalidClassRequestIsRejected() throws Exception {
        mvc.perform(auth(withJson(post("/api/classes"), Map.of(
                        "className", "", "semester", 0, "branch", "", "section", "")), createTeacher()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.className").exists())
                .andExpect(jsonPath("$.errors.semester").exists());
    }

    @Test
    void studentJoinsClassAndTeacherSeesThem() throws Exception {
        Account teacher = createTeacher();
        JsonNode created = createClass(teacher);
        Account student = registerStudent();

        mvc.perform(auth(post("/api/classes/join/" + created.get("classCode").asText()), student))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.classInfo.id").value(created.get("id").asText()))
                .andExpect(jsonPath("$.classInfo.studentCount").value(1));

        mvc.perform(auth(get("/api/student/classes"), student))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)));

        mvc.perform(auth(get("/api/classes/" + created.get("id").asText()), teacher))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.students", hasSize(1)))
                .andExpect(jsonPath("$.students[0].id").value(student.id()));
    }

    @Test
    void classCodeIsCaseInsensitive() throws Exception {
        JsonNode created = createClass(createTeacher());
        mvc.perform(auth(post("/api/classes/join/" + created.get("classCode").asText().toLowerCase()),
                        registerStudent()))
                .andExpect(status().isOk());
    }

    @Test
    void invalidClassCodeReturnsGeneric404() throws Exception {
        mvc.perform(auth(post("/api/classes/join/DOLPHIN-NOPE0000"), registerStudent()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.message").value("Unable to join class with the provided code"));
    }

    @Test
    void invalidClassJoinAttemptsAreRateLimited() throws Exception {
        Account student = registerStudent();
        for (int i = 0; i < 10; i++) {
            mvc.perform(auth(post("/api/classes/join/DOLPHIN-BADCODE" + i), student)
                            .with(request -> {
                                request.setRemoteAddr("join-limit-" + student.id());
                                return request;
                            }))
                    .andExpect(status().isNotFound());
        }
        mvc.perform(auth(post("/api/classes/join/DOLPHIN-BADCODE99"), student)
                        .with(request -> {
                            request.setRemoteAddr("join-limit-" + student.id());
                            return request;
                        }))
                .andExpect(status().isTooManyRequests());
    }

    @Test
    void duplicateJoinReturns409() throws Exception {
        JsonNode created = createClass(createTeacher());
        Account student = registerStudent();
        String code = created.get("classCode").asText();
        joinClass(student, code);
        mvc.perform(auth(post("/api/classes/join/" + code), student))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("You are already enrolled in this class."));
        mvc.perform(auth(get("/api/student/classes"), student))
                .andExpect(jsonPath("$", hasSize(1)));
    }

    @Test
    void teacherCannotJoinClass() throws Exception {
        Account teacher = createTeacher();
        JsonNode created = createClass(teacher);
        mvc.perform(auth(post("/api/classes/join/" + created.get("classCode").asText()), teacher))
                .andExpect(status().isForbidden());
    }

    @Test
    void teacherCannotViewOrModifyAnotherTeachersClass() throws Exception {
        Account teacherA = createTeacher();
        Account teacherB = createTeacher();
        String classId = createClass(teacherB).get("id").asText();

        mvc.perform(auth(get("/api/classes/" + classId), teacherA)).andExpect(status().isForbidden());
        mvc.perform(auth(withJson(put("/api/classes/" + classId), classRequest), teacherA))
                .andExpect(status().isForbidden());
        mvc.perform(auth(delete("/api/classes/" + classId), teacherA)).andExpect(status().isForbidden());

        mvc.perform(auth(withJson(put("/api/classes/" + classId), Map.of(
                        "className", "Renamed", "semester", 6, "branch", "CS", "section", "B")), teacherB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.className").value("Renamed"));
    }

    @Test
    void ownerDeletesClass() throws Exception {
        Account teacher = createTeacher();
        String classId = createClass(teacher).get("id").asText();
        mvc.perform(auth(delete("/api/classes/" + classId), teacher)).andExpect(status().isNoContent());
        mvc.perform(auth(get("/api/classes/" + classId), teacher)).andExpect(status().isNotFound());
    }

    @Test
    void teacherRemovesStudentFromOwnClass() throws Exception {
        Account teacher = createTeacher();
        JsonNode created = createClass(teacher);
        Account student = registerStudent();
        joinClass(student, created.get("classCode").asText());
        String classId = created.get("id").asText();

        mvc.perform(auth(delete("/api/classes/" + classId + "/students/" + student.id()), teacher))
                .andExpect(status().isNoContent());
        mvc.perform(auth(get("/api/classes/" + classId), teacher))
                .andExpect(jsonPath("$.students", hasSize(0)));
    }

    @Test
    void spoofedForwardedHeadersCannotBypassClassJoinRateLimit() throws Exception {
        Account student = registerStudent();
        for (int i = 0; i < 10; i++) {
            mvc.perform(auth(post("/api/classes/join/DOLPHIN-SPOOF" + i), student)
                            .header("X-Forwarded-For", "198.51.100." + i)
                            .header("Forwarded", "for=198.51.100." + i)
                            .with(request -> {
                                request.setRemoteAddr("direct-join-ip");
                                return request;
                            }))
                    .andExpect(status().isNotFound());
        }
        mvc.perform(auth(post("/api/classes/join/DOLPHIN-SPOOF99"), student)
                        .header("X-Forwarded-For", "203.0.113.99")
                        .header("Forwarded", "for=203.0.113.99")
                        .with(request -> {
                            request.setRemoteAddr("direct-join-ip");
                            return request;
                        }))
                .andExpect(status().isTooManyRequests());
    }

    @Test
    void concurrentDuplicateClassJoinsAreHandledAtomically() throws Exception {
        JsonNode created = createClass(createTeacher());
        Account student = registerStudent();
        String code = created.get("classCode").asText();

        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(4);
        try {
            java.util.List<java.util.concurrent.Callable<Integer>> tasks = new java.util.ArrayList<>();
            for (int i = 0; i < 4; i++) {
                tasks.add(() -> mvc.perform(auth(post("/api/classes/join/" + code), student)
                                .with(request -> {
                                    request.setRemoteAddr("concurrent-join-" + student.id());
                                    return request;
                                }))
                        .andReturn().getResponse().getStatus());
            }
            java.util.List<Integer> statuses = new java.util.ArrayList<>();
            for (java.util.concurrent.Future<Integer> f : pool.invokeAll(tasks)) {
                statuses.add(f.get());
            }
            org.assertj.core.api.Assertions.assertThat(statuses.stream().filter(s -> s == 200).count()).isEqualTo(1);
            org.assertj.core.api.Assertions.assertThat(statuses.stream().filter(s -> s == 409).count()).isEqualTo(3);
        } finally {
            pool.shutdown();
        }
    }
}
