package com.company.aiasset.storage;

import com.company.aiasset.security.CurrentUser;
import com.company.aiasset.user.User;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/admin/storage")
public class StorageSettingsController {
    private final StorageSettingsService settings;

    public StorageSettingsController(StorageSettingsService settings) {
        this.settings = settings;
    }

    public record PathRequest(String path) {}

    @GetMapping
    public StorageSettingsService.Settings get(CurrentUser current) {
        requireAdmin(current);
        return settings.get();
    }

    @PostMapping("/test")
    public StorageSettingsService.Probe test(@RequestBody PathRequest request, CurrentUser current) {
        requireAdmin(current);
        return settings.test(request.path());
    }

    @PutMapping
    public StorageSettingsService.Settings save(@RequestBody PathRequest request, CurrentUser current) {
        requireAdmin(current);
        return settings.save(request.path(), current.user().getId());
    }

    private void requireAdmin(CurrentUser current) {
        if (!current.hasRole(User.Role.ADMIN)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅管理员可配置附件存储");
        }
    }
}
