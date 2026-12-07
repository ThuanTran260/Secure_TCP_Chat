package com.example.securechat.model;

import java.util.Optional;

/** Known values of the {@code type} field in the JSON protocol. */
public enum MessageType {
    LOGIN("login"),
    LOGIN_RESULT("login_result"),
    REGISTER("register"),
    REGISTER_RESULT("register_result"),
    MESSAGE("message"),
    SYSTEM("system"),
    USER_LEFT("user_left"),
    ERROR("error"),
    DISCONNECT("disconnect"),
    PRESENCE("presence"),
    USER_LIST("user_list"),
    GROUP_CREATE("group_create"),
    GROUP_INFO("group_info"),
    HISTORY_REQUEST("history_request"),
    HISTORY_END("history_end"),
    FILE_START("file_start"),
    FILE_CHUNK("file_chunk"),
    FILE_END("file_end"),
    FILE_GET("file_get"),
    USER_SEARCH("user_search"),
    SEARCH_RESULT("search_result"),
    SEARCH_END("search_end"),
    FRIEND_REQUEST("friend_request"),
    FRIEND_RESPONSE("friend_response"),
    FRIEND_REMOVE("friend_remove"),
    FRIEND("friend"),
    FRIEND_LIST_END("friend_list_end"),
    PROFILE_UPDATE("profile_update"),
    PROFILE("profile"),
    PROFILE_REQUEST("profile_request"),
    PROFILE_INFO("profile_info"),
    GROUP_ADD("group_add"),
    GROUP_REMOVE("group_remove"),
    GROUP_LEAVE("group_leave"),
    GROUP_RENAME("group_rename"),
    GROUP_NOTICE("group_notice"),
    FILE_LIST_REQUEST("file_list_request"),
    FILE_INFO("file_info"),
    FILE_LIST_END("file_list_end"),
    FILE_DELETE("file_delete"),
    FILE_DELETED("file_deleted");

    private final String value;

    MessageType(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    /** Maps a wire string to a type; empty when the string is null or unknown. */
    public static Optional<MessageType> fromValue(String v) {
        if (v == null) {
            return Optional.empty();
        }
        for (MessageType t : values()) {
            if (t.value.equals(v)) {
                return Optional.of(t);
            }
        }
        return Optional.empty();
    }
}
