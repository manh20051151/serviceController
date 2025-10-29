package iuh.fit.backend.controller;

import iuh.fit.backend.dto.request.ApiResponse;
import iuh.fit.backend.dto.request.CategoryCreateRequest;
import iuh.fit.backend.dto.response.CategoryResponse;
import iuh.fit.backend.service.CategoryService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/categories")
@RequiredArgsConstructor
public class CategoryController {

    private final CategoryService categoryService;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<CategoryResponse> createCategory(@RequestBody @Valid CategoryCreateRequest request) {
        return ApiResponse.<CategoryResponse>builder()
                .code(1000)
                .message("Tạo danh mục thành công")
                .result(categoryService.createCategory(request))
                .build();
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<CategoryResponse> updateCategory(@PathVariable Long id, @RequestBody @Valid CategoryCreateRequest request) {
        return ApiResponse.<CategoryResponse>builder()
                .code(1000)
                .message("Cập nhật danh mục thành công")
                .result(categoryService.updateCategory(id, request))
                .build();
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<Void> deleteCategory(@PathVariable Long id) {
        categoryService.deleteCategory(id);
        return ApiResponse.<Void>builder()
                .code(1000)
                .message("Xóa danh mục thành công")
                .build();
    }

    @GetMapping("/{id}")
    public ApiResponse<CategoryResponse> getCategoryById(@PathVariable Long id) {
        return ApiResponse.<CategoryResponse>builder()
                .code(1000)
                .result(categoryService.getCategoryById(id))
                .build();
    }

    @GetMapping("/slug/{slug}")
    public ApiResponse<CategoryResponse> getCategoryBySlug(@PathVariable String slug) {
        return ApiResponse.<CategoryResponse>builder()
                .code(1000)
                .result(categoryService.getCategoryBySlug(slug))
                .build();
    }

    @GetMapping("/root")
    public ApiResponse<List<CategoryResponse>> getRootCategories() {
        return ApiResponse.<List<CategoryResponse>>builder()
                .code(1000)
                .result(categoryService.getRootCategories())
                .build();
    }

    @GetMapping("/children/{parentId}")
    public ApiResponse<List<CategoryResponse>> getChildCategories(@PathVariable Long parentId) {
        return ApiResponse.<List<CategoryResponse>>builder()
                .code(1000)
                .result(categoryService.getChildCategories(parentId))
                .build();
    }

    @GetMapping("/level/{level}")
    public ApiResponse<List<CategoryResponse>> getCategoriesByLevel(@PathVariable Integer level) {
        return ApiResponse.<List<CategoryResponse>>builder()
                .code(1000)
                .result(categoryService.getCategoriesByLevel(level))
                .build();
    }

    @GetMapping("/all")
    public ApiResponse<List<CategoryResponse>> getAllCategories() {
        return ApiResponse.<List<CategoryResponse>>builder()
                .code(1000)
                .result(categoryService.getAllCategories())
                .build();
    }
} 