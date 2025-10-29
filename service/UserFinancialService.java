package iuh.fit.backend.service;

import iuh.fit.backend.dto.response.UserFinancialInfoDTO;
import iuh.fit.backend.entity.User;
import iuh.fit.backend.exception.AppException;
import iuh.fit.backend.exception.ErrorCode;
import iuh.fit.backend.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

@Slf4j
@Service
@RequiredArgsConstructor
public class UserFinancialService {
    
    private final UserRepository userRepository;
    
    @PersistenceContext
    private EntityManager entityManager;

    @Transactional(readOnly = true)
    public UserFinancialInfoDTO getUserFinancialInfo(String userId) {
        log.info("[DEBUG] Bắt đầu lấy thông tin tài chính cho user: {}", userId);
        
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));
        
        log.info("[DEBUG] Trước refresh - Balance: {}, Revenue: {}", user.getBalance(), user.getRevenue());
        
        // Force refresh from database to get latest data
        entityManager.refresh(user);
        
        log.info("[DEBUG] Sau refresh - Balance: {}, Revenue: {}", user.getBalance(), user.getRevenue());
        
        // Get fresh balance and revenue values - xử lý null safety
        Double currentBalance = user.getBalance() != null ? user.getBalance() : 0.0;
        Double currentRevenue = user.getRevenue() != null ? user.getRevenue() : 0.0;
        
        // Log cảnh báo nếu có giá trị null trong DB (dữ liệu cũ)
        if (user.getBalance() == null) {
            log.warn("User {} có balance = null trong DB, hiển thị = 0.0", userId);
        }
        if (user.getRevenue() == null) {
            log.warn("User {} có revenue = null trong DB, hiển thị = 0.0", userId);
        }

        log.info("Thông tin tài chính - User ID: {}, Số dư: {}, Doanh thu: {}", userId, currentBalance, currentRevenue);

        // Lấy thống kê tài liệu
        Long totalDocuments = userRepository.countTotalDocumentsByUserId(userId);
        Long approvedDocuments = userRepository.countApprovedDocumentsByUserId(userId);
        Long totalViews = userRepository.getTotalViewsByUserId(userId);
        Long totalDownloads = userRepository.getTotalDownloadsByUserId(userId);

        return UserFinancialInfoDTO.builder()
                .userId(user.getId())
                .fullName(user.getFullName())
                .email(user.getEmail())
                .balance(currentBalance)
                .revenue(currentRevenue)
                .totalDocuments(totalDocuments)
                .approvedDocuments(approvedDocuments)
                .totalViews(totalViews)
                .totalDownloads(totalDownloads)
                .build();
    }

    @Transactional
    public UserFinancialInfoDTO updateUserBalance(String userId, Double amount, String operation) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));

        // Chuẩn hóa số dư nếu đang null (dữ liệu cũ)
        Double currentBalance = user.getBalance() != null ? user.getBalance() : 0.0;
        if (user.getBalance() == null) {
            log.warn("Số dư (balance) của user {} đang null trong DB, tự động set = 0.0 trước khi cập nhật", userId);
            user.setBalance(0.0);
            currentBalance = 0.0;
        }
        
        switch (operation.toUpperCase()) {
            case "ADD":
                user.setBalance(currentBalance + amount);
                log.info("Cộng {} vào số dư user {}. Số dư mới: {}", amount, userId, user.getBalance());
                break;
            case "SUBTRACT":
                if (currentBalance < amount) {
                    throw new AppException(ErrorCode.INSUFFICIENT_BALANCE);
                }
                user.setBalance(currentBalance - amount);
                log.info("Trừ {} từ số dư user {}. Số dư mới: {}", amount, userId, user.getBalance());
                break;
            default:
                throw new AppException(ErrorCode.INVALID_OPERATION);
        }

        userRepository.saveAndFlush(user);
        entityManager.clear(); // Clear persistence context to force fresh read
        
        log.info("Đã commit cập nhật số dư. User: {}, Số dư mới: {}", userId, user.getBalance());
        return getUserFinancialInfo(userId);
    }

    @Transactional
    public UserFinancialInfoDTO updateUserRevenue(String userId, Double amount) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));

        // Chuẩn hóa doanh thu/số dư nếu đang null (dữ liệu cũ)
        Double currentRevenue = user.getRevenue() != null ? user.getRevenue() : 0.0;
        if (user.getRevenue() == null) {
            log.warn("Doanh thu (revenue) của user {} đang null trong DB, tự động set = 0.0 trước khi cập nhật", userId);
            user.setRevenue(0.0);
            currentRevenue = 0.0;
        }
        user.setRevenue(currentRevenue + amount);
//
//        // Cộng thêm vào số dư (doanh thu sẽ được chuyển vào số dư)
//        Double currentBalance = user.getBalance() != null ? user.getBalance() : 0.0;
//        if (user.getBalance() == null) {
//            log.warn("Số dư (balance) của user {} đang null trong DB, tự động set = 0.0 trước khi cộng doanh thu", userId);
//            user.setBalance(0.0);
//            currentBalance = 0.0;
//        }
//        user.setBalance(currentBalance + amount);

        log.info("Cộng {} vào doanh thu và số dư user {}. Doanh thu mới: {}, Số dư mới: {}", 
                amount, userId, user.getRevenue(), user.getBalance());

        // Lưu và flush ngay để đảm bảo data được commit vào DB
        userRepository.saveAndFlush(user);
        
        log.info("Đã commit cập nhật doanh thu. User: {}, Doanh thu mới: {}, Số dư mới: {}", 
                userId, user.getRevenue(), user.getBalance());
        
        // Lấy thống kê tài liệu trực tiếp
        Long totalDocuments = userRepository.countTotalDocumentsByUserId(userId);
        Long approvedDocuments = userRepository.countApprovedDocumentsByUserId(userId);
        Long totalViews = userRepository.getTotalViewsByUserId(userId);
        Long totalDownloads = userRepository.getTotalDownloadsByUserId(userId);
        
        // Trả về trực tiếp từ user object đã cập nhật thay vì gọi getUserFinancialInfo
        return UserFinancialInfoDTO.builder()
                .userId(user.getId())
                .fullName(user.getFullName())
                .email(user.getEmail())
                .balance(user.getBalance())
                .revenue(user.getRevenue())
                .totalDocuments(totalDocuments)
                .approvedDocuments(approvedDocuments)
                .totalViews(totalViews)
                .totalDownloads(totalDownloads)
                .build();
    }

    @Transactional
    public UserFinancialInfoDTO resetUserFinancials(String userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));

        user.setBalance(0.0);
        user.setRevenue(0.0);
        
        log.info("Đã reset thông tin tài chính cho user {} - Balance: 0.0, Revenue: 0.0", userId);
        
        userRepository.save(user);
        return getUserFinancialInfo(userId);
    }
}