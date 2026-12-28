package com.weddingflow.invitation.internal.web;

import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;

import com.weddingflow.invitation.internal.app.DisplayState;
import com.weddingflow.invitation.internal.app.InvitationService;
import com.weddingflow.invitation.internal.app.InvitationService.ListQuery;
import com.weddingflow.invitation.internal.app.InvitationSort;
import com.weddingflow.invitation.internal.app.PersonalInvitationService;
import com.weddingflow.invitation.internal.app.RsvpService;
import com.weddingflow.invitation.internal.publicweb.PublicRsvpDtos.RsvpPageResponse;
import com.weddingflow.invitation.internal.publicweb.PublicRsvpDtos.RsvpSubmissionRequest;
import com.weddingflow.invitation.internal.web.InvitationDtos.InvitationLinkResponse;
import com.weddingflow.invitation.internal.web.InvitationDtos.InvitationPage;
import com.weddingflow.invitation.internal.web.InvitationDtos.InvitationResponse;
import com.weddingflow.invitation.internal.web.InvitationDtos.PersonalInvitationResponse;
import com.weddingflow.invitation.internal.web.InvitationDtos.SearchRequest;
import com.weddingflow.invitation.internal.web.InvitationDtos.SendInvitationsRequest;
import com.weddingflow.invitation.internal.web.InvitationDtos.SendInvitationsResponse;
import com.weddingflow.invitation.internal.web.InvitationDtos.SetPersonalLinksRequest;
import com.weddingflow.invitation.internal.web.InvitationDtos.SubmissionPage;
import com.weddingflow.platform.idempotency.IdempotencyKey;
import com.weddingflow.platform.web.ProblemTypes;
import com.weddingflow.shared.FieldErrorCode;
import com.weddingflow.shared.FieldErrors;
import com.weddingflow.shared.ProblemType;
import com.weddingflow.shared.WeddingId;

/** Invitations (API.md §B6; INV-3…INV-7, J3, RSVP-9). The public RSVP (§B7) is in {@code publicweb}. */
@RestController
@RequestMapping("/api/v1/weddings/{weddingId}/invitations")
@Tag(name = "invitation")
class InvitationController {

    static final int DEFAULT_SIZE = 50;
    static final int MAX_SIZE = 100;

    private static final Map<String, InvitationSort[]> SORTS = Map.of(
            "householdName", new InvitationSort[] {InvitationSort.HOUSEHOLD_NAME_ASC, InvitationSort.HOUSEHOLD_NAME_DESC},
            "lastSentAt", new InvitationSort[] {InvitationSort.LAST_SENT_AT_ASC, InvitationSort.LAST_SENT_AT_DESC},
            "lastRespondedAt",
            new InvitationSort[] {InvitationSort.LAST_RESPONDED_AT_ASC, InvitationSort.LAST_RESPONDED_AT_DESC});

    private final InvitationService invitations;
    private final PersonalInvitationService personal;
    private final RsvpService rsvp;

    InvitationController(InvitationService invitations, PersonalInvitationService personal, RsvpService rsvp) {
        this.invitations = invitations;
        this.personal = personal;
        this.rsvp = rsvp;
    }

    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "listInvitations",
            summary = "Invitations with their display state, one page (sort: householdName, lastSentAt, lastRespondedAt)",
            description = "state (repeatable) filters by display state: REVOKED > RESPONDED > OPENED > deliveryStatus. "
                    + "Timestamps sort null last in both directions.")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.NOT_FOUND,
            ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    InvitationPage listInvitations(@PathVariable UUID weddingId,
                                   @RequestParam(required = false) List<DisplayState> state,
                                   @RequestParam(required = false) UUID householdId,
                                   @RequestParam(required = false) Integer page,
                                   @RequestParam(required = false) Integer size,
                                   @RequestParam(required = false) String sort) {
        return list(weddingId, state, householdId, Optional.empty(), page, size, sort);
    }

    @PostMapping(path = "/search", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.OK)
    @Operation(operationId = "searchInvitations", summary = "Invitations whose household name contains q (read-only)",
            description = "As listInvitations, plus the household-name search q in the body, so names never "
                    + "appear in a URL (G-4, D-66).")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.TEMPORARILY_UNAVAILABLE,
            ProblemType.INTERNAL_ERROR})
    InvitationPage searchInvitations(@PathVariable UUID weddingId,
                                     @RequestParam(required = false) List<DisplayState> state,
                                     @RequestParam(required = false) UUID householdId,
                                     @RequestParam(required = false) Integer page,
                                     @RequestParam(required = false) Integer size,
                                     @RequestParam(required = false) String sort,
                                     @RequestBody SearchRequest request) {
        return list(weddingId, state, householdId, Optional.of(request.q() == null ? "" : request.q()), page, size,
                sort);
    }

    @GetMapping(path = "/{invitationId}", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "getInvitation", summary = "One invitation with its display state")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.NOT_FOUND, ProblemType.TEMPORARILY_UNAVAILABLE,
            ProblemType.INTERNAL_ERROR})
    InvitationResponse getInvitation(@PathVariable UUID weddingId, @PathVariable UUID invitationId) {
        return InvitationResponse.of(invitations.get(WeddingId.of(weddingId), invitationId));
    }

    @GetMapping(path = "/{invitationId}/submissions", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "listRsvpSubmissions", summary = "The household's RSVP history, newest first (RSVP-9)",
            description = "One entry per accepted submission, also when nothing changed. Scrubbed entries "
                    + "(erasure, anonymization) show changes: null. For a VIEWER, dietaryNotes changes are left "
                    + "out (D-57, D-67).")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.NOT_FOUND,
            ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    SubmissionPage listRsvpSubmissions(@PathVariable UUID weddingId, @PathVariable UUID invitationId,
                                       @RequestParam(required = false) Integer page,
                                       @RequestParam(required = false) Integer size) {
        int p = page(page);
        int s = size(size);
        return SubmissionPage.of(invitations.submissions(WeddingId.of(weddingId), invitationId, p, s));
    }

    // ---- D-125: the couple records an answer --------------------------------------------------------

    @GetMapping(path = "/{invitationId}/rsvp", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "getRecordedRsvp", summary = "The household's RSVP form, to record an answer (D-125)",
            description = "EDITOR or OWNER (the form carries dietary notes, D-57). The same RsvpPage the household's "
                    + "link shows, always for the whole household (scope HOUSEHOLD), also when its adults have "
                    + "personal links (D-106). closed says the deadline passed; the couple can still record. "
                    + "Doesn't mark the invitation OPENED. An erased or retained household → 409 conflict (code "
                    + "ANONYMIZED).")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN, ProblemType.NOT_FOUND, ProblemType.CONFLICT,
            ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    ResponseEntity<RsvpPageResponse> getRecordedRsvp(@PathVariable UUID weddingId, @PathVariable UUID invitationId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(RsvpPageResponse.of(rsvp.recordForm(WeddingId.of(weddingId), invitationId)));
    }

    @PutMapping(path = "/{invitationId}/rsvp", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "recordRsvp", summary = "Record or change the household's answers (D-125)",
            description = "EDITOR or OWNER, on a wedding in planning. The body is the public RsvpSubmission and the "
                    + "save is the household link's (same validation, history, RsvpSubmitted), so the dashboard and "
                    + "seating react as to a guest's answer. Also after the RSVP deadline, with the link revoked or "
                    + "regenerated, and on a household with personal links (it answers for everyone). The history "
                    + "entry names the member (recordedBy). No confirmation email goes to the guests "
                    + "(confirmationEmailSent is false). rsvpVersion must be the form's: otherwise 409 stale-rsvp "
                    + "(reload). No Idempotency-Key: rsvpVersion makes a replay harmless. An erased or retained "
                    + "household → 409 conflict (code ANONYMIZED).")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.WEDDING_ARCHIVED,
            ProblemType.WEDDING_NOT_PLANNING, ProblemType.STALE_RSVP, ProblemType.CONFLICT,
            ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    ResponseEntity<RsvpPageResponse> recordRsvp(@PathVariable UUID weddingId, @PathVariable UUID invitationId,
                                                @RequestBody RsvpSubmissionRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(RsvpPageResponse.of(rsvp.record(WeddingId.of(weddingId), invitationId,
                        request.toSubmission())));
    }

    @PostMapping(path = "/send", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(operationId = "sendInvitations",
            summary = "Queue invitation emails for the selected households and personal links",
            description = "Asynchronous (INV-4): each queued invitation is SENDING until its email's outcome moves "
                    + "it to SENT or FAILED. Revoked invitations, invitations FAILED with LINK_UNREADABLE (they need a "
                    + "regenerate, D-86), households without a contact email and invitations already SENDING are "
                    + "skipped and reported, not errors. D-106: guestIds sends personal links to the persons' own "
                    + "email addresses (issued now when never issued); a person whose household has personal links "
                    + "off, or who isn't an un-erased adult who isn't a plus-one, is skipped as NOT_ELIGIBLE. Idempotency-Key is required (D-33): a "
                    + "retry with the same key and body replays the first response without sending again; the same "
                    + "key with another body → 422. Keys expire after 24 h; a key reused after that is a new request, "
                    + "which re-sends SENT and FAILED invitations. At most 30 requests an hour per wedding (API.md "
                    + "§A8 W2; a replay is free) → 429 with Retry-After.",
            parameters = @Parameter(name = IdempotencyKey.HEADER, in = ParameterIn.HEADER, required = true,
                    schema = @Schema(type = "string", maxLength = 255, pattern = "^[A-Za-z0-9._:-]+$")))
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.WEDDING_ARCHIVED,
            ProblemType.WEDDING_NOT_PLANNING, ProblemType.IDEMPOTENCY_KEY_REUSED, ProblemType.RATE_LIMITED,
            ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    SendInvitationsResponse sendInvitations(@PathVariable UUID weddingId,
                                            @Parameter(hidden = true)
                                            @RequestHeader(value = IdempotencyKey.HEADER, required = false) String key,
                                            @RequestBody SendInvitationsRequest request) {
        IdempotencyKey idempotencyKey = IdempotencyKey.parse(key);
        return SendInvitationsResponse.of(invitations.send(WeddingId.of(weddingId), idempotencyKey,
                request.invitationIds(), request.guestIds()));
    }

    @PostMapping(path = "/{invitationId}/link", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.OK)
    @Operation(operationId = "revealInvitationLink", summary = "Copy a household's link (decrypted on demand, audited)",
            description = "EDITOR or OWNER (INV-5). A POST, so it is never prefetched or cached; the response is "
                    + "no-store. Every reveal is audited (LINK_REVEALED). At most 300 an hour per user (API.md §A8 "
                    + "W5) → 429 with Retry-After.")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN, ProblemType.NOT_FOUND,
            ProblemType.WEDDING_ARCHIVED, ProblemType.WEDDING_NOT_PLANNING, ProblemType.INVITATION_REVOKED,
            ProblemType.RATE_LIMITED, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    ResponseEntity<InvitationLinkResponse> revealInvitationLink(@PathVariable UUID weddingId,
                                                                @PathVariable UUID invitationId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(InvitationLinkResponse.of(invitations.revealLink(WeddingId.of(weddingId), invitationId)));
    }

    @PostMapping(path = "/{invitationId}/regenerate", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.OK)
    @Operation(operationId = "regenerateInvitationLink", summary = "Replace a household's link with a new one",
            description = "The previous link stops working at once (INV-6); a queued email is cancelled and a "
                    + "SENDING invitation goes back to NOT_SENT. Reveal or send the new link separately. Audited "
                    + "(LINK_REGENERATED). A link removed for good by erasure or retention → 409 conflict "
                    + "(code ANONYMIZED).")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN, ProblemType.NOT_FOUND,
            ProblemType.WEDDING_ARCHIVED, ProblemType.WEDDING_NOT_PLANNING, ProblemType.CONFLICT,
            ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    InvitationResponse regenerateInvitationLink(@PathVariable UUID weddingId, @PathVariable UUID invitationId) {
        return InvitationResponse.of(invitations.regenerate(WeddingId.of(weddingId), invitationId));
    }

    @PostMapping(path = "/{invitationId}/revoke", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.OK)
    @Operation(operationId = "revokeInvitationLink", summary = "Revoke a household's link",
            description = "The link stops working at once (INV-6); a queued email is cancelled and a SENDING "
                    + "invitation goes back to NOT_SENT. Audited (LINK_REVOKED). Also 200 when already revoked.")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN, ProblemType.NOT_FOUND,
            ProblemType.WEDDING_ARCHIVED, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    InvitationResponse revokeInvitationLink(@PathVariable UUID weddingId, @PathVariable UUID invitationId) {
        return InvitationResponse.of(invitations.revoke(WeddingId.of(weddingId), invitationId));
    }

    // ---- D-106: personal links -------------------------------------------------------------------

    @PutMapping(path = "/{invitationId}/personal-links", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "setPersonalLinks", summary = "Switch \"each adult answers separately\" on or off",
            description = "D-106. On: every adult of the household who isn't a plus-one can get a personal link "
                    + "that answers only for them and their own plus-ones (copy, send or regenerate issues it). Off: "
                    + "every personal link of the household stops working at once and its queued email is "
                    + "cancelled; answers stay. The household link always answers for everyone. Turning it on "
                    + "needs a wedding in planning. Audited (PERSONAL_LINKS_ENABLED / PERSONAL_LINKS_DISABLED).")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.WEDDING_ARCHIVED,
            ProblemType.WEDDING_NOT_PLANNING, ProblemType.CONFLICT, ProblemType.TEMPORARILY_UNAVAILABLE,
            ProblemType.INTERNAL_ERROR})
    InvitationResponse setPersonalLinks(@PathVariable UUID weddingId, @PathVariable UUID invitationId,
                                        @RequestBody SetPersonalLinksRequest request) {
        if (request.enabled() == null) {
            throw FieldErrors.single("/enabled", FieldErrorCode.REQUIRED, "Required.");
        }
        return InvitationResponse.of(invitations.setPersonalLinks(WeddingId.of(weddingId), invitationId,
                request.enabled()));
    }

    @PostMapping(path = "/{invitationId}/personal/{guestId}/link", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.OK)
    @Operation(operationId = "revealPersonalInvitationLink", summary = "Copy one adult's personal link (D-106)",
            description = "EDITOR or OWNER, as revealInvitationLink: issued now when never issued, decrypted on "
                    + "demand, no-store, audited (LINK_REVEALED), at most 300 an hour per user (W5). Personal links "
                    + "off → 409 conflict (code PERSONAL_LINKS_OFF); a child, an infant, a plus-one or an erased "
                    + "member → 409 conflict (code NOT_ELIGIBLE).")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN, ProblemType.NOT_FOUND,
            ProblemType.WEDDING_ARCHIVED, ProblemType.WEDDING_NOT_PLANNING, ProblemType.INVITATION_REVOKED,
            ProblemType.CONFLICT, ProblemType.RATE_LIMITED, ProblemType.TEMPORARILY_UNAVAILABLE,
            ProblemType.INTERNAL_ERROR})
    ResponseEntity<InvitationLinkResponse> revealPersonalInvitationLink(@PathVariable UUID weddingId,
                                                                        @PathVariable UUID invitationId,
                                                                        @PathVariable UUID guestId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(InvitationLinkResponse.of(
                personal.revealLink(WeddingId.of(weddingId), invitationId, guestId)));
    }

    @PostMapping(path = "/{invitationId}/personal/{guestId}/regenerate", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.OK)
    @Operation(operationId = "regeneratePersonalInvitationLink",
            summary = "Replace one adult's personal link with a new one (D-106)",
            description = "As regenerateInvitationLink: the previous link stops at once (INV-6), a queued email is "
                    + "cancelled, audited (LINK_REGENERATED); issues the first link when never issued. Removed for "
                    + "good → 409 conflict (code ANONYMIZED); personal links off or not eligible → 409 conflict "
                    + "(PERSONAL_LINKS_OFF, NOT_ELIGIBLE).")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN, ProblemType.NOT_FOUND,
            ProblemType.WEDDING_ARCHIVED, ProblemType.WEDDING_NOT_PLANNING, ProblemType.CONFLICT,
            ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    PersonalInvitationResponse regeneratePersonalInvitationLink(@PathVariable UUID weddingId,
                                                                @PathVariable UUID invitationId,
                                                                @PathVariable UUID guestId) {
        return PersonalInvitationResponse.of(personal.regenerate(WeddingId.of(weddingId), invitationId, guestId));
    }

    @PostMapping(path = "/{invitationId}/personal/{guestId}/revoke", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.OK)
    @Operation(operationId = "revokePersonalInvitationLink", summary = "Revoke one adult's personal link (D-106)",
            description = "As revokeInvitationLink: the link stops at once (INV-6), a queued email is cancelled, "
                    + "audited (LINK_REVOKED). Also 200 when never issued or already revoked.")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN, ProblemType.NOT_FOUND,
            ProblemType.WEDDING_ARCHIVED, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    PersonalInvitationResponse revokePersonalInvitationLink(@PathVariable UUID weddingId,
                                                            @PathVariable UUID invitationId,
                                                            @PathVariable UUID guestId) {
        return PersonalInvitationResponse.of(personal.revoke(WeddingId.of(weddingId), invitationId, guestId));
    }

    // ---- helpers ------------------------------------------------------------------------------

    private InvitationPage list(UUID weddingId, List<DisplayState> state, UUID householdId,
                                Optional<String> nameQuery, Integer page, Integer size, String sort) {
        int p = page(page);
        int s = size(size);
        Set<DisplayState> states = state == null || state.isEmpty() ? Set.of() : EnumSet.copyOf(state);
        return InvitationPage.of(invitations.list(WeddingId.of(weddingId),
                new ListQuery(states, Optional.ofNullable(householdId), nameQuery), sort(sort), p, s));
    }

    private static int page(Integer page) {
        int p = page == null ? 0 : page;
        if (p < 0) {
            throw FieldErrors.single("#/query/page", FieldErrorCode.OUT_OF_RANGE, "page must be 0 or more.");
        }
        return p;
    }

    private static int size(Integer size) {
        int s = size == null ? DEFAULT_SIZE : size;
        if (s < 1 || s > MAX_SIZE) {
            throw FieldErrors.single("#/query/size", FieldErrorCode.OUT_OF_RANGE, "size must be between 1 and 100.");
        }
        return s;
    }

    /** {@code sort=<field>[,asc|desc]} (one field); unknown → 400 {@code UNKNOWN_VALUE}. */
    private static InvitationSort sort(String raw) {
        if (raw == null || raw.isBlank()) {
            return InvitationSort.HOUSEHOLD_NAME_ASC;
        }
        String[] parts = raw.split(",", -1);
        InvitationSort[] options = SORTS.get(parts[0].strip());
        if (options == null || parts.length > 2) {
            throw FieldErrors.single("#/query/sort", FieldErrorCode.UNKNOWN_VALUE, "Unknown sort.");
        }
        if (parts.length == 1 || parts[1].strip().equalsIgnoreCase("asc")) {
            return options[0];
        }
        if (parts[1].strip().equalsIgnoreCase("desc")) {
            return options[1];
        }
        throw FieldErrors.single("#/query/sort", FieldErrorCode.UNKNOWN_VALUE, "Unknown sort direction.");
    }
}
