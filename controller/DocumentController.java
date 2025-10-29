package iuh.fit.backend.controller;

import iuh.fit.backend.dto.request.ApiResponse;
import iuh.fit.backend.dto.request.DocumentDTO;
import iuh.fit.backend.dto.response.DocumentResponseDTO;
import iuh.fit.backend.entity.Document;
import iuh.fit.backend.entity.User;
import iuh.fit.backend.enums.DocumentStatus;
import iuh.fit.backend.exception.AppException;
import iuh.fit.backend.exception.ErrorCode;
import iuh.fit.backend.repository.DocumentRepository;
import iuh.fit.backend.repository.UserRepository;
import iuh.fit.backend.service.DocumentService;
import iuh.fit.backend.service.DocumentPurchaseService;

import java.util.*;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.http.*;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.web.client.RestTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@Slf4j
@RestController
@RequestMapping("/api/documents")
public class DocumentController {

    @Autowired
    private DocumentRepository documentRepository;

    @Autowired
    private DocumentService documentService;
    
    @Autowired
    private DocumentPurchaseService documentPurchaseService;
    
    @Autowired
    private UserRepository userRepository;
    
    @Autowired
    private RestTemplate restTemplate;

    @Autowired
    private PlatformTransactionManager transactionManager;
    
    @Value("${app.python-api.url:http://localhost:5005}")
    private String pythonApiUrl;
    
    /**
     * Lấy thông tin người dùng hiện tại từ JWT token
     */
    private User getCurrentUser() {
        var context = SecurityContextHolder.getContext();
        String email = context.getAuthentication().getName();
        return userRepository.findByEmail(email)
                .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_EXISTED));
    }

    @PostMapping
    @PreAuthorize("hasRole('GUEST') or hasRole('ADMIN')")
    public ApiResponse<Document> createDocument(
        @RequestHeader("Authorization") String authHeader,
        @RequestParam("file") MultipartFile file,
        @RequestParam("title") String title,
        @RequestParam("description") String description,
        @RequestParam("categoryId") Long categoryId,
        @RequestParam("price") Long price,
        @RequestParam("keywords") List<String> keywords,
        @RequestParam(value = "schoolId", required = false) Long schoolId,
        @RequestParam("userId") String userId
    ) {
        log.info("Current user: {}", userId);
        DocumentDTO documentDTO = new DocumentDTO();
        documentDTO.setTitle(title);
        documentDTO.setDescription(description);
        documentDTO.setCategoryId(categoryId);
        documentDTO.setPrice(price);
        documentDTO.setSchoolId(schoolId);

        // Clean up keywords - remove quotes and brackets
        Set<String> cleanKeywords = keywords
            .stream()
            .map(k -> k.replaceAll("[\"\\[\\]]", "").trim())
            .collect(Collectors.toSet());
        documentDTO.setKeywords(cleanKeywords);

        int retryCount = 0;
        final int maxRetries = 2;

        while (retryCount < maxRetries) {
            try {
                Document document = documentService.createDocument(
                    documentDTO,
                    file,
                        userId,
                    authHeader
                );
                return ApiResponse.<Document>builder()
                    .code(1000)
                    .message("Tài liệu đã được tạo thành công")
                    .result(document)
                    .build();
            } catch (ObjectOptimisticLockingFailureException e) {
                retryCount++;
                if (retryCount == maxRetries) {
                    log.error(
                        "Failed to create document after {} retries",
                        maxRetries,
                        e
                    );
                    throw new AppException(ErrorCode.CONCURRENT_MODIFICATION);
                }
                try {
                    Thread.sleep(500);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
            }
        }
        throw new AppException(ErrorCode.SERVICE_UNAVAILABLE);
    }

    @GetMapping("/user/{userId}")
    public ApiResponse<List<Document>> getDocumentsByUser(
        @PathVariable String userId
    ) {
        List<Document> documents = documentService.getDocumentsByUser(userId);
        return ApiResponse.<List<Document>>builder()
            .code(1000)
            .message("Lấy danh sách tài liệu thành công")
            .result(documents)
            .build();
    }

    @GetMapping("/category/{categoryId}")
    public ApiResponse<List<Document>> getDocumentsByCategory(
        @PathVariable Long categoryId
    ) {
        List<Document> documents = documentService.getDocumentsByCategory(
            categoryId
        );
        return ApiResponse.<List<Document>>builder()
            .code(1000)
            .message("Lấy danh sách tài liệu theo danh mục thành công")
            .result(documents)
            .build();
    }

    @GetMapping("/search")
    public ApiResponse<List<Document>> searchDocuments(
        @RequestParam String keyword
    ) {
        List<Document> documents = documentService.getDocumentsByKeyword(
            keyword
        );
        return ApiResponse.<List<Document>>builder()
            .code(1000)
            .message("Tìm kiếm tài liệu thành công")
            .result(documents)
            .build();
    }

    @GetMapping("/all/{id}")
    public ApiResponse<DocumentResponseDTO> getDocument(@PathVariable String id) {
        DocumentResponseDTO documentDTO = documentService.getDocumentDTOById(id);
        return ApiResponse.<DocumentResponseDTO>builder()
            .code(1000)
            .message("Lấy thông tin tài liệu thành công")
            .result(documentDTO)
            .build();
    }

    @PatchMapping("/status/{documentId}")
    @Transactional
    public ResponseEntity<?> updateDocumentStatus(
        @PathVariable("documentId") String docId,
        @RequestBody Map<String, Object> request
    ) {
        try {
            log.info("Received update for documentId: {}", docId);
            log.info("Request body: {}", request);

            DocumentStatus status = DocumentStatus.valueOf(
                request.get("status").toString()
            );
            String duplicateFile = request.containsKey("duplicateFile")
                ? request.get("duplicateFile").toString()
                : null;

            log.info(
                "Updating document {} with status {} and duplicateFile {}",
                docId,
                status,
                duplicateFile
            );

            Document document = documentRepository
                .findById(docId)
                .orElseThrow(() ->
                    new AppException(ErrorCode.DOCUMENT_NOT_FOUND)
                );

            document.setStatus(status);
            document.setFileDuplicate(duplicateFile);


            // Sử dụng saveAndFlush thay vì chỉ save
            documentRepository.saveAndFlush(document);

            log.info(
                "Document updated - status: {}, fileDuplicate: {}",
                document.getStatus(),
                document.getFileDuplicate()
            );

            return ResponseEntity.ok().build();
        } catch (Exception e) {
            log.error("Error updating document status", e);
            throw new AppException(ErrorCode.SERVICE_UNAVAILABLE);
        }
    }

    @GetMapping("/status/{status}")
    public ApiResponse<List<Document>> getDocumentsByStatus(
        @PathVariable String status
    ) {
        try {
            DocumentStatus documentStatus = DocumentStatus.valueOf(
                status.toUpperCase()
            );
            List<Document> documents = documentService.getDocumentsByStatus(
                documentStatus
            );
            return ApiResponse.<List<Document>>builder()
                .code(1000)
                .message("Lấy danh sách tài liệu theo trạng thái thành công")
                .result(documents)
                .build();
        } catch (IllegalArgumentException e) {
            throw new AppException(ErrorCode.INVALID_STATUS);
        }
    }

    @GetMapping("/all/approved")
    public ApiResponse<Page<DocumentResponseDTO>> getApprovedDocuments(
            @RequestParam(required = false) String fileType,
            @RequestParam(required = false) Long minPrice,
            @RequestParam(required = false) Long maxPrice,
            @RequestParam(required = false) Long schoolId,
            @RequestParam(defaultValue = "createdAt") String sortBy,
            @RequestParam(defaultValue = "DESC") String sortDirection,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size
    ) {
        // Sử dụng method mới trả về Page<DocumentResponseDTO> thay vì Page<Document>
        Page<DocumentResponseDTO> documentPage = documentService.getApprovedDocumentDTOs(
                fileType,
                minPrice,
                maxPrice,
                schoolId,
                sortBy,
                sortDirection,
                page,
                size
        );

        return ApiResponse.<Page<DocumentResponseDTO>>builder()
                .code(1000)
                .message("Lấy danh sách tài liệu đã duyệt thành công")
                .result(documentPage)
                .build();
    }

    @PatchMapping("/{id}/page-count")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<Document> updatePageCount(
            @PathVariable String id,
            @RequestBody Map<String, Integer> request
    ) {
        Integer pageCount = request.get("pageCount");
        if (pageCount == null) {
            throw new AppException(ErrorCode.INVALID_PAGE_COUNT);
        }
        Document document = documentService.updatePageCount(id, pageCount);
        return ApiResponse.<Document>builder()
                .code(1000)
                .message("Cập nhật số trang thành công")
                .result(document)
                .build();
    }

    @PostMapping("/{id}/view")
    public ApiResponse<Document> incrementViewCount(@PathVariable String id) {
        Document document = documentService.incrementViewCount(id);
        return ApiResponse.<Document>builder()
                .code(1000)
                .message("Cập nhật lượt xem thành công")
                .result(document)
                .build();
    }

    @PostMapping("/{id}/download")
    public ApiResponse<Document> incrementDownloadCount(@PathVariable String id) {
        Document document = documentService.incrementDownloadCount(id);
        return ApiResponse.<Document>builder()
                .code(1000)
                .message("Cập nhật lượt tải thành công")
                .result(document)
                .build();
    }

    @PatchMapping("/telegram-images/{id}")
    public ApiResponse<DocumentResponseDTO> updateTelegramImageIds(
            @PathVariable String id,
            @RequestBody Map<String, String> request
    ) {
        String telegramImageIds = request.get("telegramImageIds");
        String telegramImageSearchIds = request.get("telegramImageSearchIds");
        
        if (telegramImageIds == null && telegramImageSearchIds == null) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }
        
        documentService.updateTelegramImageIds(id, telegramImageIds, telegramImageSearchIds);
        DocumentResponseDTO documentDTO = documentService.getDocumentDTOById(id);
        return ApiResponse.<DocumentResponseDTO>builder()
                .code(1000)
                .message("Cập nhật thông tin ảnh Telegram thành công")
                .result(documentDTO)
                .build();
    }
    
    /**
     * Kiểm tra xem người dùng hiện tại đã mua tài liệu này chưa
     * API này được gọi khi người dùng xem chi tiết tài liệu để hiển thị nút mua/đã mua
     * 
     * @param id ID tài liệu cần kiểm tra
     * @return true nếu đã mua, false nếu chưa mua
     */
    @GetMapping("/{id}/purchase-status")
    @PreAuthorize("hasRole('USER') or hasRole('GUEST') or hasRole('ADMIN')")
    public ApiResponse<Boolean> checkDocumentPurchaseStatus(@PathVariable String id) {
        
        User currentUser = getCurrentUser();
        log.info("Kiểm tra trạng thái mua tài liệu - User: {}, Document: {}", 
                currentUser.getId(), id);
        
        boolean hasPurchased = documentPurchaseService.hasUserPurchasedDocument(
                currentUser.getId(), id);
        
        return ApiResponse.<Boolean>builder()
                .code(1000)
                .message(hasPurchased ? "Người dùng đã mua tài liệu này" : "Người dùng chưa mua tài liệu này")
                .result(hasPurchased)
                .build();
    }
    
    /**
     * Tải file tài liệu thông qua Document ID
     * Gọi API Python để lấy file từ Telegram bằng fileName làm caption
     * 
     * @param id ID của tài liệu cần tải
     * @return File content hoặc lỗi nếu không thể tải
     */
    @GetMapping("/all/{id}/download")
//    @PreAuthorize("hasRole('USER') or hasRole('GUEST') or hasRole('ADMIN')")
    public ResponseEntity<?> downloadDocument(@PathVariable String id) {
        log.info("Đầu gọi API tải tài liệu - Document ID: {}", id);
        
        try {
            // Lấy thông tin tài liệu từ database
            Document document = documentRepository.findById(id)
                    .orElseThrow(() -> {
                        log.error("Không tìm thấy tài liệu với ID: {}", id);
                        return new AppException(ErrorCode.DOCUMENT_NOT_FOUND);
                    });
            
            // Kiểm tra trạng thái tài liệu (chỉ cho phép tải tài liệu đã duyệt)
            if (document.getStatus() != DocumentStatus.APPROVED) {
                log.warn("Tài liệu chưa được phê duyệt - Document ID: {}, Status: {}", id, document.getStatus());
                return ResponseEntity.status(HttpStatus.FORBIDDEN)
                        .body(ApiResponse.<String>builder()
                                .code(9001)
                                .message("Tài liệu chưa được phê duyệt, không thể tải")
                                .result(null)
                                .build());
            }
            
            // Kiểm tra quyền tải tài liệu (có thể thêm logic kiểm tra đã mua hoặc là tác giả)
//            User currentUser = getCurrentUser();
//            boolean isOwner = document.getUser().getId().equals(currentUser.getId());
//            boolean hasPurchased = documentPurchaseService.hasUserPurchasedDocument(currentUser.getId(), id);
//
//            if (!isOwner && !hasPurchased) {
//                log.warn("Người dùng chưa mua tài liệu - User: {}, Document: {}", currentUser.getId(), id);
//                return ResponseEntity.status(HttpStatus.FORBIDDEN)
//                        .body(ApiResponse.<String>builder()
//                                .code(9002)
//                                .message("Bạn cần mua tài liệu trước khi tải về")
//                                .result(null)
//                                .build());
//            }
            
            // Lấy fileName để làm caption gọi đến Python API
            String fileName = document.getFileUrl();
            if (fileName == null || fileName.trim().isEmpty()) {
                log.error("Tài liệu không có fileName - Document ID: {}", id);
                return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                        .body(ApiResponse.<String>builder()
                                .code(9003)
                                .message("Tài liệu không có thông tin file, không thể tải")
                                .result(null)
                                .build());
            }
            
            log.info("Gọi API Python để tải file - Caption: {}", fileName);
            
            // Gọi API Python để tải file từ Telegram
            String downloadUrl = pythonApiUrl + "/telegram/download-by-caption?caption=" + fileName;
            
            // Thực hiện HTTP GET request đến Python API
            ResponseEntity<byte[]> pythonResponse = restTemplate.exchange(
                    downloadUrl,
                    HttpMethod.GET,
                    null,
                    byte[].class
            );
            
            if (pythonResponse.getStatusCode() == HttpStatus.OK && pythonResponse.getBody() != null) {
                log.info("Tải file thành công - Document ID: {}, File size: {} bytes", 
                        id, pythonResponse.getBody().length);
                
                // Cập nhật lượt tải trong database
                documentService.incrementDownloadCount(id);
                
                // Trả về file cho client
                return ResponseEntity.ok()
                        .contentType(MediaType.APPLICATION_OCTET_STREAM)
                        .header(HttpHeaders.CONTENT_DISPOSITION, 
                               "attachment; filename=\"" + fileName + "\"")
                        .body(pythonResponse.getBody());
                        
            } else {
                log.error("Python API trả về lỗi - Status: {}, Document ID: {}", 
                         pythonResponse.getStatusCode(), id);
                return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                        .body(ApiResponse.<String>builder()
                                .code(9004)
                                .message("Không thể tải file từ hệ thống lưu trữ")
                                .result(null)
                                .build());
            }
            
        } catch (Exception e) {
            log.error("Lỗi khi tải tài liệu - Document ID: {}, Error: {}", id, e.getMessage(), e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(ApiResponse.<String>builder()
                            .code(9005)
                            .message("Lỗi hệ thống khi tải tài liệu: " + e.getMessage())
                            .result(null)
                            .build());
        }
    }
}
