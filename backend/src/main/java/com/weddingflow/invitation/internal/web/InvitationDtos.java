package com.weddingflow.invitation.internal.web;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;

import com.weddingflow.invitation.internal.app.DisplayState;
import com.weddingflow.invitation.internal.app.InvitationService;
import com.weddingflow.invitation.internal.app.InvitationService.RevealedLink;
import com.weddingflow.invitation.internal.app.InvitationView;
import com.weddingflow.invitation.internal.app.PersonalInvitationView;
import com.weddingflow.invitation.internal.app.SendSummary;
import com.weddingflow.shared.Page;

/** Request and response bodies of API.md §B6. No contact address and no token, except in {@link InvitationLinkResponse}. */
final class InvitationDtos {

    private InvitationDtos() {
    }

    /** Body of the {@code …/search} operations (G-4, D-66): the name search stays out of URLs. */
    @Schema(name = "SearchRequest")
    record SearchRequest(@Schema(requiredMode = RequiredMode.REQUIRED, minLength = 2, maxLength = 100,
            description = "Name search: a substring of the normalized name (GST-6)") String q) {
    }

    enum DeliveryStatus { NOT_SENT, SENDING, SENT, FAILED }

    @Schema(name = "Invitation")
    record InvitationResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID id,
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID householdId,
            @Schema(requiredMode = RequiredMode.REQUIRED) String householdName,
            @Schema(requiredMode = RequiredMode.REQUIRED) boolean hasContactEmail,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "REVOKED > RESPONDED > OPENED > deliveryStatus (INV-3)") DisplayState displayState,
            @Schema(requiredMode = RequiredMode.REQUIRED) DeliveryStatus deliveryStatus,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) Instant lastSentAt,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"},
                    description = "A PROBLEM_TYPES §6 code while deliveryStatus is FAILED, else null (G-2)")
            String lastFailureCode,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) Instant firstOpenedAt,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) Instant lastRespondedAt,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) Instant revokedAt,
            @Schema(requiredMode = RequiredMode.REQUIRED) int tokenGeneration,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "Household members now, erased (anonymized) members excluded (G-5, D-84)")
            int memberCount,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "Of them, answered attending (G-5)") int attendingCount,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "The link was removed for good (erasure, deletion, a move out or retention; "
                            + "PRV-2, D-77): shown as REVOKED, and it can't be regenerated (D-86)")
            boolean anonymized,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "D-106: \"each adult answers separately\" is on for this household")
            boolean personalLinks,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "D-106: while personalLinks is on, one entry per member who may have a personal "
                            + "link (an un-erased adult who isn't a plus-one); else empty")
            List<PersonalInvitationResponse> personalInvitations) {

        static InvitationResponse of(InvitationView v) {
            return new InvitationResponse(v.id(), v.householdId(), v.householdName(), v.hasContactEmail(),
                    v.displayState(), DeliveryStatus.valueOf(v.deliveryStatus()), v.lastSentAt(), v.lastFailureCode(),
                    v.firstOpenedAt(), v.lastRespondedAt(), v.revokedAt(), v.tokenGeneration(), v.memberCount(),
                    v.attendingCount(), v.anonymized(), v.personalLinks(),
                    v.personalInvitations().stream().map(PersonalInvitationResponse::of).toList());
        }
    }

    @Schema(name = "PersonalInvitation", description = "D-106: one adult's own link. No email address, no token")
    record PersonalInvitationResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}, format = "uuid",
                    description = "null until the link is first issued (by copy link, send or regenerate)") UUID id,
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID guestId,
            @Schema(requiredMode = RequiredMode.REQUIRED) String firstName,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) String lastName,
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "The person has an email address")
            boolean hasEmail,
            @Schema(requiredMode = RequiredMode.REQUIRED) int plusOneAllowance,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "REVOKED > RESPONDED > OPENED > deliveryStatus (INV-3)") DisplayState displayState,
            @Schema(requiredMode = RequiredMode.REQUIRED) DeliveryStatus deliveryStatus,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) Instant lastSentAt,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) String lastFailureCode,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) Instant firstOpenedAt,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) Instant lastRespondedAt,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) Instant revokedAt,
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "0 while never issued") int tokenGeneration,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "Removed for good (erasure, anonymization): can't be regenerated") boolean anonymized,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"boolean", "null"},
                    description = "The person's current answer; null = none yet") Boolean attending) {

        static PersonalInvitationResponse of(PersonalInvitationView v) {
            return new PersonalInvitationResponse(v.id().orElse(null), v.guestId(), v.firstName(),
                    v.lastName().orElse(null), v.hasEmail(), v.plusOneAllowance(), v.displayState(),
                    DeliveryStatus.valueOf(v.deliveryStatus()), v.lastSentAt(), v.lastFailureCode(),
                    v.firstOpenedAt(), v.lastRespondedAt(), v.revokedAt(), v.tokenGeneration(), v.anonymized(),
                    v.attending().orElse(null));
        }
    }

    @Schema(name = "SetPersonalLinksRequest")
    record SetPersonalLinksRequest(
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "D-106: \"each adult answers separately\" on or off") Boolean enabled) {
    }

    @Schema(name = "RsvpSubmissionView")
    record SubmissionResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID id,
            @Schema(requiredMode = RequiredMode.REQUIRED) Instant submittedAt,
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "Which link generation was used")
            int tokenGeneration,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"array", "null"},
                    description = "One entry per changed field, plus-ones included; null once scrubbed (PRV-3). "
                            + "For a VIEWER, dietaryNotes entries are left out (D-57, D-67)")
            List<SubmissionChange> changes,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}, format = "uuid",
                    description = "D-106: the person whose personal link answered; null = the household link")
            UUID personalGuestId,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"object", "null"},
                    description = "D-125: the wedding member who recorded this answer in the portal; null = the "
                            + "guest answered through a link")
            RecordedByResponse recordedBy) {

        static SubmissionResponse of(InvitationService.SubmissionView v) {
            return new SubmissionResponse(v.id(), v.submittedAt(), v.tokenGeneration(),
                    v.changes().map(cs -> cs.stream().map(c -> new SubmissionChange(c.guestId(), c.field(), c.from(),
                            c.to())).toList()).orElse(null), v.personalGuestId().orElse(null),
                    v.recordedBy().map(r -> new RecordedByResponse(r.userId(), r.displayName().orElse(null),
                            r.formerMember())).orElse(null));
        }
    }

    @Schema(name = "RsvpRecordedBy")
    record RecordedByResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID userId,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"},
                    description = "The member's name; null when they are no longer a member or their account has "
                            + "no name") String displayName,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "They are no longer a member of the wedding") boolean formerMember) {

        @Override
        public String toString() {
            return "RecordedByResponse[userId=" + userId + ", formerMember=" + formerMember + "]";
        }
    }

    @Schema(name = "RsvpSubmissionChange")
    record SubmissionChange(@Schema(requiredMode = RequiredMode.REQUIRED) UUID guestId,
                            @Schema(requiredMode = RequiredMode.REQUIRED,
                                    description = "attending, mealOptionId, dietaryNotes, firstName, lastName, ageGroup "
                                            + "or broughtByGuestId (D-106: a plus-one's bringer)")
                            String field,
                            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) String from,
                            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) String to) {
    }

    @Schema(name = "PageRsvpSubmissionView")
    record SubmissionPage(@Schema(requiredMode = RequiredMode.REQUIRED) List<SubmissionResponse> items,
                          @Schema(requiredMode = RequiredMode.REQUIRED) int page,
                          @Schema(requiredMode = RequiredMode.REQUIRED) int size,
                          @Schema(requiredMode = RequiredMode.REQUIRED) long totalItems) {

        static SubmissionPage of(Page<InvitationService.SubmissionView> page) {
            return new SubmissionPage(page.items().stream().map(SubmissionResponse::of).toList(), page.page(),
                    page.size(), page.totalItems());
        }
    }

    @Schema(name = "PageInvitation")
    record InvitationPage(@Schema(requiredMode = RequiredMode.REQUIRED) List<InvitationResponse> items,
                          @Schema(requiredMode = RequiredMode.REQUIRED) int page,
                          @Schema(requiredMode = RequiredMode.REQUIRED) int size,
                          @Schema(requiredMode = RequiredMode.REQUIRED) long totalItems) {

        static InvitationPage of(Page<InvitationView> page) {
            return new InvitationPage(page.items().stream().map(InvitationResponse::of).toList(), page.page(),
                    page.size(), page.totalItems());
        }
    }

    @Schema(name = "SendInvitationsRequest")
    record SendInvitationsRequest(
            @Schema(description = "Household invitations; distinct. Required unless guestIds has an item; "
                    + "1–500 ids in all") List<UUID> invitationIds,
            @Schema(description = "D-106: personal links, by the person's guest id; distinct") List<UUID> guestIds) {
    }

    @Schema(name = "SendInvitationsResponse")
    record SendInvitationsResponse(@Schema(requiredMode = RequiredMode.REQUIRED) UUID requestId,
                                   @Schema(requiredMode = RequiredMode.REQUIRED,
                                           description = "Household invitations queued") List<UUID> queued,
                                   @Schema(requiredMode = RequiredMode.REQUIRED) List<SkippedInvitation> skipped,
                                   @Schema(requiredMode = RequiredMode.REQUIRED,
                                           description = "D-106: guests whose personal link was queued")
                                   List<UUID> queuedGuests) {

        static SendInvitationsResponse of(SendSummary s) {
            return new SendInvitationsResponse(s.requestId(), s.queued(),
                    s.skipped().stream().map(k -> new SkippedInvitation(k.invitationId(), k.reason(), k.guestId()))
                            .toList(), s.queuedGuests());
        }
    }

    @Schema(name = "SkippedInvitation")
    record SkippedInvitation(@Schema(requiredMode = RequiredMode.REQUIRED,
                                     description = "The household invitation (for a personal link: its household's)")
                             UUID invitationId,
                             @Schema(requiredMode = RequiredMode.REQUIRED) SendSummary.SkipReason reason,
                             @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}, format = "uuid",
                                     description = "D-106: the person of a skipped personal link; null for a "
                                             + "household link") UUID guestId) {
    }

    @Schema(name = "InvitationLink")
    record InvitationLinkResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "<app>/rsvp#<43 base64url characters>; never cached or logged") String url,
            @Schema(requiredMode = RequiredMode.REQUIRED) int tokenGeneration) {

        static InvitationLinkResponse of(RevealedLink link) {
            return new InvitationLinkResponse(link.url(), link.tokenGeneration());
        }

        @Override
        public String toString() {
            return "InvitationLinkResponse[url redacted]";
        }
    }
}
