package com.vn.vitalcare.module.system.firstaid.api.dto;

import com.vn.vitalcare.domain.system.firstaid.FirstAidArticle;
import com.vn.vitalcare.domain.system.firstaid.FirstAidArticleHistory;
import com.vn.vitalcare.domain.system.firstaid.FirstAidCategory;
import com.vn.vitalcare.domain.system.firstaid.FirstAidStatus;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

/** What the first-aid endpoints answer. */
public final class FirstAidResponses {

    private FirstAidResponses() {
    }

    /**
     * An article as staff work it.
     *
     * @param actions the steps the caller may take on it now: {@code edit},
     *                {@code submit}, {@code approve}, {@code reject},
     *                {@code publish}, {@code archive}
     */
    public record Article(
            Long id,
            String title,
            FirstAidCategory category,
            String summary,
            String body,
            String emergencyWarning,
            String videoUrl,
            FirstAidStatus status,
            int revision,
            Long authorId,
            String authorName,
            String reviewerName,
            String reviewNote,
            Integer publishedRevision,
            OffsetDateTime publishedAt,
            Instant updatedAt,
            List<String> actions) {

        public static Article from(FirstAidArticle article, Map<Long, String> names, List<String> actions) {
            return new Article(article.getId(), article.getTitle(), article.getCategory(), article.getSummary(),
                    article.getBody(), article.getEmergencyWarning(), article.getVideoUrl(), article.getStatus(),
                    article.getRevision(),
                    article.getAuthorId(), names.get(article.getAuthorId()), names.get(article.getReviewerId()),
                    article.getReviewNote(), article.getPublishedRevision(), article.getPublishedAt(),
                    article.getUpdatedAt() != null ? article.getUpdatedAt() : article.getCreatedAt(), actions);
        }
    }

    /** One step of an article's history, with the content it left behind. */
    public record Step(
            Long id,
            int revision,
            FirstAidStatus fromStatus,
            FirstAidStatus toStatus,
            String actorName,
            String note,
            OffsetDateTime at,
            String title,
            FirstAidCategory category,
            String summary,
            String body,
            String emergencyWarning,
            String videoUrl) {

        public static Step from(FirstAidArticleHistory step, Map<Long, String> names) {
            return new Step(step.getId(), step.getRevision(), step.getFromStatus(), step.getToStatus(),
                    names.get(step.getActorId()), step.getNote(), step.getAt(), step.getTitle(), step.getCategory(),
                    step.getSummary(), step.getBody(), step.getEmergencyWarning(), step.getVideoUrl());
        }
    }

    /** A published article as anybody reads it: the published revision's content, nothing about who wrote it. */
    public record Published(
            Long id,
            String title,
            FirstAidCategory category,
            String summary,
            String body,
            String emergencyWarning,
            String videoUrl,
            OffsetDateTime publishedAt) {

        public static Published from(FirstAidArticleHistory step) {
            return new Published(step.getArticleId(), step.getTitle(), step.getCategory(), step.getSummary(),
                    step.getBody(), step.getEmergencyWarning(), step.getVideoUrl(), step.getAt());
        }
    }
}
