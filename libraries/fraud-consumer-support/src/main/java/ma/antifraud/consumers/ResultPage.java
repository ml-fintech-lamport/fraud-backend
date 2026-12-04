package ma.antifraud.consumers;

import java.util.List;

public record ResultPage<T>(List<T> content, int page, int size, long totalElements, long totalPages) {
    public ResultPage(List<T> content, int page, int size, long count) {
        this(content, page, size, count, count / size + (count % size == 0 ? 0 : 1));
    }
    public static void validate(int page, int size, int maxSize) {
        if (page < 0 || size < 1 || size > maxSize) throw new IllegalArgumentException("Invalid page or size");
    }
}
