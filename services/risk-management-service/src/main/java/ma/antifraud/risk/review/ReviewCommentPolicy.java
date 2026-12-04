package ma.antifraud.risk.review;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import static ma.antifraud.risk.review.ReviewException.Code.*;

/** Explicit allowlist until the shared no-personal-data comment contract is agreed. */
@Component
public class ReviewCommentPolicy {
    private final Set<String> allowed;

    public ReviewCommentPolicy(@Value("${risk.review.allowed-comments:}") String configuredComments) {
        allowed = Arrays.stream(configuredComments.split(","))
            .map(String::strip).filter(value -> !value.isEmpty())
            .map(ReviewCommentPolicy::normalize).collect(Collectors.toUnmodifiableSet());
    }

    static String normalize(String comment) {
        if (comment == null || comment.isBlank() || comment.length() > 500
                || comment.codePoints().anyMatch(Character::isISOControl)) {
            throw new ReviewException(INVALID_COMMENT);
        }
        return comment.strip();
    }

    void requireAllowed(String comment) {
        if (allowed.isEmpty()) throw new ReviewException(COMMENT_POLICY_UNAVAILABLE);
        if (!allowed.contains(comment)) throw new ReviewException(INVALID_COMMENT);
    }
}
