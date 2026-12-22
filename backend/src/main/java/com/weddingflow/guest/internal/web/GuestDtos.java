package com.weddingflow.guest.internal.web;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;

import com.weddingflow.guest.AgeGroup;
import com.weddingflow.guest.Closeness;
import com.weddingflow.guest.GuestOrigin;
import com.weddingflow.guest.GuestSide;
import com.weddingflow.guest.RelationCategory;
import com.weddingflow.guest.internal.app.GuestInput;
import com.weddingflow.guest.internal.app.HouseholdInput;
import com.weddingflow.guest.internal.app.SoloGuestBatchService;
import com.weddingflow.guest.internal.app.Views.GuestListItemView;
import com.weddingflow.guest.internal.app.Views.GuestView;
import com.weddingflow.guest.internal.app.Views.HouseholdDetailView;
import com.weddingflow.guest.internal.app.Views.MemberView;
import com.weddingflow.guest.internal.domain.GuestRelations;
import com.weddingflow.guest.internal.persistence.GuestRelationSql.LinkRow;
import com.weddingflow.guest.internal.persistence.GuestRelationSql.RelationTypeRow;
import com.weddingflow.guest.internal.persistence.GuestSql.GuestRow;
import com.weddingflow.guest.internal.persistence.GuestSql.HouseholdRow;
import com.weddingflow.guest.internal.persistence.GuestSql.TagRef;
import com.weddingflow.guest.internal.persistence.GuestSql.TagRow;
import com.weddingflow.shared.FieldErrorCode;
import com.weddingflow.shared.FieldErrors;
import com.weddingflow.shared.Page;

/**
 * Request and response bodies of API.md §B4 (households, guests, tags). Optional response fields
 * are present with {@code null} (§A2); unknown request members are rejected (§A2).
 */
final class GuestDtos {

    private GuestDtos() {
    }

    // ---- shared ---------------------------------------------------------------------------------

    @Schema(name = "TagRef")
    record TagRefResponse(@Schema(requiredMode = RequiredMode.REQUIRED) UUID id,
                          @Schema(requiredMode = RequiredMode.REQUIRED) String name) {

        static List<TagRefResponse> of(List<TagRef> tags) {
            return tags.stream().map(t -> new TagRefResponse(t.id(), t.name())).toList();
        }
    }

    /** Body of the {@code …/search} operations (G-4, D-66): the name search stays out of URLs. */
    @Schema(name = "SearchRequest")
    record SearchRequest(@Schema(requiredMode = RequiredMode.REQUIRED, minLength = 2, maxLength = 100,
            description = "Name search: a substring of the normalized name (GST-6)") String q) {
    }

    /**
     * D-116: side, relation and closeness of a new guest; a built-in {@code relation} and a
     * {@code relationTypeId} at once → 400 {@code MUTUALLY_EXCLUSIVE} at {@code prefix/relationTypeId}.
     */
    static GuestRelations relations(GuestSide side, RelationCategory relation, UUID relationTypeId,
                                    Closeness closeness, String prefix) {
        if (relation != null && relationTypeId != null) {
            throw FieldErrors.single(prefix + "/relationTypeId", FieldErrorCode.MUTUALLY_EXCLUSIVE,
                    "Set either relation or relationTypeId, not both.");
        }
        return new GuestRelations(side, relation, relationTypeId, closeness);
    }

    // ---- households -----------------------------------------------------------------------------

    @Schema(name = "Household")
    record HouseholdResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID id,
            @Schema(requiredMode = RequiredMode.REQUIRED) String displayName,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) String contactEmail,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) String contactPhone,
            @Schema(requiredMode = RequiredMode.REQUIRED) int plusOneAllowance,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) String notes,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "Members now, erased (anonymized) members excluded (D-84)") int memberCount,
            @Schema(requiredMode = RequiredMode.REQUIRED) boolean anonymized,
            @Schema(requiredMode = RequiredMode.REQUIRED) long version,
            @Schema(requiredMode = RequiredMode.REQUIRED) Instant createdAt,
            @Schema(requiredMode = RequiredMode.REQUIRED) Instant updatedAt) {

        static HouseholdResponse of(HouseholdRow h) {
            return new HouseholdResponse(h.id(), h.displayName(), h.contactEmail(), h.contactPhone(),
                    h.plusOneAllowance(), h.notes(), h.memberCount(), h.anonymized(), h.version(), h.createdAt(),
                    h.updatedAt());
        }
    }

    @Schema(name = "PageHousehold")
    record HouseholdPage(@Schema(requiredMode = RequiredMode.REQUIRED) List<HouseholdResponse> items,
                         @Schema(requiredMode = RequiredMode.REQUIRED) int page,
                         @Schema(requiredMode = RequiredMode.REQUIRED) int size,
                         @Schema(requiredMode = RequiredMode.REQUIRED) long totalItems) {

        static HouseholdPage of(Page<HouseholdRow> page) {
            return new HouseholdPage(page.items().stream().map(HouseholdResponse::of).toList(), page.page(),
                    page.size(), page.totalItems());
        }
    }

    /** G-1, D-57: {@code dietaryNotes} is always {@code null} when {@code dietaryNotesRedacted}. */
    @Schema(name = "GuestRsvp")
    record GuestRsvpResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) boolean attending,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}, format = "uuid") UUID mealOptionId,
            @Schema(requiredMode = RequiredMode.REQUIRED) Instant answeredAt,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) String dietaryNotes,
            @Schema(requiredMode = RequiredMode.REQUIRED) boolean dietaryNotesRedacted) {
    }

    @Schema(name = "HouseholdMemberDetail", description = "A Guest with its current RSVP answer (G-1)")
    record HouseholdMemberResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID id,
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID householdId,
            @Schema(requiredMode = RequiredMode.REQUIRED) String firstName,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) String lastName,
            @Schema(requiredMode = RequiredMode.REQUIRED) AgeGroup ageGroup,
            @Schema(requiredMode = RequiredMode.REQUIRED) boolean needsSeat,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) String email,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) String phone,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) String notes,
            @Schema(requiredMode = RequiredMode.REQUIRED) GuestOrigin origin,
            @Schema(requiredMode = RequiredMode.REQUIRED) List<TagRefResponse> tags,
            @Schema(requiredMode = RequiredMode.REQUIRED) boolean anonymized,
            @Schema(requiredMode = RequiredMode.REQUIRED) long version,
            @Schema(requiredMode = RequiredMode.REQUIRED) Instant createdAt,
            @Schema(requiredMode = RequiredMode.REQUIRED) Instant updatedAt,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"object", "null"},
                    description = "null = no answer") GuestRsvpResponse rsvp,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "D-106: plus-ones this person may bring") int plusOneAllowance,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}, format = "uuid",
                    description = "D-106: the member who brought this plus-one; null for anyone else and for "
                            + "a plus-one of the household's pool") UUID broughtByGuestId,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"},
                    description = "D-106: the bringer's full name, shown as \"<name> +1\"") String broughtByName,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"},
                    description = "D-116: whose guest; null = not set") GuestSide side,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"},
                    description = "D-116: the effective relation: the built-in one, or the relation type's "
                            + "category; null = not set") RelationCategory relation,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}, format = "uuid",
                    description = "D-116: the owner-defined relation type, if any") UUID relationTypeId,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"},
                    description = "D-116: the relation type's name") String relationTypeName,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"},
                    description = "D-116: null = not set") Closeness closeness) {

        static HouseholdMemberResponse of(MemberView member) {
            GuestRow g = member.guest().guest();
            GuestRsvpResponse rsvp = member.answer().map(a -> new GuestRsvpResponse(a.attending(),
                    a.mealOptionId().orElse(null), a.answeredAt(),
                    member.dietaryNotesRedacted() ? null : a.dietaryNotes().orElse(null),
                    member.dietaryNotesRedacted())).orElse(null);
            return new HouseholdMemberResponse(g.id(), g.householdId(), g.firstName(), g.lastName(), g.ageGroup(),
                    g.needsSeat(), g.email(), g.phone(), g.notes(), g.origin(), TagRefResponse.of(member.guest().tags()),
                    g.anonymized(), g.version(), g.createdAt(), g.updatedAt(), rsvp, g.plusOneAllowance(),
                    g.broughtByGuestId(), g.broughtByName(), g.side(), g.relation(), g.relationTypeId(),
                    g.relationTypeName(), g.closeness());
        }
    }

    @Schema(name = "HouseholdDetail")
    record HouseholdDetailResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID id,
            @Schema(requiredMode = RequiredMode.REQUIRED) String displayName,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) String contactEmail,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) String contactPhone,
            @Schema(requiredMode = RequiredMode.REQUIRED) int plusOneAllowance,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) String notes,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "Members now, erased (anonymized) members excluded (D-84)") int memberCount,
            @Schema(requiredMode = RequiredMode.REQUIRED) boolean anonymized,
            @Schema(requiredMode = RequiredMode.REQUIRED) long version,
            @Schema(requiredMode = RequiredMode.REQUIRED) Instant createdAt,
            @Schema(requiredMode = RequiredMode.REQUIRED) Instant updatedAt,
            @Schema(requiredMode = RequiredMode.REQUIRED) List<HouseholdMemberResponse> members) {

        static HouseholdDetailResponse of(HouseholdDetailView view) {
            HouseholdRow h = view.household();
            return new HouseholdDetailResponse(h.id(), h.displayName(), h.contactEmail(), h.contactPhone(),
                    h.plusOneAllowance(), h.notes(), h.memberCount(), h.anonymized(), h.version(), h.createdAt(),
                    h.updatedAt(), view.members().stream().map(HouseholdMemberResponse::of).toList());
        }
    }

    @Schema(name = "NewGuest")
    record NewGuestRequest(
            @Schema(requiredMode = RequiredMode.REQUIRED, maxLength = 100) String firstName,
            @Schema(types = {"string", "null"}, maxLength = 100) String lastName,
            @Schema(defaultValue = "ADULT") AgeGroup ageGroup,
            @Schema(description = "D-19: omitted → true, except infants → false; false only for infants")
            Boolean needsSeat,
            @Schema(types = {"string", "null"}, maxLength = 320) String email,
            @Schema(types = {"string", "null"}, pattern = "^\\+[1-9][0-9]{1,14}$") String phone,
            @Schema(types = {"string", "null"}, maxLength = 2000) String notes,
            @ArraySchema(maxItems = 200) List<UUID> tagIds,
            @Schema(minimum = "0", maximum = "10", defaultValue = "0",
                    description = "D-106: plus-ones this person may bring; above 0 only for an adult")
            Integer plusOneAllowance,
            @Schema(types = {"string", "null"}, description = "D-116: whose guest") GuestSide side,
            @Schema(types = {"string", "null"},
                    description = "D-116: a built-in relation; not with relationTypeId") RelationCategory relation,
            @Schema(types = {"string", "null"}, format = "uuid",
                    description = "D-116: an owner-defined relation type; not with relation") UUID relationTypeId,
            @Schema(types = {"string", "null"}, description = "D-116") Closeness closeness) {

        GuestInput toInput(String prefix) {
            return new GuestInput(firstName, lastName, ageGroup, needsSeat, email, phone, notes,
                    tagIds == null ? List.of() : tagIds, plusOneAllowance,
                    relations(side, relation, relationTypeId, closeness, prefix));
        }
    }

    @Schema(name = "CreateHouseholdRequest")
    record CreateHouseholdRequest(
            @Schema(types = {"string", "null"}, maxLength = 200, description = "Required, except with exactly one "
                    + "guest: absent or blank, the household is named after that guest, \"First Last\" (a solo "
                    + "guest, D-112)") String displayName,
            @Schema(types = {"string", "null"}, maxLength = 320) String contactEmail,
            @Schema(types = {"string", "null"}, pattern = "^\\+[1-9][0-9]{1,14}$") String contactPhone,
            @Schema(minimum = "0", maximum = "10", defaultValue = "0") Integer plusOneAllowance,
            @Schema(types = {"string", "null"}, maxLength = 2000) String notes,
            @Schema(description = "0–20 members") List<NewGuestRequest> guests) {

        HouseholdInput toInput() {
            return new HouseholdInput(displayName, contactEmail, contactPhone, plusOneAllowance, notes);
        }
    }

    /** JSON Merge Patch (API.md §A5): absent = unchanged, {@code null} = cleared. */
    @Schema(name = "UpdateHouseholdRequest")
    record UpdateHouseholdRequest(
            @Schema(maxLength = 200) String displayName,
            @Schema(types = {"string", "null"}, maxLength = 320) String contactEmail,
            @Schema(types = {"string", "null"}, pattern = "^\\+[1-9][0-9]{1,14}$") String contactPhone,
            @Schema(minimum = "0", maximum = "10") Integer plusOneAllowance,
            @Schema(types = {"string", "null"}, maxLength = 2000) String notes,
            @Schema(requiredMode = RequiredMode.REQUIRED) long version) {
    }

    // ---- guests ---------------------------------------------------------------------------------

    @Schema(name = "Guest")
    record GuestResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID id,
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID householdId,
            @Schema(requiredMode = RequiredMode.REQUIRED) String firstName,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) String lastName,
            @Schema(requiredMode = RequiredMode.REQUIRED) AgeGroup ageGroup,
            @Schema(requiredMode = RequiredMode.REQUIRED) boolean needsSeat,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) String email,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) String phone,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) String notes,
            @Schema(requiredMode = RequiredMode.REQUIRED) GuestOrigin origin,
            @Schema(requiredMode = RequiredMode.REQUIRED) List<TagRefResponse> tags,
            @Schema(requiredMode = RequiredMode.REQUIRED) boolean anonymized,
            @Schema(requiredMode = RequiredMode.REQUIRED) long version,
            @Schema(requiredMode = RequiredMode.REQUIRED) Instant createdAt,
            @Schema(requiredMode = RequiredMode.REQUIRED) Instant updatedAt,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "D-106: plus-ones this person may bring") int plusOneAllowance,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}, format = "uuid",
                    description = "D-106: the member who brought this plus-one; null for anyone else and for "
                            + "a plus-one of the household's pool") UUID broughtByGuestId,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"},
                    description = "D-106: the bringer's full name, shown as \"<name> +1\"") String broughtByName,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"},
                    description = "D-116: whose guest; null = not set") GuestSide side,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"},
                    description = "D-116: the effective relation: the built-in one, or the relation type's "
                            + "category; null = not set") RelationCategory relation,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}, format = "uuid",
                    description = "D-116: the owner-defined relation type, if any") UUID relationTypeId,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"},
                    description = "D-116: the relation type's name") String relationTypeName,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"},
                    description = "D-116: null = not set") Closeness closeness) {

        static GuestResponse of(GuestView view) {
            GuestRow g = view.guest();
            return new GuestResponse(g.id(), g.householdId(), g.firstName(), g.lastName(), g.ageGroup(),
                    g.needsSeat(), g.email(), g.phone(), g.notes(), g.origin(), TagRefResponse.of(view.tags()),
                    g.anonymized(), g.version(), g.createdAt(), g.updatedAt(), g.plusOneAllowance(),
                    g.broughtByGuestId(), g.broughtByName(), g.side(), g.relation(), g.relationTypeId(),
                    g.relationTypeName(), g.closeness());
        }
    }

    @Schema(name = "GuestListItem")
    record GuestListItemResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID id,
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID householdId,
            @Schema(requiredMode = RequiredMode.REQUIRED) String householdName,
            @Schema(requiredMode = RequiredMode.REQUIRED) String firstName,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) String lastName,
            @Schema(requiredMode = RequiredMode.REQUIRED) AgeGroup ageGroup,
            @Schema(requiredMode = RequiredMode.REQUIRED) boolean needsSeat,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) String email,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) String phone,
            @Schema(requiredMode = RequiredMode.REQUIRED) GuestOrigin origin,
            @Schema(requiredMode = RequiredMode.REQUIRED) List<TagRefResponse> tags,
            @Schema(requiredMode = RequiredMode.REQUIRED) boolean anonymized,
            @Schema(requiredMode = RequiredMode.REQUIRED) long version,
            @Schema(requiredMode = RequiredMode.REQUIRED) Instant createdAt,
            @Schema(requiredMode = RequiredMode.REQUIRED) Instant updatedAt,
            @Schema(requiredMode = RequiredMode.REQUIRED) RsvpStatusFilter rsvpStatus,
            @Schema(requiredMode = RequiredMode.REQUIRED) SeatingFilter seating,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}, format = "uuid") UUID mealOptionId,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}, format = "uuid") UUID tableId,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"},
                    description = "The table's effective name (D-97); null when it is named by its number only "
                            + "(the SPA shows \"Table <number>\" in the user's language)") String tableName,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"integer", "null"}, format = "int32",
                    description = "The table's number (D-98)") Integer tableNumber,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "D-106: plus-ones this person may bring") int plusOneAllowance,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}, format = "uuid",
                    description = "D-106: the member who brought this plus-one; null for anyone else and for "
                            + "a plus-one of the household's pool") UUID broughtByGuestId,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"},
                    description = "D-106: the bringer's full name, shown as \"<name> +1\"") String broughtByName,
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "Members of the guest's household now, "
                    + "erased members excluded (D-84); 1 = a solo guest, shown without household wording (D-112)")
            int householdMemberCount,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"},
                    description = "D-116: whose guest; null = not set") GuestSide side,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"},
                    description = "D-116: the effective relation: the built-in one, or the relation type's "
                            + "category; null = not set") RelationCategory relation,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}, format = "uuid",
                    description = "D-116: the owner-defined relation type, if any") UUID relationTypeId,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"},
                    description = "D-116: the relation type's name") String relationTypeName,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"},
                    description = "D-116: null = not set") Closeness closeness) {

        static GuestListItemResponse of(GuestListItemView view) {
            GuestRow g = view.guest();
            return new GuestListItemResponse(g.id(), g.householdId(), g.householdName(), g.firstName(), g.lastName(),
                    g.ageGroup(), g.needsSeat(), g.email(), g.phone(), g.origin(), TagRefResponse.of(view.tags()),
                    g.anonymized(), g.version(), g.createdAt(), g.updatedAt(),
                    RsvpStatusFilter.valueOf(view.rsvpStatus()), SeatingFilter.valueOf(view.seating()),
                    view.mealOptionId().orElse(null), view.tableId().orElse(null), view.tableName().orElse(null),
                    view.tableNumber().orElse(null), g.plusOneAllowance(), g.broughtByGuestId(), g.broughtByName(),
                    view.householdMemberCount(), g.side(), g.relation(), g.relationTypeId(), g.relationTypeName(),
                    g.closeness());
        }
    }

    @Schema(name = "PageGuestListItem")
    record GuestListPage(@Schema(requiredMode = RequiredMode.REQUIRED) List<GuestListItemResponse> items,
                         @Schema(requiredMode = RequiredMode.REQUIRED) int page,
                         @Schema(requiredMode = RequiredMode.REQUIRED) int size,
                         @Schema(requiredMode = RequiredMode.REQUIRED) long totalItems) {

        static GuestListPage of(Page<GuestListItemView> page) {
            return new GuestListPage(page.items().stream().map(GuestListItemResponse::of).toList(), page.page(),
                    page.size(), page.totalItems());
        }
    }

    @Schema(name = "CreateGuestRequest")
    record CreateGuestRequest(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID householdId,
            @Schema(requiredMode = RequiredMode.REQUIRED, maxLength = 100) String firstName,
            @Schema(types = {"string", "null"}, maxLength = 100) String lastName,
            @Schema(defaultValue = "ADULT") AgeGroup ageGroup,
            @Schema(description = "D-19: omitted → true, except infants → false; false only for infants")
            Boolean needsSeat,
            @Schema(types = {"string", "null"}, maxLength = 320) String email,
            @Schema(types = {"string", "null"}, pattern = "^\\+[1-9][0-9]{1,14}$") String phone,
            @Schema(types = {"string", "null"}, maxLength = 2000) String notes,
            @ArraySchema(maxItems = 200) List<UUID> tagIds,
            @Schema(minimum = "0", maximum = "10", defaultValue = "0",
                    description = "D-106: plus-ones this person may bring; above 0 only for an adult")
            Integer plusOneAllowance,
            @Schema(types = {"string", "null"}, description = "D-116: whose guest") GuestSide side,
            @Schema(types = {"string", "null"},
                    description = "D-116: a built-in relation; not with relationTypeId") RelationCategory relation,
            @Schema(types = {"string", "null"}, format = "uuid",
                    description = "D-116: an owner-defined relation type; not with relation") UUID relationTypeId,
            @Schema(types = {"string", "null"}, description = "D-116") Closeness closeness) {

        GuestInput toInput() {
            return new GuestInput(firstName, lastName, ageGroup, needsSeat, email, phone, notes,
                    tagIds == null ? List.of() : tagIds, plusOneAllowance,
                    relations(side, relation, relationTypeId, closeness, ""));
        }
    }

    /** JSON Merge Patch (API.md §A5). {@code householdId} is not a member: moves go through {@code moveGuests}. */
    @Schema(name = "UpdateGuestRequest")
    record UpdateGuestRequest(
            @Schema(maxLength = 100) String firstName,
            @Schema(types = {"string", "null"}, maxLength = 100) String lastName,
            AgeGroup ageGroup,
            @Schema(description = "D-19: false only for infants; omitted with a new ageGroup → that group's default")
            Boolean needsSeat,
            @Schema(types = {"string", "null"}, maxLength = 320) String email,
            @Schema(types = {"string", "null"}, pattern = "^\\+[1-9][0-9]{1,14}$") String phone,
            @Schema(types = {"string", "null"}, maxLength = 2000) String notes,
            @Schema(description = "Replaces the guest's tags") List<UUID> tagIds,
            @Schema(minimum = "0", maximum = "10",
                    description = "D-106: plus-ones this person may bring; above 0 only for an adult; not below "
                            + "the plus-ones they already named (409 conflict ALLOWANCE_BELOW_PLUS_ONES)")
            Integer plusOneAllowance,
            @Schema(types = {"string", "null"}, description = "D-116: null clears it") GuestSide side,
            @Schema(types = {"string", "null"}, description = "D-116: a built-in relation; setting it clears "
                    + "relationTypeId; null clears it") RelationCategory relation,
            @Schema(types = {"string", "null"}, format = "uuid", description = "D-116: an owner-defined relation "
                    + "type; setting it clears relation; null clears it") UUID relationTypeId,
            @Schema(types = {"string", "null"}, description = "D-116: null clears it") Closeness closeness,
            @Schema(requiredMode = RequiredMode.REQUIRED) long version) {
    }

    @Schema(name = "BulkTagRequest")
    record BulkTagRequest(
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "1–1,000 ids") List<UUID> guestIds,
            @ArraySchema(maxItems = 200) List<UUID> addTagIds,
            @ArraySchema(maxItems = 200) List<UUID> removeTagIds) {
    }

    @Schema(name = "BulkTagResponse")
    record BulkTagResponse(@Schema(requiredMode = RequiredMode.REQUIRED) int updatedGuests) {
    }

    @Schema(name = "BulkCreateSoloGuestsRequest")
    record BulkCreateSoloGuestsRequest(
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "1–200 people; each becomes a solo guest "
                    + "(D-112) with their own household and invitation (D-119)")
            List<NewGuestRequest> guests) {
    }

    @Schema(name = "CreatedSoloGuest")
    record CreatedSoloGuestResponse(@Schema(requiredMode = RequiredMode.REQUIRED) UUID guestId,
                                    @Schema(requiredMode = RequiredMode.REQUIRED) UUID householdId) {
    }

    @Schema(name = "BulkCreateSoloGuestsResponse")
    record BulkCreateSoloGuestsResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "One entry per person, in request order")
            List<CreatedSoloGuestResponse> created) {

        static BulkCreateSoloGuestsResponse of(SoloGuestBatchService.Result result) {
            return new BulkCreateSoloGuestsResponse(result.created().stream()
                    .map(c -> new CreatedSoloGuestResponse(c.guestId(), c.householdId())).toList());
        }
    }

    @Schema(name = "BulkDeleteGuestsRequest")
    record BulkDeleteGuestsRequest(
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "1–1,000 distinct ids") List<UUID> guestIds) {
    }

    @Schema(name = "BulkDeleteGuestsResponse")
    record BulkDeleteGuestsResponse(@Schema(requiredMode = RequiredMode.REQUIRED) int deleted) {
    }

    @Schema(name = "MoveGuestItem")
    record MoveGuestItem(@Schema(requiredMode = RequiredMode.REQUIRED) UUID id,
                         @Schema(requiredMode = RequiredMode.REQUIRED) Long version,
                         @Schema(requiredMode = RequiredMode.REQUIRED) UUID fromHouseholdId) {
    }

    @Schema(name = "MoveGuestsRequest")
    record MoveGuestsRequest(@Schema(requiredMode = RequiredMode.REQUIRED) UUID targetHouseholdId,
                             @Schema(requiredMode = RequiredMode.REQUIRED, description = "1–100 guests")
                             List<MoveGuestItem> guests) {
    }

    @Schema(name = "MoveGuestsResponse")
    record MoveGuestsResponse(@Schema(requiredMode = RequiredMode.REQUIRED) List<GuestResponse> moved) {
    }

    // ---- tags -----------------------------------------------------------------------------------

    @Schema(name = "Tag")
    record TagResponse(@Schema(requiredMode = RequiredMode.REQUIRED) UUID id,
                       @Schema(requiredMode = RequiredMode.REQUIRED) String name,
                       @Schema(requiredMode = RequiredMode.REQUIRED) int guestCount,
                       @Schema(requiredMode = RequiredMode.REQUIRED) long version) {

        static TagResponse of(TagRow tag) {
            return new TagResponse(tag.id(), tag.name(), tag.guestCount(), tag.version());
        }
    }

    @Schema(name = "CreateTagRequest")
    record CreateTagRequest(@Schema(requiredMode = RequiredMode.REQUIRED, maxLength = 50) String name) {
    }

    @Schema(name = "UpdateTagRequest")
    record UpdateTagRequest(@Schema(maxLength = 50) String name,
                            @Schema(requiredMode = RequiredMode.REQUIRED) long version) {
    }

    // ---- relations (D-116) ----------------------------------------------------------------------

    @Schema(name = "RelationType")
    record RelationTypeResponse(@Schema(requiredMode = RequiredMode.REQUIRED) UUID id,
                                @Schema(requiredMode = RequiredMode.REQUIRED) String name,
                                @Schema(requiredMode = RequiredMode.REQUIRED) RelationCategory category,
                                @Schema(requiredMode = RequiredMode.REQUIRED) int guestCount,
                                @Schema(requiredMode = RequiredMode.REQUIRED) long version) {

        static RelationTypeResponse of(RelationTypeRow row) {
            return new RelationTypeResponse(row.id(), row.name(), row.category(), row.guestCount(), row.version());
        }
    }

    @Schema(name = "CreateRelationTypeRequest")
    record CreateRelationTypeRequest(
            @Schema(requiredMode = RequiredMode.REQUIRED, maxLength = 50) String name,
            @Schema(defaultValue = "OTHER", description = "The built-in relation this type belongs to; the "
                    + "seating helpers use it") RelationCategory category) {
    }

    @Schema(name = "UpdateRelationTypeRequest")
    record UpdateRelationTypeRequest(@Schema(maxLength = 50) String name,
                                     RelationCategory category,
                                     @Schema(requiredMode = RequiredMode.REQUIRED) long version) {
    }

    @Schema(name = "GuestLinkEnd")
    record GuestLinkEnd(@Schema(requiredMode = RequiredMode.REQUIRED) UUID id,
                        @Schema(requiredMode = RequiredMode.REQUIRED) String name) {
    }

    @Schema(name = "GuestLink", description = "D-116: two linked guests; symmetric (a and b in id order)")
    record GuestLinkResponse(@Schema(requiredMode = RequiredMode.REQUIRED) UUID id,
                             @Schema(requiredMode = RequiredMode.REQUIRED) GuestLinkEnd a,
                             @Schema(requiredMode = RequiredMode.REQUIRED) GuestLinkEnd b,
                             @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) String label,
                             @Schema(requiredMode = RequiredMode.REQUIRED) long version,
                             @Schema(requiredMode = RequiredMode.REQUIRED) Instant createdAt) {

        static GuestLinkResponse of(LinkRow row) {
            return new GuestLinkResponse(row.id(), new GuestLinkEnd(row.guestAId(), row.guestAName()),
                    new GuestLinkEnd(row.guestBId(), row.guestBName()), row.label(), row.version(), row.createdAt());
        }
    }

    @Schema(name = "CreateGuestLinkRequest")
    record CreateGuestLinkRequest(@Schema(requiredMode = RequiredMode.REQUIRED) UUID guestAId,
                                  @Schema(requiredMode = RequiredMode.REQUIRED) UUID guestBId,
                                  @Schema(types = {"string", "null"}, maxLength = 50,
                                          description = "Free text or a picked label, e.g. \"Cousins\"") String label) {
    }

    @Schema(name = "UpdateGuestLinkRequest")
    record UpdateGuestLinkRequest(@Schema(types = {"string", "null"}, maxLength = 50) String label,
                                  @Schema(requiredMode = RequiredMode.REQUIRED) long version) {
    }

    /** Absent = unchanged, {@code null} = cleared (the merge-patch rule, on many guests at once). */
    @Schema(name = "BulkSetRelationsRequest")
    record BulkSetRelationsRequest(
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "1–1,000 ids") List<UUID> guestIds,
            @Schema(types = {"string", "null"}) GuestSide side,
            @Schema(types = {"string", "null"}) RelationCategory relation,
            @Schema(types = {"string", "null"}, format = "uuid") UUID relationTypeId,
            @Schema(types = {"string", "null"}) Closeness closeness) {
    }

    @Schema(name = "BulkSetRelationsResponse")
    record BulkSetRelationsResponse(@Schema(requiredMode = RequiredMode.REQUIRED) List<GuestResponse> guests) {
    }

    // ---- list parameters ------------------------------------------------------------------------

    /** {@code rsvpStatus} filter and list value (API.md §B4). */
    enum RsvpStatusFilter { ATTENDING, DECLINED, NO_ANSWER }

    /** {@code seating} filter and list value (API.md §B4). */
    enum SeatingFilter { SEATED, UNSEATED, NEEDS_ATTENTION }

    /** D-116 {@code side} filter: a side, or {@code NONE} (not set). */
    enum SideFilter { BRIDE, GROOM, BOTH, NONE }

    /** D-116 {@code relation} filter: an effective relation, or {@code NONE} (not set). */
    enum RelationFilter { FAMILY, FRIENDS, WORK, OTHER, NONE }
}
