package iuh.fit.backend.controller;

import iuh.fit.backend.dto.request.ApiResponse;
import iuh.fit.backend.dto.request.DocumentPurchaseRequest;
import iuh.fit.backend.dto.request.WalletPurchaseRequest;
import iuh.fit.backend.dto.response.DocumentPurchaseResponse;
import iuh.fit.backend.entity.DocumentPurchase;
import iuh.fit.backend.entity.User;
import iuh.fit.backend.exception.AppException;
import iuh.fit.backend.exception.ErrorCode;
import iuh.fit.backend.repository.UserRepository;
import iuh.fit.backend.service.DocumentPurchaseService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

/**
 * Controller xử lý các API liên quan đến mua tài liệu
 */
@Slf4j
@RestController
@RequestMapping("/api/document-purchases")
@RequiredArgsConstructor
public class DocumentPurchaseController {

    private final DocumentPurchaseService documentPurchaseService;
    private final UserRepository userRepository;
    
    /**
     * Lấy thông tin người dùng hiện tại từ JWT token
     */
    private User getCurrentUser() {
        var context = SecurityContextHolder.getContext();
        String email = context.getAuthentication().getName();
        return userRepository.findByEmail(email)
                .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_EXISTED));
    }

    /**
     * API mua tài liệu
     * 
     * @param request Thông tin yêu cầu mua tài liệu
     * @return Kết quả giao dịch mua
     */
    @PostMapping("/purchase")
    @PreAuthorize("hasRole('USER') or hasRole('GUEST') or hasRole('ADMIN')")
    public ResponseEntity<ApiResponse<DocumentPurchaseResponse>> purchaseDocument(
            @Valid @RequestBody DocumentPurchaseRequest request) {
        
        User currentUser = getCurrentUser();
        log.info("API mua tài liệu được gọi - User: {}, Document: {}", 
                currentUser.getId(), request.getDocumentId());
        
        try {
            DocumentPurchaseResponse response = documentPurchaseService.purchaseDocument(request, currentUser);
            
            log.info("Mua tài liệu thành công - User: {}, Document: {}, Transaction: {}", 
                    currentUser.getId(), request.getDocumentId(), response.getTransactionId());
            
            return ResponseEntity.ok(ApiResponse.<DocumentPurchaseResponse>builder()
                    .result(response)
                    .message("Mua tài liệu thành công!")
                    .build());
                    
        } catch (Exception e) {
            log.error("Lỗi khi mua tài liệu - User: {}, Document: {}, Error: {}", 
                    currentUser.getId(), request.getDocumentId(), e.getMessage(), e);
            throw e; // Re-throw để GlobalExceptionHandler xử lý
        }
    }

    /**
     * Kiểm tra xem người dùng đã mua tài liệu chưa
     * 
     * @param documentId ID tài liệu cần kiểm tra
     * @return True nếu đã mua, false nếu chưa mua
     */
    @GetMapping("/check/{documentId}")
    @PreAuthorize("hasRole('USER') or hasRole('GUEST') or hasRole('ADMIN')")
    public ResponseEntity<ApiResponse<Boolean>> checkPurchaseStatus(
            @PathVariable String documentId) {
        
        User currentUser = getCurrentUser();
        log.info("Kiểm tra trạng thái mua tài liệu - User: {}, Document: {}", 
                currentUser.getId(), documentId);
        
        boolean hasPurchased = documentPurchaseService.hasUserPurchasedDocument(currentUser.getId(), documentId);
        
        return ResponseEntity.ok(ApiResponse.<Boolean>builder()
                .result(hasPurchased)
                .message(hasPurchased ? "Đã mua tài liệu" : "Chưa mua tài liệu")
                .build());
    }

    /**
     * Lấy danh sách tài liệu đã mua của người dùng
     * 
     * @param page Số trang (bắt đầu từ 0)
     * @param size Số lượng item mỗi trang
     * @return Danh sách tài liệu đã mua
     */
    @GetMapping("/my-purchases")
    @PreAuthorize("hasRole('USER') or hasRole('GUEST') or hasRole('ADMIN')")
    public ResponseEntity<ApiResponse<Page<DocumentPurchase>>> getMyPurchases(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size) {
        
        User currentUser = getCurrentUser();
        log.info("Lấy danh sách tài liệu đã mua - User: {}, Page: {}, Size: {}", 
                currentUser.getId(), page, size);
        
        Pageable pageable = PageRequest.of(page, size);
        Page<DocumentPurchase> purchases = documentPurchaseService.getPurchasedDocuments(currentUser.getId(), pageable);
        
        return ResponseEntity.ok(ApiResponse.<Page<DocumentPurchase>>builder()
                .result(purchases)
                .message("Lấy danh sách tài liệu đã mua thành công")
                .build());
    }

    /**
     * Lấy danh sách tài liệu đã bán của người dùng
     * 
     * @param page Số trang (bắt đầu từ 0)
     * @param size Số lượng item mỗi trang
     * @return Danh sách tài liệu đã bán
     */
    @GetMapping("/my-sales")
    @PreAuthorize("hasRole('USER') or hasRole('GUEST') or hasRole('ADMIN')")
    public ResponseEntity<ApiResponse<Page<DocumentPurchase>>> getMySales(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size) {
        
        User currentUser = getCurrentUser();
        log.info("Lấy danh sách tài liệu đã bán - User: {}, Page: {}, Size: {}", 
                currentUser.getId(), page, size);
        
        Pageable pageable = PageRequest.of(page, size);
        Page<DocumentPurchase> sales = documentPurchaseService.getSoldDocuments(currentUser.getId(), pageable);
        
        return ResponseEntity.ok(ApiResponse.<Page<DocumentPurchase>>builder()
                .result(sales)
                .message("Lấy danh sách tài liệu đã bán thành công")
                .build());
    }

    /**
     * API mua tài liệu bằng ví (wallet)
     * Trừ Balance của người mua và cộng Revenue cho người bán
     * Lưu mối quan hệ giữa user và document
     * Lưu vào bảng document_purchases
     * 
     * @param request Yêu cầu mua tài liệu bằng ví (chỉ cần userId và documentId)
     * @return Kết quả giao dịch mua
     */
    @PostMapping("/purchase-by-wallet")
    @PreAuthorize("hasRole('USER') or hasRole('GUEST') or hasRole('ADMIN')")
    public ResponseEntity<ApiResponse<DocumentPurchaseResponse>> purchaseByWallet(
            @Valid @RequestBody WalletPurchaseRequest request) {
        
        log.info("API mua tài liệu bằng ví được gọi - User: {}, Document: {}", 
                request.getUserId(), request.getDocumentId());
        
        try {
            DocumentPurchaseResponse response = documentPurchaseService.purchaseDocumentByWallet(
                    request.getUserId(), request.getDocumentId());
            
            log.info("Mua tài liệu bằng ví thành công - User: {}, Document: {}, Transaction: {}", 
                    request.getUserId(), request.getDocumentId(), response.getTransactionId());
            
            return ResponseEntity.ok(ApiResponse.<DocumentPurchaseResponse>builder()
                    .result(response)
                    .message("Mua tài liệu bằng ví thành công!")
                    .build());
                    
        } catch (Exception e) {
            log.error("Lỗi khi mua tài liệu bằng ví - User: {}, Document: {}, Error: {}", 
                    request.getUserId(), request.getDocumentId(), e.getMessage(), e);
            throw e; // Re-throw để GlobalExceptionHandler xử lý
        }
    }

    /**
     * Lấy thông tin chi tiết một giao dịch mua
     * 
     * @param purchaseId ID giao dịch mua
     * @return Thông tin chi tiết giao dịch
     */
    @GetMapping("/{purchaseId}")
    @PreAuthorize("hasRole('USER') or hasRole('GUEST') or hasRole('ADMIN')")
    public ResponseEntity<ApiResponse<DocumentPurchase>> getPurchaseDetails(
            @PathVariable Long purchaseId) {
        
        User currentUser = getCurrentUser();
        log.info("Lấy thông tin chi tiết giao dịch mua - User: {}, Purchase: {}", 
                currentUser.getId(), purchaseId);
        
        DocumentPurchase purchase = documentPurchaseService.getPurchaseById(purchaseId, currentUser.getId());
        
        return ResponseEntity.ok(ApiResponse.<DocumentPurchase>builder()
                .result(purchase)
                .message("Lấy thông tin giao dịch thành công")
                .build());
    }
}
