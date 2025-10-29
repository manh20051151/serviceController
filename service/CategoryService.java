package iuh.fit.backend.service;

import com.github.slugify.Slugify;
import iuh.fit.backend.dto.request.CategoryCreateRequest;
import iuh.fit.backend.dto.response.CategoryResponse;
import iuh.fit.backend.entity.Category;
import iuh.fit.backend.exception.AppException;
import iuh.fit.backend.exception.ErrorCode;
import iuh.fit.backend.mapper.CategoryMapper;
import iuh.fit.backend.repository.CategoryRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class CategoryService {

    private final CategoryRepository categoryRepository;
    private final CategoryMapper categoryMapper;
    private final Slugify slugify;

    @Transactional
    public CategoryResponse createCategory(CategoryCreateRequest request) {
        // Kiểm tra tên danh mục đã tồn tại trong cùng parent chưa
        if (categoryRepository.existsByNameAndParentId(request.getName(), request.getParentId())) {
            throw new AppException(ErrorCode.INVALID_DATA);
        }

        Category category = categoryMapper.toCategory(request);
        
        // Xử lý parent và level
        if (request.getParentId() != null) {
            Category parent = categoryRepository.findById(request.getParentId())
                    .orElseThrow(() -> new AppException(ErrorCode.CATEGORY_NOT_FOUND));
            
            if (parent.getLevel() >= 3) {
                throw new AppException(ErrorCode.INVALID_DATA);
            }
            
            category.setParent(parent);
            category.setLevel(parent.getLevel() + 1);
        } else {
            category.setLevel(1);
        }

        // Tạo slug
        category.setSlug(slugify.slugify(request.getName()));

        return categoryMapper.toCategoryResponse(categoryRepository.save(category));
    }

    @Transactional
    public CategoryResponse updateCategory(Long id, CategoryCreateRequest request) {
        Category category = categoryRepository.findById(id)
                .orElseThrow(() -> new AppException(ErrorCode.CATEGORY_NOT_FOUND));

        // Kiểm tra tên mới có bị trùng không
        if (!category.getName().equals(request.getName()) &&
                categoryRepository.existsByNameAndParentId(request.getName(), request.getParentId())) {
            throw new AppException(ErrorCode.INVALID_DATA);
        }

        categoryMapper.updateCategory(category, request);
        
        // Cập nhật slug nếu tên thay đổi
        if (!category.getName().equals(request.getName())) {
            category.setSlug(slugify.slugify(request.getName()));
        }

        return categoryMapper.toCategoryResponse(categoryRepository.save(category));
    }

    @Transactional
    public void deleteCategory(Long id) {
        Category category = categoryRepository.findById(id)
                .orElseThrow(() -> new AppException(ErrorCode.CATEGORY_NOT_FOUND));
        
        category.setActive(false);
        categoryRepository.save(category);
    }

    public CategoryResponse getCategoryById(Long id) {
        return categoryMapper.toCategoryResponse(
                categoryRepository.findById(id)
                        .orElseThrow(() -> new AppException(ErrorCode.CATEGORY_NOT_FOUND))
        );
    }

    public CategoryResponse getCategoryBySlug(String slug) {
        return categoryMapper.toCategoryResponse(
                categoryRepository.findBySlug(slug)
                        .orElseThrow(() -> new AppException(ErrorCode.CATEGORY_NOT_FOUND))
        );
    }

    public List<CategoryResponse> getRootCategories() {
        return categoryRepository.findByParentIsNullAndActiveTrue()
                .stream()
                .map(categoryMapper::toCategoryResponse)
                .collect(Collectors.toList());
    }

    public List<CategoryResponse> getChildCategories(Long parentId) {
        return categoryRepository.findByParentIdAndActiveTrue(parentId)
                .stream()
                .map(categoryMapper::toCategoryResponse)
                .collect(Collectors.toList());
    }

    public List<CategoryResponse> getCategoriesByLevel(Integer level) {
        return categoryRepository.findByLevelAndActive(level)
                .stream()
                .map(categoryMapper::toCategoryResponse)
                .collect(Collectors.toList());
    }

    public List<CategoryResponse> getAllCategories() {
        return categoryRepository.findByActiveTrue()
                .stream()
                .map(categoryMapper::toCategoryResponse)
                .collect(Collectors.toList());
    }
} 