package com.dolphin.service;

import com.dolphin.dto.classdto.ClassDetailsResponse;
import com.dolphin.dto.classdto.ClassResponse;
import com.dolphin.dto.classdto.CreateClassRequest;
import com.dolphin.dto.classdto.JoinClassResponse;
import com.dolphin.dto.classdto.StudentClassResponse;
import com.dolphin.dto.classdto.UpdateClassRequest;
import com.dolphin.exception.ConflictException;
import com.dolphin.exception.ForbiddenException;
import com.dolphin.exception.ResourceNotFoundException;
import com.dolphin.exception.TooManyAttemptsException;
import com.dolphin.mapper.ClassMapper;
import com.dolphin.model.ClassEntity;
import com.dolphin.repository.ClassDataRepository;
import com.dolphin.repository.ClassRepository;
import com.dolphin.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;

@Service
public class ClassService {

    private static final Logger log = LoggerFactory.getLogger(ClassService.class);
    private static final String INVALID_CLASS_CODE_MESSAGE = "Unable to join class with the provided code";
    private final ClassRepository classRepository;
    private final ClassDataRepository classDataRepository;
    private final UserRepository userRepository;
    private final ClassCodeGenerator classCodeGenerator;
    private final StudentProgressAssembler progressAssembler;
    private final ClassJoinRateLimiter classJoinRateLimiter;
    private final Clock clock;

    public ClassService(ClassRepository classRepository, ClassDataRepository classDataRepository,
            UserRepository userRepository, ClassCodeGenerator classCodeGenerator,
            StudentProgressAssembler progressAssembler, ClassJoinRateLimiter classJoinRateLimiter, Clock clock) {
        this.classRepository = classRepository;
        this.classDataRepository = classDataRepository;
        this.userRepository = userRepository;
        this.classCodeGenerator = classCodeGenerator;
        this.progressAssembler = progressAssembler;
        this.classJoinRateLimiter = classJoinRateLimiter;
        this.clock = clock;
    }

    /**
     * The owner is always the authenticated teacher; a client-supplied teacherId is
     * never accepted.
     */
    public synchronized ClassResponse createClass(String teacherId, CreateClassRequest request) {
        ClassEntity entity = ClassMapper.toEntity(request, teacherId, classCodeGenerator.generateUniqueCode(),
                Instant.now());
        ClassEntity saved = classRepository.save(entity);
        log.info("Teacher {} created class {} ({})", teacherId, saved.getId(), saved.getClassName());
        return ClassMapper.toResponse(saved, teacherName(teacherId));
    }

    public List<ClassResponse> listTeacherClasses(String teacherId) {
        String name = teacherName(teacherId);
        return classRepository.findByTeacherId(teacherId).stream()
                .map(c -> ClassMapper.toResponse(c, name))
                .toList();
    }

    public ClassDetailsResponse getClassDetails(String teacherId, String classId) {
        ClassEntity entity = requireOwnedClass(teacherId, classId);
        return new ClassDetailsResponse(
                ClassMapper.toResponse(entity, teacherName(teacherId)),
                progressAssembler.summarize(entity.getStudentIds(), List.of(entity)));
    }

    public ClassResponse updateClass(String teacherId, String classId, UpdateClassRequest request) {
        ClassEntity entity = requireOwnedClass(teacherId, classId);
        ClassMapper.applyUpdate(entity, request, Instant.now());
        ClassEntity saved = classRepository.save(entity);
        log.info("Teacher {} updated class {}", teacherId, classId);
        return ClassMapper.toResponse(saved, teacherName(teacherId));
    }

    /**
     * Students are unenrolled; their projects and LeetCode entries of this class
     * are kept as unassigned.
     */
    public synchronized void deleteClass(String teacherId, String classId) {
        requireOwnedClass(teacherId, classId);
        classDataRepository.deleteClass(classId);
        log.info("Teacher {} deleted class {}", teacherId, classId);
    }

    /**
     * Removes a student from one of the teacher's classes, deleting the student's
     * data of that class only. Their
     * other classes, data of other classes and account are untouched.
     */
    public synchronized void removeStudent(String teacherId, String classId, String studentId) {
        ClassEntity entity = requireOwnedClass(teacherId, classId);
        if (!entity.getStudentIds().contains(studentId)) {
            throw new ResourceNotFoundException("Student is not enrolled in this class");
        }
        classDataRepository.removeStudentFromClass(classId, studentId);
        log.info("Teacher {} removed student {} from class {}", teacherId, studentId, classId);
    }

    /**
     * A student leaves one of their classes; like removal, only their data of that
     * class is deleted.
     */
    public synchronized void leaveClass(String studentId, String classId) {
        ClassEntity entity = classRepository.findById(classId)
                .orElseThrow(() -> new ResourceNotFoundException("Class not found"));
        if (!entity.getStudentIds().contains(studentId)) {
            throw new ResourceNotFoundException("You are not enrolled in this class");
        }
        classDataRepository.removeStudentFromClass(classId, studentId);
        log.info("Student {} left class {}", studentId, classId);
    }

    /**
     * 403 unless the student is enrolled in the class (used before attaching a
     * project or entry to it).
     */
    void requireEnrolled(String studentId, String classId) {
        boolean enrolled = classRepository.findById(classId)
                .map(c -> c.getStudentIds().contains(studentId))
                .orElse(false);
        if (!enrolled) {
            throw new ForbiddenException("You can only add work to a class you have joined");
        }
    }

    /**
     * Unenrols a student from every class (used when the student's account is
     * deleted).
     */
    synchronized void removeStudentFromAllClasses(String studentId) {
        for (ClassEntity entity : classRepository.findByStudentId(studentId)) {
            entity.getStudentIds().remove(studentId);
            entity.setUpdatedAt(Instant.now());
            classRepository.save(entity);
        }
    }

    /**
     * Deletes every class a teacher owns (used when the teacher's account is
     * deleted).
     */
    synchronized void deleteClassesOfTeacher(String teacherId) {
        classRepository.findByTeacherId(teacherId).forEach(c -> classDataRepository.deleteClass(c.getId()));
    }

    /**
     * Rate-limited per student and source IP; enrollment is atomic in the repository so concurrent joins across
     * instances cannot overwrite each other.
     */
    public JoinClassResponse joinClass(String studentId, String classCode, String remoteAddress) {
        if (!classJoinRateLimiter.allow(studentId, remoteAddress)) {
            log.warn("Class join request throttled for student {}", studentId);
            throw new TooManyAttemptsException("Too many class join attempts. Please try again later.");
        }
        if (classCode == null || classCode.isBlank()) {
            throw new ResourceNotFoundException(INVALID_CLASS_CODE_MESSAGE);
        }
        ClassEntity entity = classRepository.findByClassCode(classCode)
                .orElseThrow(() -> new ResourceNotFoundException(INVALID_CLASS_CODE_MESSAGE));
        Instant now = clock.instant();
        if (!classRepository.enrollStudent(entity.getId(), studentId, now)) {
            throw new ConflictException("You are already enrolled in this class.");
        }
        entity.getStudentIds().add(studentId);
        entity.setUpdatedAt(now);
        log.info("Student {} joined class {}", studentId, entity.getId());
        return new JoinClassResponse("Successfully joined " + entity.getClassName(),
                ClassMapper.toStudentResponse(entity, teacherName(entity.getTeacherId())));
    }

    public List<StudentClassResponse> listStudentClasses(String studentId) {
        List<ClassEntity> classes = classRepository.findByStudentId(studentId);
        Map<String, String> teacherNames = progressAssembler.namesById(
                classes.stream().map(ClassEntity::getTeacherId).distinct().toList());
        return classes.stream()
                .map(c -> ClassMapper.toStudentResponse(c, teacherNames.get(c.getTeacherId())))
                .toList();
    }

    /**
     * Ownership check: 404 if the class does not exist, 403 if it belongs to
     * another teacher.
     */
    private ClassEntity requireOwnedClass(String teacherId, String classId) {
        ClassEntity entity = classRepository.findById(classId)
                .orElseThrow(() -> new ResourceNotFoundException("Class not found"));
        if (!entity.getTeacherId().equals(teacherId)) {
            throw new ForbiddenException("You are not allowed to access this class");
        }
        return entity;
    }

    private String teacherName(String teacherId) {
        return userRepository.findById(teacherId).map(u -> u.getName()).orElse(null);
    }
}
