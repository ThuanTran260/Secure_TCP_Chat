package com.example.securechat.gui;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Locale;

/**
 * What the profile page of one user shows, derived from {@link ChatState}; no UI dependency.
 * {@code relationButton} and {@code sharedGroupsText} are null on my own profile.
 */
public record ProfileModel(boolean self, String displayName, String handle, boolean showDetails,
                           String genderText, String birthDateText, String bioText, String relationButton,
                           boolean relationEnabled, boolean showMessageButton, String sharedGroupsText) {

    private static final String UNSET = "Chưa cập nhật";

    public static ProfileModel of(ChatState state, String me, String username) {
        String user = username.trim().toLowerCase(Locale.ROOT);
        boolean self = user.equals(me.trim().toLowerCase(Locale.ROOT));
        ChatState.ProfileInfo info = state.profileInfo(user).orElse(null);
        // The live relation wins: the cached profile may predate an accept or an unfriend.
        String relation = state.person(user).map(ChatState.Person::relation)
                .orElse(info == null ? "none" : info.relation());
        boolean friends = !self && "friends".equals(relation);
        String name = info == null || info.displayName() == null || info.displayName().isBlank()
                ? state.displayName(user) : info.displayName();
        String button = self ? null : switch (relation) {
            case "friends" -> "Hủy kết bạn";
            case "outgoing" -> "Đã gửi lời mời";
            case "incoming" -> "Đồng ý";
            default -> "Kết bạn";
        };
        return new ProfileModel(self, name, "@" + user, self || friends,
                genderText(info == null ? null : info.gender()),
                birthDateText(info == null ? null : info.birthDate()),
                info == null || info.bio() == null || info.bio().isBlank() ? UNSET : info.bio(),
                button, self || !"outgoing".equals(relation), friends,
                self ? null : "Nhóm chung (" + state.sharedGroupCount(user) + ")");
    }

    private static String genderText(String code) {
        if (code == null) return UNSET;
        return switch (code) {
            case "male" -> "Nam";
            case "female" -> "Nữ";
            case "other" -> "Khác";
            default -> UNSET;
        };
    }

    private static String birthDateText(String iso) {
        if (iso == null) return UNSET;
        try {
            return PhotoDays.DATE.format(LocalDate.parse(iso));
        } catch (DateTimeParseException e) {
            return UNSET; // Malformed remote state must not break the page.
        }
    }
}
