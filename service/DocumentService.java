package iuh.fit.backend.service;

import iuh.fit.backend.dto.request.DocumentDTO;
import iuh.fit.backend.dto.response.DocumentResponseDTO;
import iuh.fit.backend.entity.Category;
import iuh.fit.backend.entity.Document;
import iuh.fit.backend.entity.School;
import iuh.fit.backend.entity.User;
import iuh.fit.backend.enums.DocumentStatus;
import iuh.fit.backend.exception.AppException;
import iuh.fit.backend.exception.ErrorCode;
import iuh.fit.backend.mapper.DocumentMapper;
import iuh.fit.backend.repository.CategoryRepository;
import iuh.fit.backend.repository.DocumentRepository;
import iuh.fit.backend.repository.SchoolRepository;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import iuh.fit.backend.repository.UserRepository;
import jakarta.persistence.criteria.Predicate;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.*;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.retry.annotation.Backoff;
import org.springframework.retry.annotation.Retryable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;



@Slf4j
@Service
public class DocumentService {

    // Các loại file được phép với MIME types và extensions tương ứng
    private static final Set<String> ALLOWED_EXTENSIONS = new HashSet<>(Arrays.asList(
        "pdf", "doc", "docx", "ppt", "pptx", "xls", "xlsx", "txt", "rtf"
    ));
    
    private static final Set<String> ALLOWED_MIME_TYPES = new HashSet<>(Arrays.asList(
        "application/pdf",
        "application/msword",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "application/vnd.ms-powerpoint",
        "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "application/vnd.ms-excel",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "text/plain",
        "application/rtf"
    ));
    
    // Kích thước file tối đa: 50MB
    private static final long MAX_FILE_SIZE = 50 * 1024 * 1024; // 50MB tính bằng bytes

    @Autowired
    private DocumentRepository documentRepository;

    @Autowired
    private CategoryRepository categoryRepository;

    @Autowired
    private SchoolRepository schoolRepository;

    @Autowired
    private RestTemplate restTemplate;

    @Autowired
    private UserRepository userRepository;
    @Autowired
    private DocumentMapper documentMapper;

    @Autowired
    private PlatformTransactionManager transactionManager;


    @Value("${app.python-api.url:http://localhost:5005}")
    private String pythonApiUrl;

    /**
     * Kiểm tra tính hợp lệ của file được upload (loại file, kích thước và nội dung)
     */
    private void validateFile(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new AppException(ErrorCode.FILE_NOT_FOUND);
        }
        
        String originalFilename = file.getOriginalFilename();
        if (originalFilename == null || originalFilename.trim().isEmpty()) {
            throw new AppException(ErrorCode.INVALID_FILE_NAME);
        }
        
        // Kiểm tra kích thước file
        if (file.getSize() > MAX_FILE_SIZE) {
            log.error("Kích thước file quá lớn: {} bytes (tối đa: {} bytes)", file.getSize(), MAX_FILE_SIZE);
            throw new AppException(ErrorCode.FILE_TOO_LARGE);
        }
        
        // Trích xuất đuôi file
        String extension = "";
        int lastDotIndex = originalFilename.lastIndexOf(".");
        if (lastDotIndex > 0 && lastDotIndex < originalFilename.length() - 1) {
            extension = originalFilename.substring(lastDotIndex + 1).toLowerCase();
        }
        
        // Kiểm tra đuôi file hợp lệ
        if (extension.isEmpty() || !ALLOWED_EXTENSIONS.contains(extension)) {
            log.error("Đuôi file không hợp lệ: {} (chấp nhận: {})", extension, ALLOWED_EXTENSIONS);
            throw new AppException(ErrorCode.INVALID_FILE_TYPE);
        }
        
        // Kiểm tra MIME type
        String mimeType = file.getContentType();
        if (mimeType == null || !ALLOWED_MIME_TYPES.contains(mimeType)) {
            log.warn("MIME type nghi ngờ: {} cho đuôi file: {}", mimeType, extension);
            // Lưu ý: Vẫn cho phép nếu đuôi file hợp lệ, vì MIME type có thể bị giả mạo
        }
        
        log.info("Kiểm tra file thành công - Tên: {}, Kích thước: {} bytes, Loại: {}, Đuôi: {}", 
                originalFilename, file.getSize(), mimeType, extension);
    }
    
    /**
     * Trích xuất đuôi file từ tên file
     */
    private String extractFileExtension(String filename) {
        if (filename == null || filename.trim().isEmpty()) {
            return "";
        }
        
        int lastDotIndex = filename.lastIndexOf(".");
        if (lastDotIndex > 0 && lastDotIndex < filename.length() - 1) {
            return filename.substring(lastDotIndex + 1).toLowerCase();
        }
        
        return "";
    }

    @Retryable(
        value = ObjectOptimisticLockingFailureException.class,
        maxAttempts = 3,
        backoff = @Backoff(delay = 100)
    )
    public Document createDocument(
        DocumentDTO documentDTO,
        MultipartFile file,
        String userId,
        String authToken
    ) {
        TransactionTemplate transactionTemplate = new TransactionTemplate(
            transactionManager
        );
        transactionTemplate.setIsolationLevel(
            TransactionDefinition.ISOLATION_SERIALIZABLE
        );
        transactionTemplate.setPropagationBehavior(
            TransactionDefinition.PROPAGATION_REQUIRES_NEW
        );

        return transactionTemplate.execute(status -> {
            // Kiểm tra tính hợp lệ của file trước khi xử lý
            validateFile(file);
            
            // Tạo tên file duy nhất với UUID
            String originalFilename = file.getOriginalFilename();
            String extension = extractFileExtension(originalFilename);
            String uniqueFilename = UUID.randomUUID().toString() + "." + extension;

            Document document = new Document();
            document.setTitle(documentDTO.getTitle());
            document.setDescription(documentDTO.getDescription());
            document.setPrice(documentDTO.getPrice());
            document.setKeywords(documentDTO.getKeywords());
            document.setFileUrl(uniqueFilename);
            document.setFileName(originalFilename);
            document.setFileType(extension);

            // Lấy danh mục chính
            Category mainCategory = categoryRepository
                    .findById(documentDTO.getCategoryId())
                    .orElseThrow(() ->
                            new AppException(ErrorCode.CATEGORY_NOT_FOUND)
                    );
            document.setCategory(mainCategory);

            // Khởi tạo và thiết lập danh sách danh mục cha
            List<Category> parentCategories = new ArrayList<>();
            parentCategories.add(mainCategory); // Thêm danh mục chính vào danh sách

            // Thêm các danh mục cha của danh mục chính
            Category currentCategory = mainCategory;
            while (currentCategory.getParent() != null) {
                currentCategory = currentCategory.getParent();
                parentCategories.add(currentCategory);
            }

            User user = userRepository.findById(userId)
                    .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));
            document.setParentCategories(parentCategories);
            document.setUser(user);
            document.setStatus(DocumentStatus.PENDING);

            document = documentRepository.saveAndFlush(document);

            // Tải file lên Telegram
            uploadFileToTelegram(file, document.getId(), authToken, uniqueFilename);

            // Thiết lập trường học nếu có
            if (documentDTO.getSchoolId() != null) {
                document.setSchool(
                        schoolRepository
                                .findById(documentDTO.getSchoolId())
                                .orElseThrow(() ->
                                        new AppException(ErrorCode.SCHOOL_NOT_FOUND)
                                )
                );
            }

            return documentRepository.saveAndFlush(document);
        });
    }

    /**
     * Tải file lên Telegram thông qua Python API
     */
    private void uploadFileToTelegram(
        MultipartFile file,
        String documentId,
        String authToken,
        String uniqueFilename
    ) {
        try {
            log.info("Bắt đầu tải file lên Telegram - DocumentId: {}, Filename: {}", documentId, uniqueFilename);

            // Chuẩn bị dữ liệu request
            MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
            ByteArrayResource fileResource = new ByteArrayResource(
                file.getBytes()
            ) {
                @Override
                public String getFilename() {
                    return uniqueFilename;
                }
            };
            body.add("file", fileResource);
            body.add("caption", uniqueFilename);
            body.add("documentId", documentId);

            // Chuẩn bị HTTP headers
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.MULTIPART_FORM_DATA);
            headers.set("Authorization", authToken);

            // Tạo HTTP request entity
            HttpEntity<MultiValueMap<String, Object>> requestEntity =
                new HttpEntity<>(body, headers);

            // Gọi API Python để upload lên Telegram
            ResponseEntity<String> response = restTemplate.postForEntity(
                pythonApiUrl + "/upload-to-telegram",
                requestEntity,
                String.class
            );

            if (response.getStatusCode() == HttpStatus.OK) {
                log.info("Tải file lên Telegram thành công - DocumentId: {}", documentId);
                return;
            } else {
                log.error(
                    "Tải file lên Telegram thất bại. Trạng thái: {}",
                    response.getStatusCode()
                );
            }
        } catch (Exception e) {
            log.error("Lỗi khi tải file lên Telegram - DocumentId: {}, Lỗi: {}", documentId, e.getMessage(), e);
        }
    }

    @Transactional(readOnly = true)
    public List<Document> getDocumentsByUser(String userId) {
        return documentRepository.findByUser_Id(userId);
    }

    @Transactional(readOnly = true)
    public List<Document> getDocumentsByCategory(Long categoryId) {
        Category category = categoryRepository
            .findById(categoryId)
            .orElseThrow(() -> new AppException(ErrorCode.CATEGORY_NOT_FOUND));
        return documentRepository.findByCategoryId(categoryId);
    }

    @Transactional(readOnly = true)
    public List<Document> getDocumentsByKeyword(String keyword) {
        return documentRepository.findByKeyword(keyword);
    }

    @Transactional(readOnly = true)
    public Document getDocumentById(String id) {
        return documentRepository
            .findById(id)
            .orElseThrow(() -> new AppException(ErrorCode.DOCUMENT_NOT_FOUND));
    }

    @Transactional(readOnly = true)
    public DocumentResponseDTO getDocumentDTOById(String id) {
        // Load document kèm theo cả user và buyers để hiển thị đầy đủ thông tin
        Document document = documentRepository
            .findByIdWithUserAndBuyers(id)
            .orElseThrow(() -> new AppException(ErrorCode.DOCUMENT_NOT_FOUND));
        return documentMapper.toResponseDTO(document);
    }

    @Transactional(readOnly = true)
    public List<Document> getDocumentsByStatus(DocumentStatus status) {
        return documentRepository.findByStatusOrderByCreatedAtAsc(status);
    }

    @Transactional(readOnly = true)
    public Page<Document> getApprovedDocuments(
            String fileType,
            Long minPrice,
            Long maxPrice,
            Long schoolId,
            String sortBy,
            String sortDirection,
            int page,
            int size
    ) {
        Sort sort = Sort.by(
                Sort.Direction.fromString(sortDirection),
                sortBy
        );

        Pageable pageable = PageRequest.of(page, size, sort);

        Specification<Document> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();

            // Lọc theo trạng thái APPROVED
            predicates.add(cb.equal(root.get("status"), DocumentStatus.APPROVED));

            // Lọc theo loại file
            if (fileType != null && !fileType.isEmpty()) {
                predicates.add(cb.like(root.get("fileUrl"), "%" + fileType + "%"));
            }

            // Lọc theo khoảng giá
            if (minPrice != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("price"), minPrice));
            }
            if (maxPrice != null) {
                predicates.add(cb.lessThanOrEqualTo(root.get("price"), maxPrice));
            }

            // Lọc theo trường học
            if (schoolId != null) {
                predicates.add(cb.equal(root.get("school").get("id"), schoolId));
            }

            return cb.and(predicates.toArray(new Predicate[0]));
        };

        return documentRepository.findAll(spec, pageable);
    }

    /**
     * Lấy danh sách tài liệu đã duyệt trả về dạng DocumentResponseDTO (an toàn cho client)
     */
    @Transactional(readOnly = true)
    public Page<DocumentResponseDTO> getApprovedDocumentDTOs(
            String fileType,
            Long minPrice,
            Long maxPrice,
            Long schoolId,
            String sortBy,
            String sortDirection,
            int page,
            int size
    ) {
        // Sử dụng lại logic đã có để lấy Page<Document>
        Page<Document> documentPage = getApprovedDocuments(
                fileType, minPrice, maxPrice, schoolId, 
                sortBy, sortDirection, page, size
        );
        
        // Convert Document entities thành DocumentResponseDTO
        return documentPage.map(documentMapper::toResponseDTO);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Document updatePageCount(String documentId, Integer pageCount) {
        Document document = documentRepository.findById(documentId)
                .orElseThrow(() -> new AppException(ErrorCode.DOCUMENT_NOT_FOUND));
        document.setPageCount(pageCount);
        return documentRepository.saveAndFlush(document);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Document incrementViewCount(String documentId) {
        Document document = documentRepository.findById(documentId)
                .orElseThrow(() -> new AppException(ErrorCode.DOCUMENT_NOT_FOUND));
        document.setViewCount(document.getViewCount() + 1);
        return documentRepository.saveAndFlush(document);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Document incrementDownloadCount(String documentId) {
        Document document = documentRepository.findById(documentId)
                .orElseThrow(() -> new AppException(ErrorCode.DOCUMENT_NOT_FOUND));
        document.setDownloadCount(document.getDownloadCount() + 1);
        return documentRepository.saveAndFlush(document);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Document updateTelegramImageIds(String documentId, String telegramImageIds, String telegramImageSearchIds) {
        Document document = documentRepository.findById(documentId)
                .orElseThrow(() -> new AppException(ErrorCode.DOCUMENT_NOT_FOUND));
        
        if (telegramImageIds != null) {
            document.setTelegramImageIds(telegramImageIds);
        }
        
        if (telegramImageSearchIds != null) {
            document.setTelegramImageSearchIds(telegramImageSearchIds);
        }
        
        log.info("Updated document {} with Telegram image IDs: {} and search IDs: {}", 
                 documentId, telegramImageIds, telegramImageSearchIds);
        
        return documentRepository.saveAndFlush(document);
    }
}
