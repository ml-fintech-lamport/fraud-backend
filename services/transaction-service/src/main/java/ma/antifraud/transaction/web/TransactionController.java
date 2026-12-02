package ma.antifraud.transaction.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import ma.antifraud.transaction.evaluation.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/transactions")
public class TransactionController {
    private final TransactionEvaluationService evaluations;
    private final TransactionQueries queries;
    public TransactionController(TransactionEvaluationService evaluations, TransactionQueries queries) {
        this.evaluations = evaluations;
        this.queries = queries;
    }
    public record EvaluateBody(@NotBlank @Size(max=100) String transactionId,
            @NotBlank @Pattern(regexp="C-[0-9]{1,10}") String customerId,
            @NotNull @DecimalMin(value="0", inclusive=false) @Digits(integer=15, fraction=4) BigDecimal amount,
            @NotBlank @Pattern(regexp="[A-Z]{3}") String currency, @NotNull Instant timestamp,
            @NotEmpty @Size(max=512) Map<String, Double> features) {}

    @PostMapping("/evaluate")
    DecisionResponse evaluate(@RequestHeader("Idempotency-Key") String key, @Valid @RequestBody EvaluateBody body,
            HttpServletRequest request) {
        return evaluations.evaluate(key, new EvaluationRequest(body.transactionId(), body.customerId(), body.amount(),
            body.currency(), body.timestamp(), body.features()), (String) request.getAttribute("traceId"));
    }
    @GetMapping("/{transactionId}")
    TransactionQueries.TransactionView get(@PathVariable String transactionId) { return queries.get(transactionId); }
    @GetMapping
    TransactionQueries.TransactionPage list(@RequestParam(required=false) TransactionQueries.Status status,
            @RequestParam(required=false) String customerId,
            @RequestParam(defaultValue="0") int page, @RequestParam(defaultValue="20") int size) {
        return queries.list(status, customerId, page, size);
    }
}
