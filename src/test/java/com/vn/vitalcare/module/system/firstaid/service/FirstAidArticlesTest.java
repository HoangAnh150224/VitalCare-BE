package com.vn.vitalcare.module.system.firstaid.service;

import com.vn.vitalcare.module.system.firstaid.api.dto.FirstAidRequests;
import com.vn.vitalcare.module.system.firstaid.repo.FirstAidArticleRepository;
import com.vn.vitalcare.module.system.firstaid.repo.FirstAidHistoryRepository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.vn.vitalcare.domain.system.firstaid.FirstAidArticle;
import com.vn.vitalcare.domain.system.firstaid.FirstAidArticleHistory;
import com.vn.vitalcare.domain.system.firstaid.FirstAidCategory;
import com.vn.vitalcare.domain.system.firstaid.FirstAidStatus;
import com.vn.vitalcare.module.security.user.service.UserService;
import com.vn.vitalcare.shared.exception.ConflictException;
import com.vn.vitalcare.shared.exception.FieldValidationException;
import com.vn.vitalcare.shared.security.Permissions;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

class FirstAidArticlesTest {

    private static final long NURSE = 21L;
    private static final long DOCTOR = 22L;

    private FirstAidArticleRepository articles;
    private final List<FirstAidArticleHistory> steps = new ArrayList<>();
    private final List<Object> audited = new ArrayList<>();
    private FirstAidArticles service;
    private FirstAidArticle article;

    @BeforeEach
    void setUp() {
        articles = mock(FirstAidArticleRepository.class);
        FirstAidHistoryRepository history = mock(FirstAidHistoryRepository.class);
        when(history.findSteps(5L)).thenAnswer(call -> steps.reversed());
        when(articles.save(any(FirstAidArticle.class))).thenAnswer(call -> {
            FirstAidArticle saved = call.getArgument(0);
            if (saved.getId() == null) {
                saved.setId(5L);
            }
            article = saved;
            return saved;
        });
        when(articles.lockLive(5L)).thenAnswer(call -> Optional.ofNullable(article));
        when(history.save(any(FirstAidArticleHistory.class))).thenAnswer(call -> {
            steps.add(call.getArgument(0));
            return call.getArgument(0);
        });
        // What the public reads: the steps that published the article's published revision, newest first.
        when(history.findPublished()).thenAnswer(call -> steps.reversed().stream()
                .filter(step -> article.getPublishedRevision() != null
                        && article.getStatus() != FirstAidStatus.PAUSED
                        && step.getRevision() == article.getPublishedRevision()
                        && step.getToStatus() == FirstAidStatus.PUBLISHED)
                .toList());
        service = new FirstAidArticles(articles, history, mock(UserService.class),
                Clock.fixed(Instant.parse("2026-10-30T03:00:00Z"), ZoneOffset.UTC), audited::add);
    }

    @Test
    @DisplayName("KAN-133: create, edit, publish, pause, reopen and archive each reach the activity log")
    void everyStepIsAudited() {
        signIn(DOCTOR, "ROLE_CLINIC_ADMIN", Permissions.FIRST_AID_ARTICLES_WRITE, Permissions.FIRST_AID_ARTICLES_REVIEW);
        service.create(content("Hướng dẫn"));
        service.update(5L, content("Hướng dẫn mới"));
        service.publish(5L, null);
        service.pause(5L);
        service.resume(5L);
        service.archive(5L, null);
        List<com.vn.vitalcare.shared.audit.AuditEvent> events = audited.stream()
                .map(com.vn.vitalcare.shared.audit.AuditEvent.class::cast).toList();
        assertEquals(List.of("create", "update", "publish", "pause", "resume", "archive"),
                events.stream().map(com.vn.vitalcare.shared.audit.AuditEvent::action).toList());
        assertTrue(events.stream().allMatch(event -> "first_aid_articles".equals(event.entityType())
                && Long.valueOf(5L).equals(event.entityId())));
        assertEquals("Hướng dẫn", events.get(1).before().get("title"));
        assertEquals("Hướng dẫn mới", events.get(1).after().get("title"));
        assertEquals("published", events.get(3).before().get("status"));
        assertEquals("paused", events.get(3).after().get("status"));
    }

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void clinicAdminPublishesOwnDraftWithoutReview() {
        signIn(DOCTOR, "ROLE_CLINIC_ADMIN", Permissions.FIRST_AID_ARTICLES_WRITE, Permissions.FIRST_AID_ARTICLES_REVIEW);
        service.create(content("Hướng dẫn"));
        assertTrue(service.actions(article).contains("publish"));
        service.publish(5L, null);
        assertEquals(FirstAidStatus.PUBLISHED, article.getStatus());
        assertNull(article.getReviewerId());
        assertEquals("Hướng dẫn", service.publishedOne(5L).getTitle());
    }

    @Test
    void pauseAndResumeKeepVersionAndRecordHistory() {
        signIn(DOCTOR, "ROLE_CLINIC_ADMIN", Permissions.FIRST_AID_ARTICLES_WRITE, Permissions.FIRST_AID_ARTICLES_REVIEW);
        service.create(content("Hướng dẫn"));
        assertThrows(ConflictException.class, () -> service.pause(5L));
        service.publish(5L, null);
        var publishedAt = article.getPublishedAt();
        assertTrue(service.actions(article).contains("pause"));
        service.pause(5L);
        assertEquals(FirstAidStatus.PAUSED, article.getStatus());
        assertTrue(service.published(null, null).isEmpty());
        assertTrue(service.actions(article).contains("resume"));
        assertTrue(!service.actions(article).contains("edit"));
        assertThrows(ConflictException.class, () -> service.update(5L, content("Changed")));
        service.resume(5L);
        assertEquals(1, article.getRevision());
        assertEquals(1, article.getPublishedRevision());
        assertEquals(publishedAt, article.getPublishedAt());
        assertEquals("Hướng dẫn", service.publishedOne(5L).getTitle());
        assertEquals(FirstAidStatus.PAUSED, steps.get(steps.size() - 1).getFromStatus());
        assertThrows(ConflictException.class, () -> service.resume(5L));
        signIn(NURSE, Permissions.FIRST_AID_ARTICLES_WRITE);
        assertTrue(!service.actions(article).contains("pause"));
    }

    @Test
    @DisplayName("draft → review → approved by somebody else → published; every step is in the history")
    void wholeLife() {
        signIn(NURSE, Permissions.FIRST_AID_ARTICLES_WRITE);
        service.create(content("Khó thở"));
        service.submit(5L);

        signIn(DOCTOR, Permissions.FIRST_AID_ARTICLES_WRITE, Permissions.FIRST_AID_ARTICLES_REVIEW);
        service.approve(5L, new FirstAidRequests.Decision("Đúng hướng dẫn"));
        service.publish(5L, null);

        assertEquals(FirstAidStatus.PUBLISHED, article.getStatus());
        assertEquals(1, article.getPublishedRevision());
        assertEquals(DOCTOR, article.getReviewerId());
        assertEquals(List.of(FirstAidStatus.DRAFT, FirstAidStatus.PENDING_REVIEW, FirstAidStatus.REVIEWED,
                FirstAidStatus.PUBLISHED), steps.stream().map(FirstAidArticleHistory::getToStatus).toList());
        assertEquals("Khó thở", service.publishedOne(5L).getTitle());
    }

    @Test
    @DisplayName("an author cannot approve or send back their own content")
    void notOwnReview() {
        signIn(DOCTOR, Permissions.FIRST_AID_ARTICLES_WRITE, Permissions.FIRST_AID_ARTICLES_REVIEW);
        service.create(content("Sốt"));
        service.submit(5L);

        assertThrows(ConflictException.class, () -> service.approve(5L, null));
        assertThrows(ConflictException.class, () -> service.reject(5L, new FirstAidRequests.Decision("x")));
        assertTrue(!service.actions(article).contains("approve"));
    }

    @Test
    @DisplayName("somebody who edited the draft cannot approve it either, even though another started it")
    void editorIsNotAReviewer() {
        signIn(DOCTOR, Permissions.FIRST_AID_ARTICLES_WRITE, Permissions.FIRST_AID_ARTICLES_REVIEW);
        service.create(content("Sốt"));
        signIn(NURSE, Permissions.FIRST_AID_ARTICLES_WRITE);
        service.update(5L, content("Sốt (sửa một chữ)"));
        assertEquals(DOCTOR, article.getAuthorId());
        service.submit(5L);

        signIn(DOCTOR, Permissions.FIRST_AID_ARTICLES_REVIEW);
        assertThrows(ConflictException.class, () -> service.approve(5L, null));
        signIn(31L, Permissions.FIRST_AID_ARTICLES_REVIEW);
        service.approve(5L, null);
        assertEquals(FirstAidStatus.REVIEWED, article.getStatus());
    }

    @Test
    @DisplayName("sending back needs a reason, and returns the article to its author as a draft")
    void reject() {
        signIn(NURSE, Permissions.FIRST_AID_ARTICLES_WRITE);
        service.create(content("Ngất"));
        service.submit(5L);

        signIn(DOCTOR, Permissions.FIRST_AID_ARTICLES_REVIEW);
        assertThrows(FieldValidationException.class, () -> service.reject(5L, new FirstAidRequests.Decision(" ")));
        service.reject(5L, new FirstAidRequests.Decision("Thiếu bước gọi 115"));

        assertEquals(FirstAidStatus.DRAFT, article.getStatus());
        assertEquals("Thiếu bước gọi 115", article.getReviewNote());
    }

    @Test
    @DisplayName("editing a published article starts the next revision; the public keeps the published one until it is replaced")
    void editPublished() {
        publishedByReview("Bỏng nhẹ");

        signIn(NURSE, Permissions.FIRST_AID_ARTICLES_WRITE);
        service.update(5L, content("Bỏng nhẹ (bản mới)"));
        assertEquals(FirstAidStatus.DRAFT, article.getStatus());
        assertEquals(2, article.getRevision());
        assertNull(article.getReviewerId());
        assertEquals("Bỏng nhẹ", service.publishedOne(5L).getTitle());

        service.submit(5L);
        signIn(DOCTOR, Permissions.FIRST_AID_ARTICLES_REVIEW);
        service.approve(5L, null);
        service.publish(5L, null);
        assertEquals("Bỏng nhẹ (bản mới)", service.publishedOne(5L).getTitle());
    }

    @Test
    @DisplayName("content waiting for review cannot be edited, and only approved content is published")
    void wrongOrder() {
        signIn(NURSE, Permissions.FIRST_AID_ARTICLES_WRITE);
        service.create(content("Vết thương"));
        signIn(DOCTOR, Permissions.FIRST_AID_ARTICLES_REVIEW);
        assertThrows(ConflictException.class, () -> service.publish(5L, null));
        assertThrows(ConflictException.class, () -> service.approve(5L, null));

        signIn(NURSE, Permissions.FIRST_AID_ARTICLES_WRITE);
        service.submit(5L);
        assertThrows(ConflictException.class, () -> service.update(5L, content("Sửa giữa chừng")));
        assertThrows(ConflictException.class, () -> service.submit(5L));
    }

    @Test
    @DisplayName("archiving takes an article off the public pages")
    void archive() {
        publishedByReview("Khó thở");
        signIn(DOCTOR, Permissions.FIRST_AID_ARTICLES_REVIEW);
        service.archive(5L, new FirstAidRequests.Decision("Đã có bài thay thế"));

        assertEquals(FirstAidStatus.ARCHIVED, article.getStatus());
        assertTrue(service.published(null, null).isEmpty());
        assertThrows(ConflictException.class, () -> service.archive(5L, null));
    }

    @Test
    @DisplayName("the public list filters by category and by words in the title or summary")
    void publicFilters() {
        publishedByReview("Khó thở");
        assertEquals(1, service.published("thở", null).size());
        assertEquals(1, service.published(null, FirstAidCategory.GENERAL).size());
        assertTrue(service.published(null, FirstAidCategory.FEVER).isEmpty());
        assertTrue(service.published("không có", null).isEmpty());
    }

    @Test
    @DisplayName("KAN-129: a title another article in use already has is refused, on create and on edit")
    void duplicateTitle() {
        signIn(NURSE, Permissions.FIRST_AID_ARTICLES_WRITE);
        when(articles.titleTaken("Bỏng nhẹ", FirstAidStatus.ARCHIVED, -1L)).thenReturn(true);
        assertThrows(FieldValidationException.class, () -> service.create(content("  Bỏng nhẹ ")));

        service.create(content("Khó thở"));
        when(articles.titleTaken("Bỏng nhẹ", FirstAidStatus.ARCHIVED, 5L)).thenReturn(true);
        assertThrows(FieldValidationException.class, () -> service.update(5L, content("Bỏng nhẹ")));
        assertEquals("Khó thở", article.getTitle());
    }

    private void publishedByReview(String title) {
        signIn(NURSE, Permissions.FIRST_AID_ARTICLES_WRITE);
        service.create(content(title));
        service.submit(5L);
        signIn(DOCTOR, Permissions.FIRST_AID_ARTICLES_REVIEW);
        service.approve(5L, null);
        service.publish(5L, null);
    }

    private static FirstAidRequests.Content content(String title) {
        return new FirstAidRequests.Content(title, FirstAidCategory.GENERAL, "Tóm tắt",
                "## Việc cần làm ngay\n1. Bình tĩnh", "Gọi 115 khi nguy hiểm", null);
    }

    private static void signIn(long userId, String... permissions) {
        Jwt token = Jwt.withTokenValue("test").header("alg", "none").subject(String.valueOf(userId))
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60)).build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(token,
                java.util.Arrays.stream(permissions).map(SimpleGrantedAuthority::new).toList()));
    }
}
