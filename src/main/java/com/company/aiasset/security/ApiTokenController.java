package com.company.aiasset.security;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/tokens")
public class ApiTokenController {
    private final ApiTokenService tokens;

    public ApiTokenController(ApiTokenService tokens) {
        this.tokens = tokens;
    }

    public record CreateRequest(String name, List<String> scopes, Integer expiresInDays) {}

    @GetMapping
    public List<ApiTokenService.TokenView> list(CurrentUser current) {
        return tokens.list(current.user());
    }

    @PostMapping
    public ResponseEntity<ApiTokenService.TokenView> create(@RequestBody CreateRequest request, CurrentUser current) {
        var token = tokens.create(current.user(), request.name(), request.scopes(), request.expiresInDays());
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(token);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revoke(@PathVariable UUID id, CurrentUser current) {
        tokens.revoke(id, current.user());
    }
}
