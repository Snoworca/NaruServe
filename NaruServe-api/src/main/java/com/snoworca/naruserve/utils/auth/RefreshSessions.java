package com.snoworca.naruserve.utils.auth;

import com.snoworca.naruserve.utils.auth.spi.RefreshRecord;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** What the built-in refresh token stores keep per user and per family; {@code records} is keyed by token id. */
final class RefreshSessions {

    /** How many live families one user keeps unless the store says otherwise. */
    static final int MAX_PER_USER = 50;
    /** How many used records of one family stay for reuse detection (32 rotations, 8 h at 15 min). */
    static final int USED_PER_FAMILY = 32;

    private RefreshSessions() {
    }

    /** {@code max} when it is a limit a store can keep. */
    static int checkMax(int max) {
        if (max < 1) {
            throw new IllegalArgumentException("maxSessionsPerUser must be at least 1: " + max);
        }
        return max;
    }

    /**
     * Makes room for {@code signIn}, the first record of a new family: while its user has {@code max} or more live
     * families, the one whose newest record is the oldest (its last sign-in or refresh) is removed. Families of other
     * users are never touched.
     */
    // @req SEC-TOKEN-010 AC-1; SEC-TOKEN-010 AC-2; SEC-TOKEN-010 AC-4
    static void endOldest(Map<String, RefreshRecord> records, RefreshRecord signIn, int max) {
        long now = signIn.getCreatedAt();
        final Map<String, Long> newest = new HashMap<>();
        List<String> live = new ArrayList<>(); // in the order of their first records, which breaks ties
        for (RefreshRecord r : records.values()) {
            if (!r.getUserId().equals(signIn.getUserId()) || r.isRevoked() || r.getExpiresAt() <= now) {
                continue;
            }
            Long known = newest.get(r.getFamilyId());
            if (known == null) {
                live.add(r.getFamilyId());
            }
            newest.put(r.getFamilyId(), known == null ? r.getCreatedAt() : Math.max(known, r.getCreatedAt()));
        }
        int excess = live.size() - max + 1;
        if (excess <= 0) {
            return;
        }
        Collections.sort(live, new Comparator<String>() {
            @Override
            public int compare(String a, String b) {
                return newest.get(a).compareTo(newest.get(b));
            }
        });
        Set<String> ended = new HashSet<>(live.subList(0, excess));
        for (Iterator<RefreshRecord> it = records.values().iterator(); it.hasNext();) {
            if (ended.contains(it.next().getFamilyId())) {
                it.remove();
            }
        }
    }

    /**
     * Keeps a long-lived session from growing the store: of the used records of {@code familyId} only the
     * {@link #USED_PER_FAMILY} most recently used ones stay, so presenting one of them again is still detected as
     * reuse. A token older than that is answered as an unknown token (401) without revoking the family.
     */
    // @req FR-TOKEN-002
    // @req SEC-TOKEN-010 AC-6
    static void pruneUsed(Map<String, RefreshRecord> records, String familyId) {
        List<RefreshRecord> used = new ArrayList<>();
        for (RefreshRecord r : records.values()) {
            if (r.getUsedAt() != null && r.getFamilyId().equals(familyId)) {
                used.add(r);
            }
        }
        if (used.size() <= USED_PER_FAMILY) {
            return;
        }
        // stable: of equal usedAt the record stored later counts as more recent
        Collections.sort(used, new Comparator<RefreshRecord>() {
            @Override
            public int compare(RefreshRecord a, RefreshRecord b) {
                return Long.compare(usedAt(a), usedAt(b));
            }
        });
        for (RefreshRecord r : used.subList(0, used.size() - USED_PER_FAMILY)) {
            records.remove(r.getTokenId());
        }
    }

    static long usedAt(RefreshRecord r) {
        Long v = r.getUsedAt();
        return v == null ? 0L : v;
    }
}
