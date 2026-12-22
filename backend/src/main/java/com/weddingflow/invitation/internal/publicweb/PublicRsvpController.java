package com.weddingflow.invitation.internal.publicweb;

import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.micrometer.core.instrument.MeterRegistry;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;

import com.weddingflow.invitation.internal.app.InvitationPrincipal;
import com.weddingflow.invitation.internal.app.RsvpService;
import com.weddingflow.invitation.internal.publicweb.PublicRsvpDtos.RsvpPageResponse;
import com.weddingflow.invitation.internal.publicweb.PublicRsvpDtos.RsvpSubmissionRequest;
import com.weddingflow.platform.web.ProblemTypes;
import com.weddingflow.shared.ProblemType;

/**
 * The public RSVP (API.md §B7; RSVP-1…10, D-22): the only controller under {@code /api/v1/public}
 * (LLD §11.2 R5). The household comes from the resolved link ({@link InvitationTokenFilter}),
 * never from the request. Every saved submission counts once in {@value #SUBMISSIONS}{@code {link}}
 * ({@code household} or {@code personal}; OPERATIONS §7.3), after the service returned, so a
 * transient-error retry inside the service isn't counted twice and a refused one isn't counted.
 */
@RestController
@RequestMapping("/api/v1/public/rsvp")
@Tag(name = "public-rsvp")
@SecurityRequirement(name = "invitationToken")
class PublicRsvpController {

    /** Saved public RSVP submissions (OPERATIONS §7.3). */
    static final String SUBMISSIONS = "weddingflow.rsvp.submissions";

    private final RsvpService rsvp;
    private final MeterRegistry meters;

    PublicRsvpController(RsvpService rsvp, MeterRegistry meters) {
        this.rsvp = rsvp;
        this.meters = meters;
    }

    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "getPublicRsvp", summary = "The household's RSVP page",
            description = "Authorization: Invitation <token> (D-22). The wedding's public details, the household's "
                    + "members with their answers and the active meal options; closed = the deadline passed. The "
                    + "first load marks the invitation OPENED. Every unusable link (malformed, unknown, revoked, "
                    + "regenerated, the wedding no longer PLANNING) is the same 404 invalid-invitation (RSVP-7).")
    @ProblemTypes({ProblemType.INVALID_INVITATION, ProblemType.RATE_LIMITED, ProblemType.TEMPORARILY_UNAVAILABLE,
            ProblemType.INTERNAL_ERROR})
    RsvpPageResponse getPublicRsvp(@Parameter(hidden = true) @AuthenticationPrincipal InvitationPrincipal principal) {
        return RsvpPageResponse.of(rsvp.page(principal));
    }

    @PutMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "submitPublicRsvp", summary = "Save the household's answers",
            description = "Every member except plus-ones answered once; plusOnes is the full desired set (RSVP-4). "
                    + "rsvpVersion must be the page's: a stale form, or a household changed under it, gets 409 "
                    + "stale-rsvp (reload). After the deadline 409 rsvp-closed (RSVP-5). No Idempotency-Key: "
                    + "rsvpVersion makes a replay harmless. Returns the saved page with the new rsvpVersion.")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.INVALID_INVITATION, ProblemType.PAYLOAD_TOO_LARGE,
            ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.STALE_RSVP, ProblemType.RSVP_CLOSED,
            ProblemType.RATE_LIMITED, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    RsvpPageResponse submitPublicRsvp(@Parameter(hidden = true) @AuthenticationPrincipal InvitationPrincipal principal,
                                      @RequestBody RsvpSubmissionRequest request) {
        RsvpPageResponse saved = RsvpPageResponse.of(rsvp.submit(principal, request.toSubmission()));
        meters.counter(SUBMISSIONS, "link", principal.personal() ? "personal" : "household").increment();
        return saved;
    }
}
