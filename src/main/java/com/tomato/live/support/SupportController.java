package com.tomato.live.support;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.tomato.live.auth.Caller;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
class SupportController {
    record Ask(@NotBlank @Size(max = 1000) @JsonAlias({"message", "query", "text", "q"}) String question, @JsonAlias("orderId") UUID orderId) {}

    private final SupportService support;

    SupportController(SupportService support) {
        this.support = support;
    }

    @Operation(summary = "Ask \"where is my order?\", \"why is it late?\" or a general question",
            description = "Without order_id the customer's latest open order is used. tool_calls shows the data the answer is based on. A general answer has no tool calls and no status.")
    @PostMapping("/api/support/ask")
    SupportService.Answer ask(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody Ask body) {
        return support.ask(Caller.of(jwt), body.question(), body.orderId());
    }
}
