package com.weddingflow.wedding.internal.app;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.identity.UserDirectory;
import com.weddingflow.identity.UserSummary;
import com.weddingflow.shared.UserId;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.wedding.MemberNames;
import com.weddingflow.wedding.internal.persistence.WeddingMemberRepository;

/** {@link MemberNames}: joins the caller's transaction ({@code MANDATORY}, LLD §7.1). */
@Service
class MemberNamesService implements MemberNames {

    private final WeddingMemberRepository members;
    private final UserDirectory users;

    MemberNamesService(WeddingMemberRepository members, UserDirectory users) {
        this.members = members;
        this.users = users;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public Map<UserId, Optional<String>> currentMembers(WeddingId wedding, Set<UserId> wanted) {
        if (wanted.isEmpty()) {
            return Map.of();
        }
        // Only ids of this wedding's members reach the directory (UserDirectory's contract).
        Set<UserId> found = members.listInWedding(wedding.value()).stream()
                .map(m -> UserId.of(m.userId()))
                .filter(wanted::contains)
                .collect(Collectors.toSet());
        Map<UserId, UserSummary> profiles = users.summaries(found);
        Map<UserId, Optional<String>> names = new HashMap<>();
        for (UserId user : found) {
            names.put(user, Optional.ofNullable(profiles.get(user)).flatMap(UserSummary::displayName));
        }
        return names;
    }
}
