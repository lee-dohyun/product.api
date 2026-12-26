package com.dh.product.service.qna;

import java.time.Instant;
import java.util.NoSuchElementException;
import java.util.UUID;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.dh.product.audit.AdminAuditLogger;
import com.dh.product.config.AdminPrincipal;
import com.dh.product.config.PartnerPrincipal;
import com.dh.product.domain.Product;
import com.dh.product.domain.ProductQuestion;
import com.dh.product.domain.QuestionAnswerRole;
import com.dh.product.domain.QuestionStatus;
import com.dh.product.repository.ProductQuestionRepository;
import com.dh.product.repository.ProductRepository;

/**
 * 상품 Q&amp;A DB 쓰기 트랜잭션 경계 컴포넌트 (gateway#461).
 *
 * <p>원격 알림 발송({@code AuthApiClient})은 절대 이 클래스 안에 두지 않는다.
 * 트랜잭션 커밋 이후 {@link ProductQuestionService} 가 호출한다.
 */
@Component
public class ProductQuestionStore {

    private final ProductQuestionRepository questionRepository;
    private final ProductRepository productRepository;
    private final AdminAuditLogger auditLogger;

    public ProductQuestionStore(
            ProductQuestionRepository questionRepository,
            ProductRepository productRepository,
            AdminAuditLogger auditLogger) {
        this.questionRepository = questionRepository;
        this.productRepository = productRepository;
        this.auditLogger = auditLogger;
    }

    public record AnsweredQuestionResult(ProductQuestion question, String productName) {
    }

    @Transactional
    public ProductQuestion create(
            Long productId,
            String userId,
            String authorDisplayName,
            String title,
            String content,
            boolean secret) {
        Product product = productRepository.findById(productId)
                .orElseThrow(() -> new NoSuchElementException("상품을 찾을 수 없습니다: " + productId));
        if (!product.isPubliclyVisible()) {
            throw new NoSuchElementException("상품을 찾을 수 없습니다: " + productId);
        }
        return questionRepository.saveAndFlush(
                new ProductQuestion(productId, userId, authorDisplayName, title, content, secret));
    }

    @Transactional
    public void deleteByOwner(UUID publicId, String userId) {
        ProductQuestion question = questionRepository.findByPublicId(publicId)
                .orElseThrow(() -> new NoSuchElementException("문의를 찾을 수 없습니다: " + publicId));
        // 소유자 불일치는 존재 여부 노출을 막기 위해 404 로 응답한다(~/msa/AGENTS.md §3).
        if (!question.getUserId().equals(userId)) {
            throw new NoSuchElementException("문의를 찾을 수 없습니다: " + publicId);
        }
        if (question.getStatus() == QuestionStatus.ANSWERED) {
            throw new IllegalStateException("답변이 완료된 문의는 삭제할 수 없습니다.");
        }
        questionRepository.delete(question);
        questionRepository.flush();
    }

    @Transactional
    public AnsweredQuestionResult answerByAdmin(UUID publicId, String answerContent, AdminPrincipal admin) {
        ProductQuestion question = questionRepository.findByPublicId(publicId)
                .orElseThrow(() -> new NoSuchElementException("문의를 찾을 수 없습니다: " + publicId));
        String productName = productRepository.findById(question.getProductId())
                .map(Product::getName)
                .orElse("");

        question.setAnswerContent(answerContent);
        question.setAnsweredBySub(admin != null ? admin.actorId() : "unknown");
        question.setAnsweredByRole(QuestionAnswerRole.ADMIN);
        question.setAnsweredAt(Instant.now());
        question.setStatus(QuestionStatus.ANSWERED);
        ProductQuestion saved = questionRepository.saveAndFlush(question);

        auditLogger.record(
                admin,
                "QUESTION_ANSWER",
                "QUESTION",
                publicId.toString(),
                "productId=" + saved.getProductId());
        return new AnsweredQuestionResult(saved, productName);
    }

    @Transactional
    public void deleteByAdmin(UUID publicId, AdminPrincipal admin) {
        ProductQuestion question = questionRepository.findByPublicId(publicId)
                .orElseThrow(() -> new NoSuchElementException("문의를 찾을 수 없습니다: " + publicId));
        Long productId = question.getProductId();
        questionRepository.delete(question);
        questionRepository.flush();

        auditLogger.record(
                admin,
                "QUESTION_DELETE",
                "QUESTION",
                publicId.toString(),
                "productId=" + productId);
    }

    @Transactional
    public AnsweredQuestionResult answerByPartner(UUID publicId, String answerContent, PartnerPrincipal partner) {
        ProductQuestion question = questionRepository.findByPublicId(publicId)
                .orElseThrow(() -> new NoSuchElementException("문의를 찾을 수 없습니다: " + publicId));
        Product product = productRepository.findById(question.getProductId())
                .orElseThrow(() -> new NoSuchElementException("문의를 찾을 수 없습니다: " + publicId));
        // 타 판매자 상품의 문의는 존재 여부를 드러내지 않도록 404 로 응답한다.
        if (product.getSeller() == null || !product.getSeller().getId().equals(partner.sellerId())) {
            throw new NoSuchElementException("문의를 찾을 수 없습니다: " + publicId);
        }

        question.setAnswerContent(answerContent);
        question.setAnsweredBySub(partner.actor());
        question.setAnsweredByRole(QuestionAnswerRole.SELLER);
        question.setAnsweredAt(Instant.now());
        question.setStatus(QuestionStatus.ANSWERED);
        ProductQuestion saved = questionRepository.saveAndFlush(question);

        auditLogger.recordPartner(
                partner,
                "PARTNER_QUESTION_ANSWER",
                "QUESTION",
                publicId.toString(),
                "sellerId=" + partner.sellerId() + ", productId=" + saved.getProductId());
        return new AnsweredQuestionResult(saved, product.getName());
    }
}
