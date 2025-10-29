package iuh.fit.backend.controller;

import iuh.fit.backend.dto.request.ApiResponse;
import iuh.fit.backend.dto.request.TelegramBackupRequest;
import iuh.fit.backend.dto.response.TelegramBackupResponse;
import iuh.fit.backend.service.TelegramBackupService;
import jakarta.validation.Valid;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/backup")
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
@Slf4j
public class TelegramBackupController {
    
    TelegramBackupService backupService;
    
    /**
     * Lưu image data backup (Endpoint chính cho Python service)
     * POST /api/backup/save-image-data
     */
    @PostMapping("/save-image-data")
    public ResponseEntity<ApiResponse<TelegramBackupResponse>> saveImageData(
            @Valid @RequestBody TelegramBackupRequest request) {
        
        log.info("Nhận request lưu backup image với searchId: {}", request.getSearchId());
        
        try {
            TelegramBackupResponse response = backupService.saveImageBackup(request);
            
            return ResponseEntity.ok(ApiResponse.<TelegramBackupResponse>builder()
                    .code(1000)
                    .message("Lưu backup image thành công")
                    .result(response)
                    .build());
                    
        } catch (Exception e) {
            log.error("Lỗi khi lưu backup image", e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(ApiResponse.<TelegramBackupResponse>builder()
                            .code(5000)
                            .message("Lỗi server khi lưu backup: " + e.getMessage())
                            .build());
        }
    }
    
    /**
     * Lấy image data theo searchId (Endpoint chính cho Python service)
     * GET /api/backup/get-image-data/{searchId}
     */
    @GetMapping("/get-image-data/{searchId}")
    public ResponseEntity<ApiResponse<TelegramBackupResponse>> getImageData(
            @PathVariable String searchId) {
        
        log.info("Nhận request lấy backup image với searchId: {}", searchId);
        
        try {
            TelegramBackupResponse response = backupService.getImageBackup(searchId);
            
            if (response != null) {
                return ResponseEntity.ok(ApiResponse.<TelegramBackupResponse>builder()
                        .code(1000)
                        .message("Lấy backup image thành công")
                        .result(response)
                        .build());
            } else {
                return ResponseEntity.status(HttpStatus.NOT_FOUND)
                        .body(ApiResponse.<TelegramBackupResponse>builder()
                                .code(4004)
                                .message("Không tìm thấy backup với searchId: " + searchId)
                                .build());
            }
            
        } catch (Exception e) {
            log.error("Lỗi khi lấy backup image với searchId: {}", searchId, e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(ApiResponse.<TelegramBackupResponse>builder()
                            .code(5000)
                            .message("Lỗi server khi lấy backup: " + e.getMessage())
                            .build());
        }
    }
    
    /**
     * Kiểm tra xem searchId có tồn tại không
     * GET /api/backup/exists/{searchId}
     */
    @GetMapping("/exists/{searchId}")
    public ResponseEntity<ApiResponse<Boolean>> checkBackupExists(@PathVariable String searchId) {
        
        log.info("Kiểm tra tồn tại backup với searchId: {}", searchId);
        
        try {
            boolean exists = backupService.existsBySearchId(searchId);
            
            return ResponseEntity.ok(ApiResponse.<Boolean>builder()
                    .code(1000)
                    .message("Kiểm tra thành công")
                    .result(exists)
                    .build());
                    
        } catch (Exception e) {
            log.error("Lỗi khi kiểm tra backup với searchId: {}", searchId, e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(ApiResponse.<Boolean>builder()
                            .code(5000)
                            .message("Lỗi server: " + e.getMessage())
                            .build());
        }
    }
    
    /**
     * Lấy danh sách backup theo document ID
     * GET /api/backup/document/{documentId}
     */
    @GetMapping("/document/{documentId}")
    public ResponseEntity<ApiResponse<List<TelegramBackupResponse>>> getBackupsByDocument(
            @PathVariable String documentId) {
        
        log.info("Lấy danh sách backup cho document ID: {}", documentId);
        
        try {
            List<TelegramBackupResponse> backups = backupService.getBackupsByDocumentId(documentId);
            
            return ResponseEntity.ok(ApiResponse.<List<TelegramBackupResponse>>builder()
                    .code(1000)
                    .message("Lấy danh sách backup thành công")
                    .result(backups)
                    .build());
                    
        } catch (Exception e) {
            log.error("Lỗi khi lấy backup theo document ID: {}", documentId, e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(ApiResponse.<List<TelegramBackupResponse>>builder()
                            .code(5000)
                            .message("Lỗi server: " + e.getMessage())
                            .build());
        }
    }
    
    /**
     * Xóa backup theo searchId
     * DELETE /api/backup/{searchId}
     */
    @DeleteMapping("/{searchId}")
    public ResponseEntity<ApiResponse<Boolean>> deleteBackup(@PathVariable String searchId) {
        
        log.info("Xóa backup với searchId: {}", searchId);
        
        try {
            boolean deleted = backupService.deleteBackup(searchId);
            
            if (deleted) {
                return ResponseEntity.ok(ApiResponse.<Boolean>builder()
                        .code(1000)
                        .message("Xóa backup thành công")
                        .result(true)
                        .build());
            } else {
                return ResponseEntity.status(HttpStatus.NOT_FOUND)
                        .body(ApiResponse.<Boolean>builder()
                                .code(4004)
                                .message("Không tìm thấy backup để xóa")
                                .result(false)
                                .build());
            }
            
        } catch (Exception e) {
            log.error("Lỗi khi xóa backup với searchId: {}", searchId, e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(ApiResponse.<Boolean>builder()
                            .code(5000)
                            .message("Lỗi server: " + e.getMessage())
                            .build());
        }
    }
    
    /**
     * Lấy thống kê storage
     * GET /api/backup/stats
     */
    @GetMapping("/stats")
    public ResponseEntity<ApiResponse<TelegramBackupService.StorageStats>> getStorageStats() {
        
        log.info("Lấy thống kê storage backup");
        
        try {
            TelegramBackupService.StorageStats stats = backupService.getStorageStats();
            
            return ResponseEntity.ok(ApiResponse.<TelegramBackupService.StorageStats>builder()
                    .code(1000)
                    .message("Lấy thống kê thành công")
                    .result(stats)
                    .build());
                    
        } catch (Exception e) {
            log.error("Lỗi khi lấy thống kê storage", e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(ApiResponse.<TelegramBackupService.StorageStats>builder()
                            .code(5000)
                            .message("Lỗi server: " + e.getMessage())
                            .build());
        }
    }
    
    /**
     * Cleanup backup cũ
     * POST /api/backup/cleanup?days={days}
     */
    @PostMapping("/cleanup")
    public ResponseEntity<ApiResponse<Integer>> cleanupOldBackups(
            @RequestParam(defaultValue = "30") int days) {
        
        log.info("Cleanup backup cũ hơn {} ngày", days);
        
        try {
            int deletedCount = backupService.cleanupOldBackups(days);
            
            return ResponseEntity.ok(ApiResponse.<Integer>builder()
                    .code(1000)
                    .message(String.format("Cleanup thành công, đã xóa %d backup cũ", deletedCount))
                    .result(deletedCount)
                    .build());
                    
        } catch (Exception e) {
            log.error("Lỗi khi cleanup backup cũ", e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(ApiResponse.<Integer>builder()
                            .code(5000)
                            .message("Lỗi server khi cleanup: " + e.getMessage())
                            .build());
        }
    }
}