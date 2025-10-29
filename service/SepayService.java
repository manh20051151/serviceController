package iuh.fit.backend.service;

import iuh.fit.backend.dto.response.SepayResponseDTO;
import iuh.fit.backend.dto.response.SepayTransactionDTO;
import iuh.fit.backend.dto.response.TransactionCheckResultDTO;
import iuh.fit.backend.dto.response.UserFinancialInfoDTO;
import iuh.fit.backend.entity.Document;
import iuh.fit.backend.entity.DocumentPurchase;
import iuh.fit.backend.entity.ProcessedTransaction;
import iuh.fit.backend.entity.User;
import iuh.fit.backend.repository.DocumentRepository;
import iuh.fit.backend.repository.ProcessedTransactionRepository;
import iuh.fit.backend.repository.UserRepository;
import iuh.fit.backend.service.DocumentPurchaseService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Slf4j
@Service
public class SepayService {

    private final RestTemplate restTemplate;
    private final UserFinancialService userFinancialService;
    private final ProcessedTransactionRepository processedTransactionRepository;
    private final DocumentRepository documentRepository;
    private final DocumentPurchaseService documentPurchaseService;
    private final UserRepository userRepository;

    @Value("${app.sepay.api-url:https://my.sepay.vn/userapi/transactions/list}")
    private String sepayApiUrl;

    @Value("${app.sepay.account-number:0375000169}")
    private String accountNumber;

    @Value("${app.sepay.api-token}")
    private String apiToken;
    
    @Value("${app.commission.document-sale-percentage:70}")
    private Double commissionPercentage;

    // Pattern để tìm userId trong transaction_content:
    // Ví dụ: "[101499100004219855.0375000169] 888838 NAPTIENTGEPC669b2eb2028d5914b36950bff97fdd6825f"
    // Tìm NAPTIEN + 8 ký tự ngẫu nhiên + 32 ký tự userId trong toàn bộ nội dung
    // Sử dụng [a-fA-F0-9] để hỗ trợ cả chữ hoa và thường trong hex
    private static final Pattern USER_ID_PATTERN = Pattern.compile(".*NAPTIEN([A-Za-z0-9]{8})([a-fA-F0-9]{32}).*");
    
    // Pattern để tìm documentId trong transaction_content cho MUALAI:
    // Ví dụ: "[101499100004219855.0375000169] 888838 MUALAI3KBY5M9Yb2eb2028d5914b36950bff97fdd6825f"
    // Tìm MUALAI + 8 ký tự ngẫu nhiên + 32 ký tự documentId (UUID không có dấu gạch ngang)
    // Sử dụng [a-fA-F0-9] để hỗ trợ cả chữ hoa và thường trong hex UUID
    private static final Pattern DOCUMENT_ID_PATTERN = Pattern.compile(".*MUALAI([A-Za-z0-9]{8})([a-fA-F0-9]{32}).*");

    public SepayService(RestTemplate restTemplate, UserFinancialService userFinancialService, 
                       ProcessedTransactionRepository processedTransactionRepository, DocumentRepository documentRepository,
                       DocumentPurchaseService documentPurchaseService, UserRepository userRepository) {
        this.restTemplate = restTemplate;
        this.userFinancialService = userFinancialService;
        this.processedTransactionRepository = processedTransactionRepository;
        this.documentRepository = documentRepository;
        this.documentPurchaseService = documentPurchaseService;
        this.userRepository = userRepository;
    }

    /**
     * Lấy danh sách giao dịch từ SePay API
     */
    public SepayResponseDTO getTransactions(int limit) {
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.set("Content-Type", "application/json");
            headers.set("Authorization", "Bearer " + apiToken);

            HttpEntity<String> entity = new HttpEntity<>(headers);

            String url = sepayApiUrl + "?account_number=" + accountNumber + "&limit=" + limit;
            log.info("Calling SePay API: {}", url);

            ResponseEntity<SepayResponseDTO> response = restTemplate.exchange(
                url,
                HttpMethod.GET,
                entity,
                SepayResponseDTO.class
            );

            log.info("SePay API response status: {}", response.getStatusCode());
            return response.getBody();

        } catch (Exception e) {
            log.error("Error calling SePay API: ", e);
            return SepayResponseDTO.builder()
                .status(500)
                .error("API call failed: " + e.getMessage())
                .build();
        }
    }

    /**
     * Kiểm tra giao dịch có chứa mô tả cụ thể không
     */
    public TransactionCheckResultDTO checkTransactionByDescription(String description) {
        return checkTransactionByDescription(description, 20); // Default limit 20
    }

    /**
     * Kiểm tra giao dịch có chứa mô tả cụ thể không với limit tùy chỉnh
     */
    public TransactionCheckResultDTO checkTransactionByDescription(String description, int limit) {
        log.info("Checking transaction with description: {}, limit: {}", description, limit);

        SepayResponseDTO sepayResponse = getTransactions(limit);

        if (sepayResponse == null || sepayResponse.getStatus() != 200) {
            return TransactionCheckResultDTO.builder()
                .found(false)
                .status("ERROR")
                .message("Failed to fetch transactions from SePay API")
                .searchDescription(description)
                .totalTransactionsChecked(0)
                .build();
        }

        List<SepayTransactionDTO> transactions = sepayResponse.getTransactions();
        if (transactions == null || transactions.isEmpty()) {
            return TransactionCheckResultDTO.builder()
                .found(false)
                .status("NO_TRANSACTIONS")
                .message("No transactions found")
                .searchDescription(description)
                .totalTransactionsChecked(0)
                .build();
        }

        // Tìm giao dịch có phần NAPTIEN trong transaction_content khớp với description
        for (SepayTransactionDTO transaction : transactions) {
            if (transaction.getTransactionContent() != null) {
                // Trích xuất phần NAPTIEN từ transaction_content
                String naptienPart = extractNaptienPart(transaction.getTransactionContent());
                
                if (naptienPart != null && naptienPart.trim().equalsIgnoreCase(description.trim())) {
                    log.info("Found matching transaction: {} - Full content: [{}], NAPTIEN part: [{}], Description: [{}]", 
                            transaction.getId(), transaction.getTransactionContent(), naptienPart, description);
                    
                    // Xử lý nạp tiền tự động
                    processDepositTransaction(transaction);
                    
                    return TransactionCheckResultDTO.builder()
                        .found(true)
                        .status("FOUND")
                        .message("Transaction found with NAPTIEN part match. Balance updated if applicable.")
                        .matchedTransaction(transaction)
                        .searchDescription(description)
                        .totalTransactionsChecked(transactions.size())
                        .build();
                }
            }
        }

        // Không tìm thấy giao dịch nào khớp
        return TransactionCheckResultDTO.builder()
            .found(false)
            .status("NOT_FOUND")
            .message("No transaction found with NAPTIEN part matching description")
            .searchDescription(description)
            .totalTransactionsChecked(transactions.size())
            .build();
    }

    /**
     * Kiểm tra giao dịch theo số tiền và mô tả
     */
    public TransactionCheckResultDTO checkTransactionByAmountAndDescription(String description, Double amount, int limit) {
        log.info("Checking transaction with description: {}, amount: {}, limit: {}", description, amount, limit);

        SepayResponseDTO sepayResponse = getTransactions(limit);

        if (sepayResponse == null || sepayResponse.getStatus() != 200) {
            return TransactionCheckResultDTO.builder()
                .found(false)
                .status("ERROR")
                .message("Failed to fetch transactions from SePay API")
                .searchDescription(description)
                .totalTransactionsChecked(0)
                .build();
        }

        List<SepayTransactionDTO> transactions = sepayResponse.getTransactions();
        if (transactions == null || transactions.isEmpty()) {
            return TransactionCheckResultDTO.builder()
                .found(false)
                .status("NO_TRANSACTIONS")
                .message("No transactions found")
                .searchDescription(description)
                .totalTransactionsChecked(0)
                .build();
        }

        // Tìm giao dịch có phần NAPTIEN khớp với description và khớp amount
        for (SepayTransactionDTO transaction : transactions) {
            boolean descriptionMatch = false;
            if (transaction.getTransactionContent() != null) {
                String naptienPart = extractNaptienPart(transaction.getTransactionContent());
                log.info("Transaction {}: Full content [{}], NAPTIEN part [{}], Input description [{}]", 
                         transaction.getId(), transaction.getTransactionContent(), naptienPart, description);
                descriptionMatch = naptienPart != null && naptienPart.trim().equalsIgnoreCase(description.trim());
                log.info("Transaction {}: Description match result: {}", transaction.getId(), descriptionMatch);
            }
            
            boolean amountMatch = false;
            try {
                Double transactionAmount = Double.parseDouble(transaction.getAmountIn());
                amountMatch = transactionAmount.equals(amount);
                log.info("Transaction {}: Amount comparison - Transaction: {}, Expected: {}, Match: {}", 
                         transaction.getId(), transactionAmount, amount, amountMatch);
            } catch (NumberFormatException e) {
                log.warn("Invalid amount format in transaction {}: {}", transaction.getId(), transaction.getAmountIn());
            }

            if (descriptionMatch && amountMatch) {
                log.info("Found matching transaction: {} - Description match: {}, Amount match: {}", 
                        transaction.getId(), descriptionMatch, amountMatch);
                log.info("Transaction details - Amount: {}, Content: [{}]", 
                        transaction.getAmountIn(), transaction.getTransactionContent());
                
                try {
                    // Xử lý nạp tiền tự động
                    log.info("Starting deposit processing for transaction: {}", transaction.getId());
                    processDepositTransaction(transaction);
                    log.info("Deposit processing completed for transaction: {}", transaction.getId());
                } catch (Exception e) {
                    log.error("Error during deposit processing for transaction {}: {}", transaction.getId(), e.getMessage(), e);
                }
                
                return TransactionCheckResultDTO.builder()
                    .found(true)
                    .status("FOUND")
                    .message("Transaction found with NAPTIEN part and amount match. Balance updated.")
                    .matchedTransaction(transaction)
                    .searchDescription(description)
                    .totalTransactionsChecked(transactions.size())
                    .build();
            }
        }

        // Không tìm thấy giao dịch nào khớp
        return TransactionCheckResultDTO.builder()
            .found(false)
            .status("NOT_FOUND")
            .message("No transaction found with NAPTIEN part matching description and specified amount")
            .searchDescription(description)
            .totalTransactionsChecked(transactions.size())
            .build();
    }

    /**
     * Trích xuất userId từ transaction_content 
     * Ví dụ: "[101499100004219855.0375000169] 888838 NAPTIENTGEPC669b2eb2028d5914b36950bff97fdd6825f"
     * Tìm NAPTIEN + 8 ký tự ngẫu nhiên + 32 ký tự userId và trả về UUID chuẩn
     */
    private String extractUserIdFromDescription(String transactionContent) {
        if (transactionContent == null) {
            return null;
        }
        
        log.info("Trying to extract userId with pattern: [{}] from content: [{}]", 
                USER_ID_PATTERN.pattern(), transactionContent);
        
        Matcher matcher = USER_ID_PATTERN.matcher(transactionContent.toUpperCase());
        boolean found = matcher.find();
        log.info("Pattern match result: {}", found);
        
        if (found) {
            String randomCode = matcher.group(1); // 8 ký tự ngẫu nhiên
            String userIdWithoutHyphens = matcher.group(2); // 32 ký tự userId không có dấu -
            
            log.info("Regex groups - Code: [{}], UserIdWithoutHyphens: [{}]", randomCode, userIdWithoutHyphens);
            
            // Thêm dấu - vào đúng vị trí để tạo UUID chuẩn
            String formattedUserId = formatUUID(userIdWithoutHyphens.toLowerCase());
            
            log.info("Found deposit transaction - Code: {}, Original UserId: {}, Formatted UserId: {}", 
                     randomCode, userIdWithoutHyphens, formattedUserId);
            return formattedUserId;
        } else {
            log.warn("Pattern [{}] did not match content: [{}]", USER_ID_PATTERN.pattern(), transactionContent);
        }
        return null;
    }

    /**
     * Trích xuất phần NAPTIEN từ transaction_content
     * Input: "[101499100004219855.0375000169] 888838 NAPTIENTGEPC669b2eb2028d5914b36950bff97fdd6825f"
     * Output: "NAPTIENTGEPC669b2eb2028d5914b36950bff97fdd6825f"
     */
    private String extractNaptienPart(String transactionContent) {
        if (transactionContent == null) {
            return null;
        }
        
        int naptienIndex = transactionContent.toUpperCase().indexOf("NAPTIEN");
        if (naptienIndex != -1) {
            return transactionContent.substring(naptienIndex).trim();
        }
        
        return null;
    }

    /**
     * Thêm dấu - vào chuỗi 32 ký tự để tạo UUID chuẩn
     * Input: b2eb2028d5914b36950bff97fdd6825f
     * Output: b2eb2028-d591-4b36-950b-ff97fdd6825f
     */
    private String formatUUID(String uuidWithoutHyphens) {
        if (uuidWithoutHyphens == null || uuidWithoutHyphens.length() != 32) {
            log.warn("Invalid UUID format: {}", uuidWithoutHyphens);
            return null;
        }
        
        return String.format("%s-%s-%s-%s-%s",
                uuidWithoutHyphens.substring(0, 8),   // 8 ký tự
                uuidWithoutHyphens.substring(8, 12),  // 4 ký tự
                uuidWithoutHyphens.substring(12, 16), // 4 ký tự
                uuidWithoutHyphens.substring(16, 20), // 4 ký tự
                uuidWithoutHyphens.substring(20, 32)  // 12 ký tự
        );
    }

    /**
     * Cộng tiền vào tài khoản user nếu giao dịch là nạp tiền
     */
    private void processDepositTransaction(SepayTransactionDTO transaction) {
        log.info("=== Processing deposit transaction {} ===", transaction.getId());
        try {
            // Kiểm tra transaction đã được xử lý chưa
            if (processedTransactionRepository.existsByTransactionId(transaction.getId())) {
                log.warn("Transaction {} has already been processed. Skipping.", transaction.getId());
                return;
            }
            
            log.info("Extracting userId from transaction content: [{}]", transaction.getTransactionContent());
            String userId = extractUserIdFromDescription(transaction.getTransactionContent());
            log.info("Extracted userId: [{}]", userId);
            
            if (userId != null) {
                log.info("Parsing amount from: [{}]", transaction.getAmountIn());
                Double amount = Double.parseDouble(transaction.getAmountIn());
                log.info("Parsed amount: {}", amount);
                
                if (amount > 0) {
                    log.info("Processing deposit: {} VND for user: {}", amount, userId);
                    
                    // Cộng tiền vào balance
                    log.info("Calling userFinancialService.updateUserBalance...");
                    UserFinancialInfoDTO result = userFinancialService.updateUserBalance(userId, amount, "ADD");
                    log.info("UserFinancialService call completed. Result: {}", result);
                    
                    // Lưu transaction đã xử lý để tránh duplicate
                    ProcessedTransaction processedTxn = ProcessedTransaction.builder()
                            .transactionId(transaction.getId())
                            .userId(userId)
                            .amount(amount)
                            .transactionContent(transaction.getTransactionContent())
                            .sepayTransactionDate(transaction.getTransactionDate())
                            .referenceNumber(transaction.getReferenceNumber())
                            .build();
                    
                    processedTransactionRepository.save(processedTxn);
                    log.info("Saved processed transaction record: {}", transaction.getId());
                    
                    log.info("Successfully added {} VND to user {}. New balance: {}", 
                            amount, userId, result.getBalance());
                } else {
                    log.warn("Invalid deposit amount: {} for transaction: {}", amount, transaction.getId());
                }
            } else {
                log.warn("No valid user ID found in transaction content: {}", transaction.getTransactionContent());
            }
        } catch (NumberFormatException e) {
            log.error("Invalid amount format in transaction {}: {}", transaction.getId(), transaction.getAmountIn(), e);
        } catch (Exception e) {
            log.error("Error processing deposit transaction {}: {}", transaction.getId(), e.getMessage(), e);
        }
        log.info("=== Finished processing deposit transaction {} ===", transaction.getId());
    }
    
    /**
     * Kiểm tra giao dịch mua tài liệu với pattern MUALAI
     * Ví dụ: MUALAI3KBY5M9Y00000000000000000000000000000001 (32 ký tự cuối là documentId pad với 0)
     */
    public TransactionCheckResultDTO checkDocumentPurchaseTransaction(String description, Double amount, int limit) {
        log.info("Kiểm tra giao dịch mua tài liệu - Description: {}, Amount: {}, Limit: {}", 
                description, amount, limit);

        SepayResponseDTO sepayResponse = getTransactions(limit);

        if (sepayResponse == null || sepayResponse.getStatus() != 200) {
            return TransactionCheckResultDTO.builder()
                .found(false)
                .status("ERROR")
                .message("Không thể lấy danh sách giao dịch từ SePay API")
                .searchDescription(description)
                .totalTransactionsChecked(0)
                .build();
        }

        List<SepayTransactionDTO> transactions = sepayResponse.getTransactions();
        if (transactions == null || transactions.isEmpty()) {
            return TransactionCheckResultDTO.builder()
                .found(false)
                .status("NO_TRANSACTIONS")
                .message("Không có giao dịch nào được tìm thấy")
                .searchDescription(description)
                .totalTransactionsChecked(0)
                .build();
        }

        // Tìm giao dịch có phần MUALAI trong transaction_content khớp với description và amount
        for (SepayTransactionDTO transaction : transactions) {
            boolean descriptionMatch = false;
            if (transaction.getTransactionContent() != null) {
                String mualaiPart = extractMualaiPart(transaction.getTransactionContent());
                log.info("Giao dịch {}: Nội dung đầy đủ [{}], Phần MUALAI [{}], Mô tả input [{}]", 
                         transaction.getId(), transaction.getTransactionContent(), mualaiPart, description);
                
                // Chuẩn hóa cả hai về format không có dấu gạch ngang để so sánh
                if (mualaiPart != null) {
                    String normalizedMualaiPart = mualaiPart.replace("-", "").trim().toUpperCase();
                    String normalizedDescription = description.replace("-", "").trim().toUpperCase();
                    descriptionMatch = normalizedMualaiPart.equals(normalizedDescription);
                    log.info("Giao dịch {}: So sánh chuẩn hóa - MUALAI [{}] vs Input [{}], Khớp: {}", 
                            transaction.getId(), normalizedMualaiPart, normalizedDescription, descriptionMatch);
                } else {
                    log.info("Giao dịch {}: Kết quả so khớp mô tả: {}", transaction.getId(), false);
                }
            }
            
            boolean amountMatch = false;
            try {
                Double transactionAmount = Double.parseDouble(transaction.getAmountIn());
                amountMatch = transactionAmount.equals(amount);
                log.info("Giao dịch {}: So sánh số tiền - Giao dịch: {}, Mong đợi: {}, Khớp: {}", 
                         transaction.getId(), transactionAmount, amount, amountMatch);
            } catch (NumberFormatException e) {
                log.warn("Định dạng số tiền không hợp lệ trong giao dịch {}: {}", 
                        transaction.getId(), transaction.getAmountIn());
            }

            if (descriptionMatch && amountMatch) {
                log.info("Tìm thấy giao dịch khớp: {} - Mô tả khớp: {}, Số tiền khớp: {}", 
                        transaction.getId(), descriptionMatch, amountMatch);
                        
                try {
                    // Xử lý cộng commission cho tác giả tài liệu
                    log.info("Bắt đầu xử lý commission cho giao dịch mua tài liệu: {}", transaction.getId());
                    processDocumentPurchaseTransaction(transaction);
                    log.info("Hoàn thành xử lý commission cho giao dịch: {}", transaction.getId());
                } catch (Exception e) {
                    log.error("Lỗi khi xử lý commission cho giao dịch {}: {}", 
                             transaction.getId(), e.getMessage(), e);
                }
                
                return TransactionCheckResultDTO.builder()
                    .found(true)
                    .status("FOUND")
                    .message("Tìm thấy giao dịch mua tài liệu. Đã cộng commission cho tác giả.")
                    .matchedTransaction(transaction)
                    .searchDescription(description)
                    .totalTransactionsChecked(transactions.size())
                    .build();
            }
        }

        // Không tìm thấy giao dịch nào khớp
        return TransactionCheckResultDTO.builder()
            .found(false)
            .status("NOT_FOUND")
            .message("Không tìm thấy giao dịch mua tài liệu khớp với mô tả và số tiền")
            .searchDescription(description)
            .totalTransactionsChecked(transactions.size())
            .build();
    }
    
    /**
     * Trích xuất phần MUALAI từ transaction_content
     * Input: "[101499100004219855.0375000169] 888838 MUALAI3KBY5M9Yb2eb2028d5914b36950bff97fdd6825f"
     * Output: "MUALAI3KBY5M9Yb2eb2028d5914b36950bff97fdd6825f"
     */
    private String extractMualaiPart(String transactionContent) {
        if (transactionContent == null) {
            return null;
        }
        
        int mualaiIndex = transactionContent.toUpperCase().indexOf("MUALAI");
        if (mualaiIndex != -1) {
            return transactionContent.substring(mualaiIndex).trim();
        }
        
        return null;
    }
    
    /**
     * Trích xuất documentId từ transaction_content cho MUALAI
     * Ví dụ: "MUALAI3KBY5M9Yb2eb2028d5914b36950bff97fdd6825f" -> "b2eb2028-d591-4b36-950b-ff97fdd6825f"
     */
    private String extractDocumentIdFromMualai(String transactionContent) {
        if (transactionContent == null) {
            return null;
        }
        
        log.info("Trích xuất documentId từ pattern MUALAI: [{}]", transactionContent);
        
        Matcher matcher = DOCUMENT_ID_PATTERN.matcher(transactionContent.toUpperCase());
        if (matcher.find()) {
            String randomCode = matcher.group(1); // 8 ký tự ngẫu nhiên
            String documentIdWithoutHyphens = matcher.group(2); // 32 ký tự UUID không có dấu gạch ngang
            
            log.info("Regex groups - Code: [{}], DocumentId Without Hyphens: [{}]", randomCode, documentIdWithoutHyphens);
            
            try {
                // Format thành UUID chuẩn với dấu gạch ngang: xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx
                String formattedDocumentId = String.format("%s-%s-%s-%s-%s",
                        documentIdWithoutHyphens.substring(0, 8).toLowerCase(),
                        documentIdWithoutHyphens.substring(8, 12).toLowerCase(),
                        documentIdWithoutHyphens.substring(12, 16).toLowerCase(),
                        documentIdWithoutHyphens.substring(16, 20).toLowerCase(),
                        documentIdWithoutHyphens.substring(20, 32).toLowerCase()
                );
                
                log.info("Tìm thấy giao dịch mua tài liệu - Code: {}, DocumentId: {}", 
                         randomCode, formattedDocumentId);
                return formattedDocumentId;
            } catch (StringIndexOutOfBoundsException e) {
                log.error("Lỗi format UUID documentId: {}", documentIdWithoutHyphens, e);
            }
        } else {
            log.warn("Pattern [{}] không khớp với nội dung: [{}]", 
                    DOCUMENT_ID_PATTERN.pattern(), transactionContent);
        }
        return null;
    }
    
    /**
     * Xử lý cộng commission cho tác giả khi có người mua tài liệu
     */
    private void processDocumentPurchaseTransaction(SepayTransactionDTO transaction) {
        log.info("=== Bắt đầu xử lý giao dịch mua tài liệu {} ===", transaction.getId());
        try {
            // Kiểm tra transaction đã được xử lý chưa
            if (processedTransactionRepository.existsByTransactionId(transaction.getId())) {
                log.warn("Giao dịch {} đã được xử lý rồi. Bỏ qua.", transaction.getId());
                return;
            }
            
            log.info("Trích xuất documentId từ nội dung giao dịch: [{}]", transaction.getTransactionContent());
            String documentId = extractDocumentIdFromMualai(transaction.getTransactionContent());
            log.info("DocumentId trích xuất: [{}]", documentId);
            
            if (documentId != null) {
                // Lấy thông tin tài liệu
                Document document = documentRepository.findById(documentId).orElse(null);
                if (document == null) {
                    log.error("Không tìm thấy tài liệu với ID: {}", documentId);
                    return;
                }
                
                log.info("Tìm thấy tài liệu: {} - Giá: {} VND, Tác giả: {}", 
                        document.getTitle(), document.getPrice(), document.getUser().getId());
                
                // Tính toán commission (70% giá tài liệu)
                Double documentPrice = document.getPrice().doubleValue();
                Double commissionAmount = documentPrice * (commissionPercentage / 100.0);
                
                log.info("Tính commission - Giá tài liệu: {} VND, Tỉ lệ: {}%, Commission: {} VND", 
                        documentPrice, commissionPercentage, commissionAmount);
                
                if (commissionAmount > 0) {
                    String authorId = document.getUser().getId();
                    log.info("Cộng {} VND vào doanh thu của tác giả: {}", commissionAmount, authorId);
                    
                    // Cộng tiền vào revenue của tác giả
                    UserFinancialInfoDTO result = userFinancialService.updateUserRevenue(authorId, commissionAmount);
                    log.info("Cập nhật doanh thu hoàn tất. Kết quả: {}", result);
                    
                    // Lưu bản ghi giao dịch đã xử lý
                    ProcessedTransaction processedTxn = ProcessedTransaction.builder()
                            .transactionId(transaction.getId())
                            .userId(authorId) // Tác giả nhận commission
                            .amount(commissionAmount)
                            .transactionContent("COMMISSION: " + transaction.getTransactionContent())
                            .sepayTransactionDate(transaction.getTransactionDate())
                            .referenceNumber(transaction.getReferenceNumber())
                            .build();
                    
                    processedTransactionRepository.save(processedTxn);
                    log.info("Đã lưu bản ghi giao dịch đã xử lý: {}", transaction.getId());
                    
                    log.info("Thành công cộng {} VND commission cho tác giả {}. Doanh thu mới: {}", 
                            commissionAmount, authorId, result.getRevenue());
                } else {
                    log.warn("Số tiền commission không hợp lệ: {} cho giao dịch: {}", 
                            commissionAmount, transaction.getId());
                }
            } else {
                log.warn("Không tìm thấy documentId hợp lệ trong nội dung giao dịch: {}", 
                        transaction.getTransactionContent());
            }
        } catch (NumberFormatException e) {
            log.error("Định dạng số không hợp lệ trong giao dịch {}: {}", 
                     transaction.getId(), transaction.getAmountIn(), e);
        } catch (Exception e) {
            log.error("Lỗi xử lý giao dịch mua tài liệu {}: {}", 
                     transaction.getId(), e.getMessage(), e);
        }
        log.info("=== Hoàn thành xử lý giao dịch mua tài liệu {} ===", transaction.getId());
    }
    
    /**
     * Kiểm tra giao dịch mua tài liệu với hỗ trợ userId
     * - Nếu có userId: Lưu lịch sử mua tài liệu với thông tin buyer và cập nhật mối quan hệ
     * - Nếu không có userId: Lưu lịch sử mua tài liệu với buyer_id = null (người mua ẩn danh)
     * - Luôn cộng commission cho tác giả
     */
    public TransactionCheckResultDTO checkDocumentPurchaseTransactionWithUserId(String description, Double amount, int limit, String userId) {
        log.info("Kiểm tra giao dịch mua tài liệu - Mô tả: {}, Số tiền: {}, UserId: {}", 
                description, amount, userId != null ? userId : "[Không có - lưu ẩn danh]");
        
        // Bước 1: Kiểm tra giao dịch và cộng commission (logic cũ)
        TransactionCheckResultDTO result = checkDocumentPurchaseTransaction(description, amount, limit);
        
        // Bước 2: Nếu tìm thấy giao dịch, xử lý lưu lịch sử mua (có hoặc không có userId)
        if (result.isFound()) {
            try {
                if (userId != null && !userId.trim().isEmpty()) {
                    log.info("Bắt đầu lưu lịch sử mua tài liệu cho userId: {}", userId);
                    savePurchaseHistoryAndUpdateRelations(description, userId, amount, true);
                    log.info("Hoàn thành lưu lịch sử mua tài liệu cho userId: {}", userId);
                } else {
                    log.info("Bắt đầu lưu lịch sử mua tài liệu ẩn danh (không có userId)");
                    savePurchaseHistoryAndUpdateRelations(description, null, amount, false);
                    log.info("Hoàn thành lưu lịch sử mua tài liệu ẩn danh");
                }
            } catch (Exception e) {
                log.error("Lỗi khi lưu lịch sử mua tài liệu - UserId: {}, Error: {}", 
                        userId != null ? userId : "[ẩn danh]", e.getMessage(), e);
                // Không throw exception để không ảnh hưởng đến commission đã cộng
            }
        }
        
        return result;
    }
    
    /**
     * Lưu lịch sử mua tài liệu và cập nhật mối quan hệ Document-User
     * @param description Mô tả giao dịch có chứa documentId
     * @param userId ID của người mua (có thể null nếu ẩn danh)
     * @param amount Số tiền giao dịch
     * @param updateRelations Có cập nhật mối quan hệ Many-to-Many không (chỉ khi có userId)
     */
    private void savePurchaseHistoryAndUpdateRelations(String description, String userId, Double amount, boolean updateRelations) {
        log.info("=== Bắt đầu lưu lịch sử mua và cập nhật mối quan hệ ===");
        
        try {
            // Trích xuất documentId từ mô tả MUALAI
            String documentId = extractDocumentIdFromMualai(description);
            if (documentId == null || documentId.trim().isEmpty()) {
                log.warn("Không thể trích xuất documentId từ mô tả: {}", description);
                return;
            }
            
            log.info("Trích xuất được documentId: {} từ mô tả: {}", documentId, description);
            
            // Kiểm tra và lấy user (nếu có)
            User buyer = null;
            if (userId != null && !userId.trim().isEmpty()) {
                buyer = userRepository.findById(userId).orElse(null);
                if (buyer == null) {
                    log.warn("Không tìm thấy user với ID: {}, sẽ lưu với buyer_id = null", userId);
                }
            } else {
                log.info("Không có userId, sẽ lưu giao dịch ẩn danh với buyer_id = null");
            }
            
            // Kiểm tra và lấy document
            Document document = documentRepository.findById(documentId).orElse(null);
            if (document == null) {
                log.warn("Không tìm thấy tài liệu với ID: {}", documentId);
                return;
            }
            
            log.info("Tìm thấy tài liệu: {} - Tên: {}, Tác giả: {}", 
                    document.getId(), document.getTitle(), document.getUser().getFullName());
            
            // Kiểm tra xem đã mua tài liệu này chưa (chỉ kiểm tra nếu có buyer)
            if (buyer != null && documentPurchaseService.hasUserPurchasedDocument(userId, documentId)) {
                log.info("User {} đã mua tài liệu {} rồi, không cần lưu lại", userId, documentId);
                return;
            }
            
            // Tạo bản ghi DocumentPurchase
            String transactionNote = buyer != null ? 
                    "Mua tài liệu thông qua xác nhận giao dịch SePay" :
                    "Mua tài liệu thông qua xác nhận giao dịch SePay (ẩn danh)";
            
            DocumentPurchase purchase = DocumentPurchase.builder()
                    .buyer(buyer) // Có thể null nếu ẩn danh
                    .document(document)
                    .seller(document.getUser()) // Tác giả tài liệu
                    .pricePaid(amount.longValue())
                    .transactionId("SEPAY_" + System.currentTimeMillis())
                    .notes(transactionNote)
                    .build();
            
            // Lưu DocumentPurchase
            DocumentPurchase savedPurchase = documentPurchaseService.savePurchaseFromSepay(purchase);
            log.info("Lưu thành công DocumentPurchase - ID: {}, Buyer: {}", 
                    savedPurchase.getId(), buyer != null ? buyer.getId() : "[ẩn danh]");
            
            // Cập nhật mối quan hệ Many-to-Many giữa Document và User (chỉ khi có buyer và được yêu cầu)
            if (buyer != null && updateRelations) {
                updateDocumentUserRelations(document, buyer);
            } else if (buyer == null) {
                log.info("Giao dịch ẩn danh - không cập nhật mối quan hệ Many-to-Many");
            }
            
            log.info("Hoàn thành lưu lịch sử mua - User: {} - Document: {}", 
                    buyer != null ? buyer.getId() : "[ẩn danh]", documentId);
            
        } catch (Exception e) {
            log.error("Lỗi trong quá trình lưu lịch sử mua và cập nhật mối quan hệ: {}", e.getMessage(), e);
            throw e;
        }
        
        log.info("=== Hoàn thành lưu lịch sử mua và cập nhật mối quan hệ ===");
    }
    
    /**
     * Cập nhật mối quan hệ Many-to-Many giữa Document và User
     * - Thêm user vào danh sách buyers của document
     * - Thêm document vào danh sách purchasedDocuments của user
     */
    private void updateDocumentUserRelations(Document document, User buyer) {
        log.info("Cập nhật mối quan hệ Many-to-Many - Document: {}, User: {}", 
                document.getId(), buyer.getId());
        
        try {
            // Kiểm tra xem user đã có trong danh sách buyers của document chưa
            if (!document.getBuyers().contains(buyer)) {
                document.getBuyers().add(buyer);
                log.info("Thêm user {} vào danh sách buyers của document {}", buyer.getId(), document.getId());
            } else {
                log.info("User {} đã có trong danh sách buyers của document {}", buyer.getId(), document.getId());
            }
            
            // Kiểm tra xem document đã có trong danh sách purchasedDocuments của user chưa
            if (!buyer.getPurchasedDocuments().contains(document)) {
                buyer.getPurchasedDocuments().add(document);
                log.info("Thêm document {} vào danh sách purchasedDocuments của user {}", document.getId(), buyer.getId());
            } else {
                log.info("Document {} đã có trong danh sách purchasedDocuments của user {}", document.getId(), buyer.getId());
            }
            
            // Lưu cả hai entity để cập nhật mối quan hệ
            documentRepository.save(document);
            userRepository.save(buyer);
            
            log.info("Cập nhật thành công mối quan hệ Many-to-Many giữa document {} và user {}", 
                    document.getId(), buyer.getId());
            
        } catch (Exception e) {
            log.error("Lỗi khi cập nhật mối quan hệ Many-to-Many: {}", e.getMessage(), e);
            throw e;
        }
    }
}
