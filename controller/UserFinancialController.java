package iuh.fit.backend.controller;

import iuh.fit.backend.dto.request.ApiResponse;
import iuh.fit.backend.dto.response.UserFinancialInfoDTO;
import iuh.fit.backend.entity.User;
import iuh.fit.backend.exception.AppException;
import iuh.fit.backend.exception.ErrorCode;
import iuh.fit.backend.repository.UserRepository;
import iuh.fit.backend.security.CurrentUser;
import iuh.fit.backend.service.UserFinancialService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/users/financial")
@RequiredArgsConstructor
public class UserFinancialController {

    private final UserFinancialService userFinancialService;
    private final UserRepository userRepository;

    @GetMapping("/info/{userId}")
    @PreAuthorize("hasRole('GUEST') or hasRole('ADMIN')")
    public ApiResponse<UserFinancialInfoDTO> getUserFinancialInfo(@PathVariable String userId) {
        UserFinancialInfoDTO financialInfo = userFinancialService.getUserFinancialInfo(userId);
        return ApiResponse.<UserFinancialInfoDTO>builder()
                .code(1000)
                .message("Lấy thông tin tài chính thành công")
                .result(financialInfo)
                .build();
    }


    @PatchMapping("/balance/{userId}")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<UserFinancialInfoDTO> updateUserBalance(
            @PathVariable String userId,
            @RequestBody Map<String, Object> request
    ) {
        Double amount = Double.valueOf(request.get("amount").toString());
        String operation = request.get("operation").toString(); // "ADD" or "SUBTRACT"
        
        if (amount <= 0) {
            throw new AppException(ErrorCode.INVALID_AMOUNT);
        }
        
        UserFinancialInfoDTO financialInfo = userFinancialService.updateUserBalance(userId, amount, operation);
        return ApiResponse.<UserFinancialInfoDTO>builder()
                .code(1000)
                .message("Cập nhật số dư thành công")
                .result(financialInfo)
                .build();
    }

    @PatchMapping("/revenue/{userId}")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<UserFinancialInfoDTO> updateUserRevenue(
            @PathVariable String userId,
            @RequestBody Map<String, Double> request
    ) {
        Double amount = request.get("amount");
        
        if (amount <= 0) {
            throw new AppException(ErrorCode.INVALID_AMOUNT);
        }
        
        UserFinancialInfoDTO financialInfo = userFinancialService.updateUserRevenue(userId, amount);
        return ApiResponse.<UserFinancialInfoDTO>builder()
                .code(1000)
                .message("Cập nhật doanh thu thành công")
                .result(financialInfo)
                .build();
    }

    @PostMapping("/reset/{userId}")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<UserFinancialInfoDTO> resetUserFinancials(@PathVariable String userId) {
        UserFinancialInfoDTO financialInfo = userFinancialService.resetUserFinancials(userId);
        return ApiResponse.<UserFinancialInfoDTO>builder()
                .code(1000)
                .message("Reset thông tin tài chính thành công")
                .result(financialInfo)
                .build();
    }

    // API cho user tự cập nhật (có thể thêm sau này với các ràng buộc business)
    @PatchMapping("/balance")
    @PreAuthorize("hasRole('GUEST') or hasRole('ADMIN')")
    public ApiResponse<UserFinancialInfoDTO> updateCurrentUserBalance(
            @CurrentUser User currentUser,
            @RequestBody Map<String, Object> request
    ) {
        Double amount = Double.valueOf(request.get("amount").toString());
        String operation = request.get("operation").toString();
        
        if (amount <= 0) {
            throw new AppException(ErrorCode.INVALID_AMOUNT);
        }
        
        // Chỉ cho phép SUBTRACT (rút tiền), không cho phép ADD (nạp tiền) qua API này
        if (!"SUBTRACT".equalsIgnoreCase(operation)) {
            throw new AppException(ErrorCode.INVALID_OPERATION);
        }
        
        UserFinancialInfoDTO financialInfo = userFinancialService.updateUserBalance(currentUser.getId(), amount, operation);
        return ApiResponse.<UserFinancialInfoDTO>builder()
                .code(1000)
                .message("Cập nhật số dư thành công")
                .result(financialInfo)
                .build();
    }

    /**
     * Debug API to check balance directly from database
     */
    @GetMapping("/debug-balance/{userId}")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<Map<String, Object>> debugUserBalance(@PathVariable String userId) {
        // Direct database query to check current balance
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));
        
        Map<String, Object> result = new HashMap<>();
        result.put("userId", user.getId());
        result.put("fullName", user.getFullName());
        result.put("balance", user.getBalance());
        result.put("revenue", user.getRevenue());
        result.put("timestamp", java.time.LocalDateTime.now());
        
        return ApiResponse.<Map<String, Object>>builder()
                .code(1000)
                .message("Debug balance information")
                .result(result)
                .build();
    }
}
