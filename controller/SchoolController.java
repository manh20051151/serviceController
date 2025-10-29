package iuh.fit.backend.controller;

import iuh.fit.backend.dto.request.ApiResponse;
import iuh.fit.backend.dto.request.SchoolDTO;
import iuh.fit.backend.entity.School;
import iuh.fit.backend.service.SchoolService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/schools")
@RequiredArgsConstructor
public class SchoolController {
    private final SchoolService schoolService;

    @PostMapping
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<School> createSchool(@RequestBody SchoolDTO schoolDTO) {
        School school = schoolService.createSchool(schoolDTO);
        return ApiResponse.<School>builder()
                .code(1000)
                .message("Trường học đã được tạo thành công")
                .result(school)
                .build();
    }

    @GetMapping
    public ApiResponse<List<School>> getAllSchools() {
        List<School> schools = schoolService.getAllSchools();
        return ApiResponse.<List<School>>builder()
                .code(1000)
                .message("Lấy danh sách trường học thành công")
                .result(schools)
                .build();
    }

    @GetMapping("/{id}")
    public ApiResponse<School> getSchoolById(@PathVariable Long id) {
        School school = schoolService.getSchoolById(id);
        return ApiResponse.<School>builder()
                .code(1000)
                .message("Lấy thông tin trường học thành công")
                .result(school)
                .build();
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<School> updateSchool(@PathVariable Long id, @RequestBody SchoolDTO schoolDTO) {
        School school = schoolService.updateSchool(id, schoolDTO);
        return ApiResponse.<School>builder()
                .code(1000)
                .message("Cập nhật trường học thành công")
                .result(school)
                .build();
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<Void> deleteSchool(@PathVariable Long id) {
        schoolService.deleteSchool(id);
        return ApiResponse.<Void>builder()
                .code(1000)
                .message("Xóa trường học thành công")
                .build();
    }
} 