package ma.antifraud.risk.review;

import java.util.List;

/** Service-local pagination view, not a replacement for B's shared DTO module. */
public record ReviewPage(List<ReviewCase> content, int page, int size, long totalElements, long totalPages) {
    public ReviewPage { content = List.copyOf(content); }
}
