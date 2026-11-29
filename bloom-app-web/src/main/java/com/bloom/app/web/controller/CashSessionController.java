package com.bloom.app.web.controller;

import com.bloom.app.api.dto.request.cashsession.CloseCashSessionRequest;
import com.bloom.app.api.dto.request.cashsession.OpenCashSessionRequest;
import com.bloom.app.api.dto.response.ApiResponse;
import com.bloom.app.api.dto.response.cashsession.CashReconciliationResponse;
import com.bloom.app.api.dto.response.cashsession.CashMovementResponse;
import com.bloom.app.api.dto.response.cashsession.CashSessionResponse;
import com.bloom.app.api.helper.PagingHelper;
import com.bloom.app.api.helper.ResponseHelper;
import com.bloom.app.domain.enums.CashSessionStatus;
import com.bloom.app.service.CashSessionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Validated
@RestController
@RequestMapping("/api/cash-sessions")
@RequiredArgsConstructor
public class CashSessionController {
    private static final String NO_OPEN_SESSION_MESSAGE =
        "No cash session is currently open";

    private final CashSessionService cashSessionService;

    @PostMapping("/open")
    @Operation(summary = "Open the global cash session")
    public ResponseEntity<ApiResponse<CashSessionResponse>> openSession(
            @Valid @RequestBody OpenCashSessionRequest request) {
        return ResponseHelper.created(
            "Cash session opened successfully", cashSessionService.openSession(request));
    }

    @GetMapping("/current")
    @Operation(
        summary = "Get the globally open cash session",
        description = "Returns the open cash session when present. Because this is a zero-or-one "
            + "state, HTTP 200 with data null is returned when no session is open."
    )
    public ResponseEntity<ApiResponse<CashSessionResponse>> getCurrentSession() {
        return cashSessionService.getCurrentSession()
            .map(ResponseHelper::ok)
            .orElseGet(() -> ResponseHelper.ok(NO_OPEN_SESSION_MESSAGE, null));
    }

    @GetMapping
    @Operation(
        summary = "List cash session history",
        description = "Returns a one-based paginated history ordered by openedAt DESC, id DESC. "
            + "Client-supplied sort values are ignored."
    )
    public ResponseEntity<ApiResponse<Page<CashSessionResponse>>> getSessionHistory(
            @RequestParam(required = false)
            @Parameter(
                description = "Optional exact status filter",
                schema = @Schema(allowableValues = {"OPEN", "CLOSED"})
            )
            String status,
            Pageable pageable) {
        return ResponseHelper.ok(cashSessionService.getSessionHistory(
            parseStatus(status), PagingHelper.toPageRequest(pageable)));
    }

    @GetMapping("/{sessionId}")
    @Operation(summary = "Get cash session details")
    public ResponseEntity<ApiResponse<CashSessionResponse>> getSessionDetails(
            @PathVariable @Positive Long sessionId) {
        return ResponseHelper.ok(cashSessionService.getSessionDetails(sessionId));
    }

    @GetMapping("/{sessionId}/movements")
    @Operation(
        summary = "Get a cash session's movement history",
        description = "Returns recorded drawer movements in one-based pages, ordered by "
            + "recordedAt DESC, id DESC. Source status and a GET URL indicate whether the "
            + "source can be opened. Reversals include the original movement ID when found "
            + "in the same session. For full-session totals, use the expected-cash endpoint."
    )
    public ResponseEntity<ApiResponse<Page<CashMovementResponse>>> getSessionMovements(
            @PathVariable @Positive Long sessionId,
            Pageable pageable) {
        return ResponseHelper.ok(cashSessionService.getSessionMovements(
            sessionId, PagingHelper.toPageRequest(pageable)));
    }

    @GetMapping("/{sessionId}/expected-cash")
    @Operation(summary = "Read cash-session reconciliation totals from the ledger")
    public ResponseEntity<ApiResponse<CashReconciliationResponse>> calculateExpectedCash(
            @PathVariable @Positive Long sessionId) {
        return ResponseHelper.ok(cashSessionService.calculateExpectedCash(sessionId));
    }

    @PostMapping("/{sessionId}/close")
    @Operation(summary = "Close and reconcile the global cash session")
    public ResponseEntity<ApiResponse<CashSessionResponse>> closeSession(
            @PathVariable @Positive Long sessionId,
            @Valid @RequestBody CloseCashSessionRequest request) {
        return ResponseHelper.ok(cashSessionService.closeSession(sessionId, request));
    }

    private CashSessionStatus parseStatus(String status) {
        if (status == null) {
            return null;
        }
        try {
            return CashSessionStatus.valueOf(status);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException(
                "status must be one of: OPEN, CLOSED", exception);
        }
    }
}
