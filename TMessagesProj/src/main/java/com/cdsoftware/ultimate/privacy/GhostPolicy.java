/*
 * AyuGram Ultimate (working name) — based on exteraGram
 * (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.privacy;

import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Decides which presence/activity packets may be sent for a given dialog.
 * <p>
 * Resolution order (first decisive answer wins):
 * <ol>
 *   <li>Per-dialog rule (a single user, group or channel)</li>
 *   <li>Per-dialog-type rule (all users, all groups, all channels)</li>
 *   <li>Active privacy profile</li>
 * </ol>
 * Only packets the Telegram API lets a client choose not to send are covered;
 * nothing here alters what the server enforces.
 * <p>
 * Pure Java on purpose: no Android classes, so it is unit-tested on the JVM.
 */
public final class GhostPolicy {

    /** Packets a client may decide not to send. */
    public enum Packet {
        READ,          // messages.readHistory / channels.readHistory
        ONLINE,        // account.updateStatus(offline=false)
        TYPING,        // messages.setTyping (typing)
        RECORDING,     // messages.setTyping (record audio / round video)
        UPLOAD,        // messages.setTyping (upload progress)
        STORY_VIEW     // stories.readStories
    }

    public enum DialogType { USER, GROUP, CHANNEL, BOT }

    /**
     * Maps MessagesController.sendTyping action ids to the packet that governs them.
     * Returns null for actions that must always go out: 2 (cancel — otherwise a
     * stale "typing…" can stick on the other side) and 11/12 (emoji interactions).
     */
    public static Packet forTypingAction(int action) {
        switch (action) {
            case 1: case 7:
                return Packet.RECORDING;
            case 3: case 4: case 5: case 8: case 9:
                return Packet.UPLOAD;
            case 0: case 6: case 10:
                return Packet.TYPING;
            default:
                return null;
        }
    }

    /** Tri-state override. INHERIT falls through to the next level. */
    public enum Rule { INHERIT, SEND, HIDE }

    /** A named set of decisions, e.g. "Normal", "Ghost", "Work". Immutable. */
    public static final class Profile {
        public final String id;
        public final String name;
        private final Map<Packet, Boolean> send;

        public Profile(String id, String name, Map<Packet, Boolean> send) {
            this.id = id;
            this.name = name;
            Map<Packet, Boolean> copy = new HashMap<>();
            for (Packet p : Packet.values()) {
                Boolean v = send == null ? null : send.get(p);
                copy.put(p, v == null || v);
            }
            this.send = Collections.unmodifiableMap(copy);
        }

        public boolean sends(Packet p) {
            return send.get(p);
        }

        public static Profile normal() {
            return new Profile("normal", "Normal", null);
        }

        public static Profile ghost() {
            Map<Packet, Boolean> m = new HashMap<>();
            for (Packet p : Packet.values()) m.put(p, false);
            return new Profile("ghost", "Ghost", m);
        }
    }

    private final Map<String, Profile> profiles = new LinkedHashMap<>();
    private final Map<Long, Map<Packet, Rule>> dialogRules = new HashMap<>();
    private final Map<DialogType, Map<Packet, Rule>> typeRules = new HashMap<>();
    private String activeProfileId;

    public GhostPolicy() {
        addProfile(Profile.normal());
        addProfile(Profile.ghost());
        activeProfileId = "normal";
    }

    public void addProfile(Profile p) {
        profiles.put(p.id, p);
    }

    public Map<String, Profile> getProfiles() {
        return Collections.unmodifiableMap(profiles);
    }

    /** One-tap switch. Unknown ids are ignored so a stale setting cannot break sending. */
    public boolean activate(String profileId) {
        if (!profiles.containsKey(profileId)) return false;
        activeProfileId = profileId;
        return true;
    }

    public Profile getActive() {
        return profiles.get(activeProfileId);
    }

    public void setDialogRule(long dialogId, Packet p, Rule r) {
        put(dialogRules, dialogId, p, r);
    }

    public void setTypeRule(DialogType t, Packet p, Rule r) {
        put(typeRules, t, p, r);
    }

    public Rule getDialogRule(long dialogId, Packet p) {
        return get(dialogRules, dialogId, p);
    }

    /** True if the client should send this packet for this dialog. */
    public boolean shouldSend(long dialogId, DialogType type, Packet p) {
        Rule r = get(dialogRules, dialogId, p);
        if (r == Rule.INHERIT && type != null) r = get(typeRules, type, p);
        if (r == Rule.SEND) return true;
        if (r == Rule.HIDE) return false;
        return getActive().sends(p);
    }

    /**
     * ONLINE is account-wide in the API (account.updateStatus has no peer),
     * so only the active profile decides it; dialog rules cannot apply.
     */
    public boolean shouldSendOnline() {
        return getActive().sends(Packet.ONLINE);
    }

    private static <K> void put(Map<K, Map<Packet, Rule>> map, K key, Packet p, Rule r) {
        Map<Packet, Rule> m = map.get(key);
        if (r == Rule.INHERIT) {
            if (m != null) {
                m.remove(p);
                if (m.isEmpty()) map.remove(key);
            }
            return;
        }
        if (m == null) {
            m = new HashMap<>();
            map.put(key, m);
        }
        m.put(p, r);
    }

    private static <K> Rule get(Map<K, Map<Packet, Rule>> map, K key, Packet p) {
        Map<Packet, Rule> m = map.get(key);
        if (m == null) return Rule.INHERIT;
        Rule r = m.get(p);
        return r == null ? Rule.INHERIT : r;
    }
}
