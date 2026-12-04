package ma.antifraud.risk.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.Map;
import ma.antifraud.risk.assessment.*;
import ma.antifraud.risk.review.*;
import ma.antifraud.risk.rules.*;
import org.springframework.web.bind.annotation.*;

@RestController
public class RiskController {
    private final RiskAssessmentService assessments;
    private final ReviewCaseService reviews;
    private final DecisionRulesService rules;

    public RiskController(RiskAssessmentService assessments, ReviewCaseService reviews, DecisionRulesService rules) {
        this.assessments = assessments;
        this.reviews = reviews;
        this.rules = rules;
    }

    public record AssessBody(@NotBlank @Size(max=100) String transactionId,
            @NotBlank @Size(max=30) String customerId, @NotEmpty @Size(max=512) Map<String, Double> features) {}
    public record AssessmentResponse(String transactionId, String decision, Double fraudProbability,
            Double uncertainty, String modelVersion, String reason) {}
    public record CloseBody(@NotNull ReviewCase.FinalDecision finalDecision, @NotBlank @Size(max=500) String comment) {}

    @PostMapping("/internal/risk/assess")
    AssessmentResponse assess(@Valid @RequestBody AssessBody body, HttpServletRequest request) {
        var result = assessments.assess(new AssessmentRequest(body.transactionId(), body.customerId(), body.features()), trace(request));
        return new AssessmentResponse(result.transactionId(), result.decision().name(), result.probability(),
            result.uncertainty(), result.modelVersion(), result.reason().name());
    }

    @GetMapping("/api/v1/review-cases")
    ReviewPage reviews(@RequestParam(required=false) ReviewCase.Status status,
            @RequestParam(defaultValue="0") int page, @RequestParam(defaultValue="20") int size) {
        return reviews.list(status, page, size);
    }
    @GetMapping("/api/v1/review-cases/{id}")
    ReviewCase review(@PathVariable long id) { return reviews.get(id); }
    @PostMapping("/api/v1/review-cases/{id}/claim")
    ReviewCase claim(@PathVariable long id) { return reviews.claim(id); }
    @PutMapping("/api/v1/review-cases/{id}")
    ReviewCase close(@PathVariable long id, @Valid @RequestBody CloseBody body, HttpServletRequest request) {
        return reviews.close(id, body.finalDecision(), body.comment(), trace(request));
    }
    @GetMapping("/api/v1/decision-rules")
    DecisionRulesPage rules(@RequestParam(defaultValue="0") int page, @RequestParam(defaultValue="20") int size) {
        return rules.list(page, size);
    }
    @PutMapping("/api/v1/decision-rules")
    DecisionRule update(@RequestBody RuleThresholds body, HttpServletRequest request) {
        return rules.update(body, trace(request));
    }
    private String trace(HttpServletRequest request) { return (String) request.getAttribute("traceId"); }
}
