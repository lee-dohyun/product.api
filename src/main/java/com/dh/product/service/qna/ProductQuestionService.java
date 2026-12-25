package com.dh.product.service.qna;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;

import com.dh.product.config.AdminPrincipal;
import com.dh.product.config.PartnerPrincipal;
import com.dh.product.domain.Product;
import com.dh.product.domain.ProductQuestion;
import com.dh.product.domain.QuestionStatus;
import com.dh.product.dto.ProductQuestionDtos.AdminQuestionResponse;
import com.dh.product.dto.ProductQuestionDtos.AnswerQuestionRequest;
import com.dh.product.dto.ProductQuestionDtos.CreateQuestionRequest;
import com.dh.product.dto.ProductQuestionDtos.MyQuestionResponse;
import com.dh.product.dto.ProductQuestionDtos.PartnerQuestionResponse;
import com.dh.product.dto.ProductQuestionDtos.ProductQuestionResponse;
import com.dh.product.repository.ProductQuestionRepository;
import com.dh.product.repository.ProductRepository;
import com.dh.product.service.AuthApiClient;
import com.dh.product.service.AuthApiClient.NotificationResult;
import com.dh.product.service.qna.ProductQuestionStore.AnsweredQuestionResult;

import jakarta.persistence.criteria.Predicate;

/**
 * 상품 Q&amp;A 비즈니스 로직 (gateway#461).
 *
 * <p><b>트랜잭션 경계 주의</b>: 이 클래스에는 {@code @Transactional} 을 두지 않는다.
 * DB 쓰기는 {@link ProductQuestionStore} 가 커밋하고, 답변 알림({@link AuthApiClient})은
 * 커밋 이후에 호출한다.
 */
@Service
public class ProductQuestionService {

    private static final Logger log = LoggerFactory.getLogger(ProductQuestionService.class);

    private static final int MAX_TITLE_LENGTH = 200;
    private static final int MAX_CONTENT_LENGTH = 2000;
    private static final int MAX_ANSWER_LENGTH = 2000;
    private static final int MAX_DISPLAY_NAME_LENGTH = 64;
    private static final int MAX_NOTIFICATION_BODY_LENGTH = 120;

    private final ProductQuestionRepository questionRepository;
    private final ProductRepository productRepository;
    private final ProductQuestionStore questionStore;
    private final AuthApiClient authApiClient;

    public ProductQuestionService(
            ProductQuestionRepository questionRepository,
            ProductRepository productRepository,
            ProductQuestionStore questionStore,
            AuthApiClient authApiClient) {
        this.questionRepository = questionRepository;
        this.productRepository = productRepository;
        this.questionStore = questionStore;
        this.authApiClient = authApiClient;
    }

    public Page<ProductQuestionResponse> listPublic(Long productId, String callerUserId, Pageable pageable) {
        return questionRepository.findByProductIdOrderByCreatedAtDescIdDesc(productId, pageable)
                .map(q -> ProductQuestionResponse.fromPublic(q, callerUserId));
    }

    public ProductQuestionResponse create(
            Long productId,
            String userId,
            String decodedUserName,
            CreateQuestionRequest request) {
        if (request == null) {
            throw new InvalidQuestionRequestException("문의 요청 본문이 비어 있습니다.");
        }
        String title = normalizeAndValidate(request.title(), MAX_TITLE_LENGTH, "문의 제목");
        String content = normalizeAndValidate(request.content(), MAX_CONTENT_LENGTH, "문의 내용");
        boolean secret = Boolean.TRUE.equals(request.secret());
        String displayName = resolveDisplayName(decodedUserName);

        ProductQuestion saved = questionStore.create(productId, userId, displayName, title, content, secret);
        return ProductQuestionResponse.fromPublic(saved, userId);
    }

    public Page<MyQuestionResponse> listMine(String userId, Pageable pageable) {
        Page<ProductQuestion> page = questionRepository.findByUserIdOrderByCreatedAtDescIdDesc(userId, pageable);
        Map<Long, String> names = loadProductNames(
                page.getContent().stream().map(ProductQuestion::getProductId).toList());
        return page.map(q -> MyQuestionResponse.from(q, names.getOrDefault(q.getProductId(), "")));
    }

    public void deleteMine(UUID publicId, String userId) {
        questionStore.deleteByOwner(publicId, userId);
    }

    public Page<AdminQuestionResponse> listForAdmin(String rawStatus, Long productId, Pageable pageable) {
        QuestionStatus status = parseStatus(rawStatus);
        Specification<ProductQuestion> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (status != null) {
                predicates.add(cb.equal(root.get("status"), status));
            }
            if (productId != null) {
                predicates.add(cb.equal(root.get("productId"), productId));
            }
            return cb.and(predicates.toArray(Predicate[]::new));
        };
        PageRequest sorted = PageRequest.of(
                pageable.getPageNumber(),
                pageable.getPageSize(),
                Sort.by(Sort.Direction.DESC, "createdAt").and(Sort.by(Sort.Direction.DESC, "id")));
        Page<ProductQuestion> page = questionRepository.findAll(spec, sorted);
        Map<Long, String> names = loadProductNames(
                page.getContent().stream().map(ProductQuestion::getProductId).toList());
        return page.map(q -> AdminQuestionResponse.from(q, names.getOrDefault(q.getProductId(), "")));
    }

    public AdminQuestionResponse answerByAdmin(UUID publicId, AnswerQuestionRequest request, AdminPrincipal admin) {
        String answerContent = validateAnswer(request);
        AnsweredQuestionResult result = questionStore.answerByAdmin(publicId, answerContent, admin);
        notifyAnswered(result.question(), result.productName());
        return AdminQuestionResponse.from(result.question(), result.productName());
    }

    public void deleteByAdmin(UUID publicId, AdminPrincipal admin) {
        questionStore.deleteByAdmin(publicId, admin);
    }

    public Page<PartnerQuestionResponse> listForPartner(Long sellerId, String rawStatus, Pageable pageable) {
        QuestionStatus status = parseStatus(rawStatus);
        Page<ProductQuestion> page = status == null
                ? questionRepository.findBySellerId(sellerId, pageable)
                : questionRepository.findBySellerIdAndStatus(sellerId, status, pageable);
        Map<Long, String> names = loadProductNames(
                page.getContent().stream().map(ProductQuestion::getProductId).toList());
        return page.map(q -> PartnerQuestionResponse.from(q, names.getOrDefault(q.getProductId(), "")));
    }

    public PartnerQuestionResponse answerByPartner(
            UUID publicId,
            AnswerQuestionRequest request,
            PartnerPrincipal partner) {
        String answerContent = validateAnswer(request);
        AnsweredQuestionResult result = questionStore.answerByPartner(publicId, answerContent, partner);
        notifyAnswered(result.question(), result.productName());
        return PartnerQuestionResponse.from(result.question(), result.productName());
    }

    private void notifyAnswered(ProductQuestion question, String productName) {
        String summary = (productName != null && !productName.isBlank())
                ? "[" + productName + "] " + question.getTitle()
                : question.getTitle();
        String body = truncate(summary, MAX_NOTIFICATION_BODY_LENGTH);
        String linkUrl = "https://product.posselect.com/products/" + question.getProductId() + "#qna";
        String dedupKey = "question-answered:" + question.getPublicId();
        try {
            NotificationResult result = authApiClient.createNotification(
                    question.getUserId(),
                    "PRODUCT_QUESTION_ANSWERED",
                    "상품 Q&A 답변이 등록되었습니다",
                    body,
                    linkUrl,
                    dedupKey);
            if (result == NotificationResult.FAILED || result == NotificationResult.MEMBER_NOT_FOUND) {
                log.warn("Q&A 답변 알림 미발송: questionId={} result={}", question.getPublicId(), result);
            }
        } catch (RuntimeException e) {
            // 알림 장애가 답변 저장 API 를 실패시키지 않도록 경고만 남긴다.
            log.warn("Q&A 답변 알림 호출 중 예외: questionId={} reason={}", question.getPublicId(), e.getMessage());
        }
    }

    private Map<Long, String> loadProductNames(Collection<Long> productIds) {
        if (productIds.isEmpty()) {
            return Map.of();
        }
        return productRepository.findAllById(productIds).stream()
                .collect(Collectors.toMap(Product::getId, Product::getName, (a, b) -> a));
    }

    private static String validateAnswer(AnswerQuestionRequest request) {
        if (request == null) {
            throw new InvalidQuestionRequestException("답변 요청 본문이 비어 있습니다.");
        }
        return normalizeAndValidate(request.answerContent(), MAX_ANSWER_LENGTH, "답변 내용");
    }

    private static String normalizeAndValidate(String raw, int maxLen, String label) {
        String trimmed = raw == null ? "" : raw.trim();
        if (trimmed.isEmpty()) {
            throw new InvalidQuestionRequestException(label + "을(를) 입력해 주세요.");
        }
        if (trimmed.length() > maxLen) {
            throw new InvalidQuestionRequestException(label + "은(는) " + maxLen + "자를 초과할 수 없습니다.");
        }
        return trimmed;
    }

    private static QuestionStatus parseStatus(String rawStatus) {
        if (rawStatus == null || rawStatus.isBlank()) {
            return null;
        }
        try {
            return QuestionStatus.valueOf(rawStatus.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new InvalidQuestionRequestException("유효하지 않은 문의 상태입니다: " + rawStatus);
        }
    }

    private static String resolveDisplayName(String decodedUserName) {
        String candidate = decodedUserName != null && !decodedUserName.isBlank() ? decodedUserName.trim() : "고객";
        return candidate.length() <= MAX_DISPLAY_NAME_LENGTH
                ? candidate
                : candidate.substring(0, MAX_DISPLAY_NAME_LENGTH);
    }

    private static String truncate(String text, int maxLen) {
        if (text == null) {
            return "";
        }
        return text.length() <= maxLen ? text : text.substring(0, maxLen);
    }
}
