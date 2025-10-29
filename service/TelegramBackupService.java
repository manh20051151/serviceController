package iuh.fit.backend.service;

import iuh.fit.backend.dto.request.TelegramBackupRequest;
import iuh.fit.backend.dto.response.TelegramBackupResponse;
import iuh.fit.backend.entity.Document;
import iuh.fit.backend.entity.TelegramImageBackup;
import iuh.fit.backend.repository.DocumentRepository;
import iuh.fit.backend.repository.TelegramImageBackupRepository;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
@Slf4j
public class TelegramBackupService {
    
    TelegramImageBackupRepository backupRepository;
    DocumentRepository documentRepository;
    
    /**
     * Lưu image data backup
     */
    @Transactional
    public TelegramBackupResponse saveImageBackup(TelegramBackupRequest request) {
        log.info("Bắt đầu lưu backup image với searchId: {}", request.getSearchId());
        
        try {
            // Kiểm tra xem searchId đã tồn tại chưa
            if (backupRepository.existsBySearchId(request.getSearchId())) {
                log.warn("SearchId {} đã tồn tại, bỏ qua việc lưu backup", request.getSearchId());
                // Trả về backup đã có
                Optional<TelegramImageBackup> existing = backupRepository.findBySearchId(request.getSearchId());
                return existing.map(this::convertToResponse).orElse(null);
            }
            
            // Tạo entity mới
            TelegramImageBackup backup = TelegramImageBackup.builder()
                    .searchId(request.getSearchId())
                    .imageData(request.getImageData())
                    .metadata(request.getMetadata())
                    .fileSize(request.getFileSize())
                    .originalFilename(request.getOriginalFilename())
                    .mimeType(request.getMimeType())
                    .telegramFileId(request.getTelegramFileId())
                    .createdAt(LocalDateTime.now())
                    .build();
            
            // Liên kết với document nếu có
            if (request.getDocumentId() != null) {
                Optional<Document> document = documentRepository.findById(request.getDocumentId());
                if (document.isPresent()) {
                    backup.setDocument(document.get());
                    log.info("Liên kết backup với document ID: {}", request.getDocumentId());
                } else {
                    log.warn("Không tìm thấy document với ID: {}", request.getDocumentId());
                }
            }
            
            // Lưu vào database
            TelegramImageBackup savedBackup = backupRepository.save(backup);
            log.info("Đã lưu backup thành công với ID: {}, searchId: {}", 
                    savedBackup.getId(), savedBackup.getSearchId());
            
            return convertToResponse(savedBackup);
            
        } catch (Exception e) {
            log.error("Lỗi khi lưu backup image với searchId: {}", request.getSearchId(), e);
            throw new RuntimeException("Không thể lưu backup image: " + e.getMessage());
        }
    }
    
    /**
     * Lấy image data theo searchId
     */
    @Transactional(readOnly = true)
    public TelegramBackupResponse getImageBackup(String searchId) {
        log.info("Tìm kiếm backup với searchId: {}", searchId);
        
        Optional<TelegramImageBackup> backup = backupRepository.findBySearchId(searchId);
        
        if (backup.isPresent()) {
            log.info("Tìm thấy backup với searchId: {}", searchId);
            return convertToResponse(backup.get());
        } else {
            log.warn("Không tìm thấy backup với searchId: {}", searchId);
            return null;
        }
    }
    
    /**
     * Lấy danh sách backup theo document ID
     */
    @Transactional(readOnly = true)
    public List<TelegramBackupResponse> getBackupsByDocumentId(String documentId) {
        log.info("Tìm kiếm backup cho document ID: {}", documentId);
        
        List<TelegramImageBackup> backups = backupRepository.findByDocumentId(documentId);
        
        return backups.stream()
                .map(this::convertToResponse)
                .collect(Collectors.toList());
    }
    
    /**
     * Kiểm tra xem searchId đã tồn tại chưa
     */
    @Transactional(readOnly = true)
    public boolean existsBySearchId(String searchId) {
        return backupRepository.existsBySearchId(searchId);
    }
    
    /**
     * Xóa backup theo searchId
     */
    @Transactional
    public boolean deleteBackup(String searchId) {
        log.info("Xóa backup với searchId: {}", searchId);
        
        Optional<TelegramImageBackup> backup = backupRepository.findBySearchId(searchId);
        
        if (backup.isPresent()) {
            backupRepository.delete(backup.get());
            log.info("Đã xóa backup thành công với searchId: {}", searchId);
            return true;
        } else {
            log.warn("Không tìm thấy backup để xóa với searchId: {}", searchId);
            return false;
        }
    }
    
    /**
     * Lấy thống kê storage
     */
    @Transactional(readOnly = true)
    public StorageStats getStorageStats() {
        Long totalCount = backupRepository.countAllBackups();
        Long totalSize = backupRepository.getTotalStorageUsed();
        
        return StorageStats.builder()
                .totalBackups(totalCount)
                .totalStorageBytes(totalSize)
                .totalStorageMB(totalSize / (1024.0 * 1024.0))
                .build();
    }
    
    /**
     * Cleanup backup cũ
     */
    @Transactional
    public int cleanupOldBackups(int daysToKeep) {
        log.info("Bắt đầu cleanup backup cũ hơn {} ngày", daysToKeep);
        
        LocalDateTime cutoffDate = LocalDateTime.now().minusDays(daysToKeep);
        
        // Tìm các backup cần xóa
        List<TelegramImageBackup> oldBackups = backupRepository.findByCreatedAtBetween(
                LocalDateTime.of(2000, 1, 1, 0, 0), cutoffDate);
        
        int count = oldBackups.size();
        
        if (count > 0) {
            backupRepository.deleteAll(oldBackups);
            log.info("Đã xóa {} backup cũ", count);
        } else {
            log.info("Không có backup cũ nào để xóa");
        }
        
        return count;
    }
    
    /**
     * Convert entity sang response DTO
     */
    private TelegramBackupResponse convertToResponse(TelegramImageBackup backup) {
        return TelegramBackupResponse.builder()
                .id(backup.getId())
                .searchId(backup.getSearchId())
                .imageData(backup.getImageData())
                .metadata(backup.getMetadata())
                .fileSize(backup.getFileSize())
                .createdAt(backup.getCreatedAt())
                .documentId(backup.getDocument() != null ? backup.getDocument().getId() : null)
                .originalFilename(backup.getOriginalFilename())
                .mimeType(backup.getMimeType())
                .telegramFileId(backup.getTelegramFileId())
                .build();
    }
    
    /**
     * DTO cho storage statistics
     */
    @lombok.Data
    @lombok.Builder
    public static class StorageStats {
        private Long totalBackups;
        private Long totalStorageBytes;
        private Double totalStorageMB;
    }
}