package iuh.fit.backend.service;

import iuh.fit.backend.dto.request.DocumentPurchaseRequest;
import iuh.fit.backend.dto.response.DocumentPurchaseResponse;
import iuh.fit.backend.dto.response.UserFinancialInfoDTO;
import iuh.fit.backend.entity.Document;
import iuh.fit.backend.entity.DocumentPurchase;
import iuh.fit.backend.entity.User;
import iuh.fit.backend.enums.DocumentStatus;
import iuh.fit.backend.exception.AppException;
import iuh.fit.backend.exception.ErrorCode;
import iuh.fit.backend.repository.DocumentPurchaseRepository;
import iuh.fit.backend.repository.DocumentRepository;
import iuh.fit.backend.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Service xử lý các thao tác liên quan đến mua tài liệu
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DocumentPurchaseService {

    private final DocumentPurchaseRepository documentPurchaseRepository;
    private final DocumentRepository documentRepository;
    private final UserRepository userRepository;
    private final UserFinancialService userFinancialService;

    /**
     * Xử lý mua tài liệu
     * 
     * @param request Thông tin yêu cầu mua tài liệu
     * @param buyerUser Người dùng mua tài liệu
     * @return Thông tin giao dịch mua
     */
    @Transactional
    public DocumentPurchaseResponse purchaseDocument(DocumentPurchaseRequest request, User buyerUser) {
        log.info("Bắt đầu xử lý mua tài liệu - User: {}, Document: {}", 
                buyerUser.getId(), request.getDocumentId());

        // Lấy thông tin tài liệu
        // Load document kèm user bằng JOIN FETCH để tránh lỗi LazyInitializationException khi truy cập seller
        Document document = documentRepository.findByIdWithUser(request.getDocumentId())
                .orElseThrow(() -> {
                    log.error("Không tìm thấy tài liệu với ID: {}", request.getDocumentId());
                    return new AppException(ErrorCode.DOCUMENT_NOT_FOUND);
                });

        // Kiểm tra trạng thái tài liệu
        if (document.getStatus() != DocumentStatus.APPROVED) {
            log.error("Tài liệu chưa được phê duyệt - Document: {}, Status: {}", 
                    document.getId(), document.getStatus());
            throw new AppException(ErrorCode.DOCUMENT_NOT_APPROVED);
        }

        // Lấy thông tin người bán - sử dụng findByIdWithUser nên user đã được load
        User sellerUser = document.getUser();
        if (sellerUser == null) {
            log.error("Không tìm thấy thông tin người bán cho tài liệu: {}", document.getId());
            throw new AppException(ErrorCode.USER_NOT_FOUND);
        }
        
        // Thêm log để đảm bảo seller đã được load đầy đủ (không còn là proxy)
        try {
            String sellerName = sellerUser.getFullName() != null ? sellerUser.getFullName() : "[Chưa cập nhật]";
            log.info("Thông tin người bán: ID={}, Tên={}", sellerUser.getId(), sellerName);
        } catch (org.hibernate.LazyInitializationException e) {
            // Nếu vẫn gặp lỗi lazy, load lại user từ DB
            log.warn("Gặp lỗi lazy initialization khi truy cập seller user, load lại từ DB - Seller ID: {}", sellerUser.getId());
            sellerUser = userRepository.findById(sellerUser.getId())
                    .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));
            log.info("Đã load lại seller thành công: ID={}, Tên={}", 
                    sellerUser.getId(), sellerUser.getFullName());
        }

        // Kiểm tra xem người mua có phải là chính tác giả không
        if (buyerUser.getId().equals(sellerUser.getId())) {
            log.error("Người dùng không thể mua tài liệu của chính mình - User: {}, Document: {}", 
                    buyerUser.getId(), document.getId());
            throw new AppException(ErrorCode.CANNOT_PURCHASE_OWN_DOCUMENT);
        }

        // Kiểm tra xem đã mua tài liệu này chưa
        if (documentPurchaseRepository.hasUserPurchasedDocument(buyerUser.getId(), document.getId())) {
            log.warn("Người dùng đã mua tài liệu này rồi - User: {}, Document: {}", 
                    buyerUser.getId(), document.getId());
            throw new AppException(ErrorCode.DOCUMENT_ALREADY_PURCHASED);
        }

        // Kiểm tra số dư tài khoản
        Double currentBalance = buyerUser.getBalance() != null ? buyerUser.getBalance() : 0.0;
        Long documentPrice = document.getPrice();
        
        if (currentBalance < documentPrice) {
            log.error("Số dư không đủ để mua tài liệu - Balance: {}, Price: {}", 
                    currentBalance, documentPrice);
            throw new AppException(ErrorCode.INSUFFICIENT_BALANCE);
        }

        // Tạo mã giao dịch
        String transactionId = generateTransactionId();
        log.info("Tạo mã giao dịch: {}", transactionId);

        try {
            // Trừ tiền từ tài khoản người mua
            log.info("Trừ {} VND từ tài khoản người mua: {}", documentPrice, buyerUser.getId());
            UserFinancialInfoDTO buyerFinancialInfo = userFinancialService.updateUserBalance(
                    buyerUser.getId(), documentPrice.doubleValue(), "SUBTRACT");

            // Cộng tiền vào tài khoản người bán (revenue)
            log.info("Cộng {} VND vào doanh thu người bán: {}", documentPrice, sellerUser.getId());
            userFinancialService.updateUserRevenue(sellerUser.getId(), documentPrice.doubleValue());

            // Tạo bản ghi giao dịch mua
            DocumentPurchase purchase = DocumentPurchase.builder()
                    .buyer(buyerUser)
                    .document(document)
                    .seller(sellerUser)
                    .pricePaid(documentPrice)
                    .transactionId(transactionId)
                    .notes(request.getNotes())
                    .build();

            purchase = documentPurchaseRepository.save(purchase);
            log.info("Lưu thông tin giao dịch mua thành công - Purchase ID: {}", purchase.getId());

            // Cập nhật số lượt tải xuống của tài liệu
            document.setDownloadCount(document.getDownloadCount() + 1);
            documentRepository.save(document);
            log.info("Cập nhật download count cho tài liệu: {} -> {}", 
                    document.getId(), document.getDownloadCount());

            log.info("Hoàn tất giao dịch mua tài liệu - Purchase ID: {}, Transaction ID: {}", 
                    purchase.getId(), transactionId);

            // Sử dụng sellerUser đã được load đầy đủ trong response
            String sellerFullName = sellerUser.getFullName() != null ? sellerUser.getFullName() : "[Không có tên]";
            return DocumentPurchaseResponse.withDetails(
                    purchase.getId(),
                    document.getId(),
                    document.getTitle(),
                    sellerUser.getId(),
                    sellerFullName,
                    documentPrice,
                    purchase.getPurchasedAt(),
                    transactionId,
                    buyerFinancialInfo.getBalance(),
                    "Mua tài liệu thành công!"
            );

        } catch (Exception e) {
            log.error("Lỗi khi xử lý giao dịch mua tài liệu - User: {}, Document: {}, Error: {}", 
                    buyerUser.getId(), document.getId(), e.getMessage(), e);
            throw new AppException(ErrorCode.PURCHASE_FAILED);
        }
    }

    /**
     * Kiểm tra xem người dùng đã mua tài liệu chưa
     */
    @Transactional(readOnly = true)
    public boolean hasUserPurchasedDocument(String userId, String documentId) {
        log.debug("Kiểm tra mua tài liệu - User: {}, Document: {}", userId, documentId);
        return documentPurchaseRepository.hasUserPurchasedDocument(userId, documentId);
    }

    /**
     * Lấy danh sách tài liệu đã mua của người dùng
     */
    @Transactional(readOnly = true)
    public Page<DocumentPurchase> getPurchasedDocuments(String userId, Pageable pageable) {
        log.info("Lấy danh sách tài liệu đã mua - User: {}, Page: {}", userId, pageable.getPageNumber());
        return documentPurchaseRepository.findPurchasesByBuyer(userId, pageable);
    }

    /**
     * Lấy danh sách tài liệu đã bán của người dùng
     */
    @Transactional(readOnly = true)
    public Page<DocumentPurchase> getSoldDocuments(String userId, Pageable pageable) {
        log.info("Lấy danh sách tài liệu đã bán - User: {}, Page: {}", userId, pageable.getPageNumber());
        return documentPurchaseRepository.findPurchasesBySeller(userId, pageable);
    }

    /**
     * Lấy thông tin chi tiết một giao dịch mua
     */
    @Transactional(readOnly = true)
    public DocumentPurchase getPurchaseById(Long purchaseId, String userId) {
        DocumentPurchase purchase = documentPurchaseRepository.findById(purchaseId)
                .orElseThrow(() -> {
                    log.error("Không tìm thấy giao dịch mua với ID: {}", purchaseId);
                    return new AppException(ErrorCode.PURCHASE_NOT_FOUND);
                });

        // Kiểm tra quyền truy cập (chỉ người mua hoặc người bán mới xem được)
        if (!purchase.isOwnedByUser(userRepository.findById(userId).orElse(null)) && 
            !purchase.isSoldByUser(userRepository.findById(userId).orElse(null))) {
            log.error("Người dùng không có quyền xem giao dịch này - User: {}, Purchase: {}", 
                    userId, purchaseId);
            throw new AppException(ErrorCode.ACCESS_DENIED);
        }

        return purchase;
    }

    /**
     * Lưu thông tin mua tài liệu từ SePay (đã được tạo sẵn đối tượng DocumentPurchase)
     * 
     * @param purchase Đối tượng DocumentPurchase đã được tạo
     * @return DocumentPurchase đã lưu
     */
    @Transactional
    public DocumentPurchase savePurchaseFromSepay(DocumentPurchase purchase) {
        // Cho phép buyer null (giao dịch ẩn danh), tránh NPE trong log
        String buyerLogId = (purchase != null && purchase.getBuyer() != null) ? purchase.getBuyer().getId() : "[ẩn danh]";
        String documentLogId = (purchase != null && purchase.getDocument() != null) ? purchase.getDocument().getId() : "[không xác định]";
        String sellerLogId = (purchase != null && purchase.getSeller() != null) ? purchase.getSeller().getId() : "[không xác định]";
        log.info("Lưu thông tin mua tài liệu từ SePay - Buyer: {}, Document: {}, Seller: {}", 
                buyerLogId, 
                documentLogId, 
                sellerLogId);
        
        // Validate dữ liệu bắt buộc
        if (purchase == null || purchase.getDocument() == null || purchase.getSeller() == null) {
            log.error("Dữ liệu không hợp lệ khi lưu từ SePay - purchase/document/seller null");
            throw new RuntimeException("Dữ liệu không hợp lệ khi lưu DocumentPurchase từ SePay");
        }
        
        try {
            // Lưu bản ghi DocumentPurchase
            DocumentPurchase savedPurchase = documentPurchaseRepository.save(purchase);
            log.info("Lưu thành công DocumentPurchase từ SePay - ID: {}", savedPurchase.getId());
            
            // Cập nhật số lượt tải xuống của tài liệu
            Document document = purchase.getDocument();
            document.setDownloadCount(document.getDownloadCount() + 1);
            documentRepository.save(document);
            log.info("Cập nhật download count cho tài liệu từ SePay: {} -> {}", 
                    document.getId(), document.getDownloadCount());
            
            return savedPurchase;
            
        } catch (Exception e) {
            String buyerLogId2 = (purchase != null && purchase.getBuyer() != null) ? purchase.getBuyer().getId() : "[ẩn danh]";
            String documentLogId2 = (purchase != null && purchase.getDocument() != null) ? purchase.getDocument().getId() : "[không xác định]";
            log.error("Lỗi khi lưu thông tin mua tài liệu từ SePay - Buyer: {}, Document: {}, Error: {}", 
                    buyerLogId2, documentLogId2, e.getMessage(), e);
            throw new RuntimeException("Không thể lưu thông tin mua tài liệu từ SePay: " + e.getMessage(), e);
        }
    }

    /**
     * Xử lý mua tài liệu bằng ví (wallet)
     * - Trừ Balance của người mua
     * - Cộng Revenue cho người bán
     * - Lưu mối quan hệ giữa user và document
     * - Lưu vào bảng document_purchases
     * 
     * @param userId ID người dùng mua
     * @param documentId ID tài liệu cần mua
     * @return Thông tin giao dịch mua
     */
    @Transactional
    public DocumentPurchaseResponse purchaseDocumentByWallet(String userId, String documentId) {
        log.info("Bắt đầu xử lý mua tài liệu bằng ví - User: {}, Document: {}", userId, documentId);

        // 1. Lấy thông tin người mua
        User buyerUser = userRepository.findById(userId)
                .orElseThrow(() -> {
                    log.error("Không tìm thấy người dùng với ID: {}", userId);
                    return new AppException(ErrorCode.USER_NOT_FOUND);
                });

        // 2. Lấy thông tin tài liệu kèm user (người bán)
        Document document = documentRepository.findByIdWithUser(documentId)
                .orElseThrow(() -> {
                    log.error("Không tìm thấy tài liệu với ID: {}", documentId);
                    return new AppException(ErrorCode.DOCUMENT_NOT_FOUND);
                });

        // 3. Kiểm tra trạng thái tài liệu
        if (document.getStatus() != DocumentStatus.APPROVED) {
            log.error("Tài liệu chưa được phê duyệt - Document: {}, Status: {}", 
                    document.getId(), document.getStatus());
            throw new AppException(ErrorCode.DOCUMENT_NOT_APPROVED);
        }

        // 4. Lấy thông tin người bán
        User sellerUser = document.getUser();
        if (sellerUser == null) {
            log.error("Không tìm thấy thông tin người bán cho tài liệu: {}", document.getId());
            throw new AppException(ErrorCode.USER_NOT_FOUND);
        }
        
        log.info("Thông tin giao dịch - Người mua: {}, Người bán: {}, Tài liệu: {}, Giá: {} VND", 
                buyerUser.getFullName(), sellerUser.getFullName(), document.getTitle(), document.getPrice());

        // 5. Kiểm tra xem người mua có phải là chính tác giả không
        if (buyerUser.getId().equals(sellerUser.getId())) {
            log.error("Người dùng không thể mua tài liệu của chính mình - User: {}, Document: {}", 
                    buyerUser.getId(), document.getId());
            throw new AppException(ErrorCode.CANNOT_PURCHASE_OWN_DOCUMENT);
        }

        // 6. Kiểm tra xem đã mua tài liệu này chưa
        if (documentPurchaseRepository.hasUserPurchasedDocument(buyerUser.getId(), document.getId())) {
            log.warn("Người dùng đã mua tài liệu này rồi - User: {}, Document: {}", 
                    buyerUser.getId(), document.getId());
            throw new AppException(ErrorCode.DOCUMENT_ALREADY_PURCHASED);
        }

        // 7. Kiểm tra số dư tài khoản
        Double currentBalance = buyerUser.getBalance() != null ? buyerUser.getBalance() : 0.0;
        Long documentPrice = document.getPrice();
        
        if (currentBalance < documentPrice) {
            log.error("Số dư không đủ để mua tài liệu - Balance: {} VND, Price: {} VND", 
                    currentBalance, documentPrice);
            throw new AppException(ErrorCode.INSUFFICIENT_BALANCE);
        }

        // 8. Tạo mã giao dịch
        String transactionId = generateTransactionId();
        log.info("Tạo mã giao dịch ví: {}", transactionId);

        try {
            // 9. Trừ tiền từ tài khoản người mua
            log.info("Trừ {} VND từ tài khoản người mua: {}", documentPrice, buyerUser.getId());
            userFinancialService.updateUserBalance(
                    buyerUser.getId(), documentPrice.doubleValue(), "SUBTRACT");
            log.info("Đã trừ tiền thành công từ tài khoản buyer: {}", buyerUser.getId());

            // 10. Cộng tiền vào doanh thu người bán
            log.info("Cộng {} VND vào doanh thu người bán: {}", documentPrice, sellerUser.getId());
            userFinancialService.updateUserRevenue(sellerUser.getId(), documentPrice.doubleValue());
            log.info("Đã cộng doanh thu thành công cho seller: {}", sellerUser.getId());

            // 11. Tạo bản ghi giao dịch mua
            DocumentPurchase purchase = DocumentPurchase.builder()
                    .buyer(buyerUser)
                    .document(document)
                    .seller(sellerUser)
                    .pricePaid(documentPrice)
                    .transactionId(transactionId)
                    .notes("Mua tài liệu bằng ví điện tử")
                    .build();

            purchase = documentPurchaseRepository.save(purchase);
            log.info("Lưu thông tin giao dịch mua thành công - Purchase ID: {}", purchase.getId());

            // 12. Cập nhật số lượt tải xuống của tài liệu
            document.setDownloadCount(document.getDownloadCount() + 1);
            documentRepository.save(document);
            log.info("Cập nhật download count cho tài liệu: {} -> {}", 
                    document.getId(), document.getDownloadCount());

            // 13. Cập nhật mối quan hệ Many-to-Many giữa User và Document
            updateUserDocumentRelations(buyerUser, document);
            
            // 14. Lấy thông tin balance mới sau khi trừ tiền
            Double newBalance = userFinancialService.getUserFinancialInfo(buyerUser.getId()).getBalance();

            log.info("Hoàn tất giao dịch mua tài liệu bằng ví - Purchase ID: {}, Transaction ID: {}", 
                    purchase.getId(), transactionId);

            return DocumentPurchaseResponse.withDetails(
                    purchase.getId(),
                    document.getId(),
                    document.getTitle(),
                    sellerUser.getId(),
                    sellerUser.getFullName() != null ? sellerUser.getFullName() : "[Không có tên]",
                    documentPrice,
                    purchase.getPurchasedAt(),
                    transactionId,
                    newBalance,
                    "Mua tài liệu bằng ví thành công!"
            );

        } catch (Exception e) {
            log.error("Lỗi khi xử lý giao dịch mua tài liệu bằng ví - User: {}, Document: {}, Error: {}", 
                    buyerUser.getId(), document.getId(), e.getMessage(), e);
            throw new AppException(ErrorCode.PURCHASE_FAILED);
        }
    }
    
    /**
     * Cập nhật mối quan hệ Many-to-Many giữa User và Document
     * - Thêm user vào danh sách buyers của document  
     * - Thêm document vào danh sách purchasedDocuments của user
     */
    private void updateUserDocumentRelations(User buyer, Document document) {
        log.info("Cập nhật mối quan hệ Many-to-Many - User: {}, Document: {}", 
                buyer.getId(), document.getId());
        
        try {
            // Lưu ý: Các phương thức cập nhật tài chính có thể gọi clear() Persistence Context.
            // Vì vậy, cần tải lại entity dưới dạng Managed trước khi thao tác với collection Lazy.
            Document managedDocument = documentRepository.findById(document.getId())
                    .orElseThrow(() -> new AppException(ErrorCode.DOCUMENT_NOT_FOUND));
            User managedBuyer = userRepository.findById(buyer.getId())
                    .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));

            // Đảm bảo collection không null và có thể thao tác an toàn
            if (managedDocument.getBuyers() == null) {
                log.warn("Danh sách buyers của document {} đang null (sẽ được Hibernate khởi tạo lười)", managedDocument.getId());
            }
            if (managedBuyer.getPurchasedDocuments() == null) {
                log.warn("Danh sách purchasedDocuments của user {} đang null (sẽ được Hibernate khởi tạo lười)", managedBuyer.getId());
            }

            // Thêm quan hệ nếu chưa tồn tại
            if (!managedDocument.getBuyers().contains(managedBuyer)) {
                managedDocument.getBuyers().add(managedBuyer);
                log.info("Thêm user {} vào danh sách buyers của document {}", managedBuyer.getId(), managedDocument.getId());
            } else {
                log.info("User {} đã có trong danh sách buyers của document {}", managedBuyer.getId(), managedDocument.getId());
            }

            if (!managedBuyer.getPurchasedDocuments().contains(managedDocument)) {
                managedBuyer.getPurchasedDocuments().add(managedDocument);
                log.info("Thêm document {} vào danh sách purchasedDocuments của user {}", managedDocument.getId(), managedBuyer.getId());
            } else {
                log.info("Document {} đã có trong danh sách purchasedDocuments của user {}", managedDocument.getId(), managedBuyer.getId());
            }
            
            // Lưu cả hai entity để cập nhật mối quan hệ
            documentRepository.save(managedDocument);
            userRepository.save(managedBuyer);
            
            log.info("Cập nhật thành công mối quan hệ Many-to-Many giữa user {} và document {}", 
                    managedBuyer.getId(), managedDocument.getId());
            
        } catch (Exception e) {
            log.error("Lỗi khi cập nhật mối quan hệ Many-to-Many: {}", e.getMessage(), e);
            throw e;
        }
    }

    /**
     * Tạo mã giao dịch unique
     */
    private String generateTransactionId() {
        return "DOC_" + System.currentTimeMillis() + "_" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }
}
