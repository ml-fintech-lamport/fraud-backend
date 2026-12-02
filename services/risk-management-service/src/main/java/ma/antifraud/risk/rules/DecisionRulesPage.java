package ma.antifraud.risk.rules;

import java.util.List;

/** Active rule and version history come from the same database snapshot. Active is null before initialization. */
public record DecisionRulesPage(DecisionRule active, List<DecisionRule> content,
        int page, int size, long totalElements, long totalPages) {
    public DecisionRulesPage {
        content = List.copyOf(content);
    }
}
