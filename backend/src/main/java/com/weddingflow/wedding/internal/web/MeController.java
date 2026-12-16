package com.weddingflow.wedding.internal.web;

import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import com.weddingflow.platform.web.ProblemTypes;
import com.weddingflow.shared.ProblemType;
import com.weddingflow.wedding.internal.app.MeService;
import com.weddingflow.wedding.internal.app.MeView;

/** Identity and account endpoints hosted by {@code wedding} (API.md §B1, LLD §3.2). */
@RestController
@RequestMapping("/api/v1/users")
@Tag(name = "wedding")
class MeController {

    private final MeService meService;

    MeController(MeService meService) {
        this.meService = meService;
    }

    @GetMapping(path = "/me", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "getMe",
            summary = "The signed-in user's profile, workspaces and weddings",
            description = "Provisions the profile and personal workspace on first use (IAM-3) and "
                    + "bootstraps the __Host-XSRF-TOKEN cookie (API.md §A10).")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    Me getMe() {
        return toResponse(meService.me());
    }

    private static Me toResponse(MeView view) {
        var profile = view.profile();
        return new Me(
                new Me.MeUser(profile.id().value(), profile.displayName().orElse(null),
                        profile.email().orElse(null), profile.emailVerified(), profile.locale()),
                view.workspaces().stream()
                        .map(w -> new Me.MeWorkspace(w.id().value(), w.name(), w.kind(), w.role()))
                        .toList(),
                view.weddings().stream()
                        .map(w -> new Me.MeWedding(w.id(), w.displayName(), w.eventDate(), w.status(), w.role(),
                                w.inMyWorkspace()))
                        .toList());
    }
}
