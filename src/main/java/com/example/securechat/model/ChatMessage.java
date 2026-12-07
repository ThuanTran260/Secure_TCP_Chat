package com.example.securechat.model;

import java.util.Optional;
import java.util.List;

/**
 * One protocol message. Public no-arg constructor and accessors exist for Jackson;
 * null fields are omitted when serialized (see {@link JsonCodec}).
 */
public final class ChatMessage {
    private String type;
    private String username;
    private String password;
    private String content;
    private String from;
    private Boolean success;
    private Integer clientId;
    private String to;
    private Long timestamp;
    private String kind;
    private String fileId;
    private String fileName;
    private String mime;
    /** Optional text of an album photo; set on file_start and file_info. */
    private String caption;
    private Long size;
    private Integer index;
    private String data;
    private Boolean online;
    private List<String> members;
    private List<String> onlineUsers;
    private String groupName;
    /** Group owner; only set on group_info. */
    private String owner;
    private Boolean history;
    private String displayName;
    private String avatarFileId;
    private String coverFileId;
    /** Personal details; only set on profile_update and on profile_info for the owner or a friend. */
    private String birthDate;
    private String gender;
    private String bio;
    /** One of none, outgoing, incoming, friends; profile_info also uses self. */
    private String relation;
    private String query;
    private Boolean accept;

    public ChatMessage() {
    }

    private ChatMessage(MessageType type) {
        this.type = type.value();
    }

    public static ChatMessage login(String username, char[] password) {
        ChatMessage m = new ChatMessage(MessageType.LOGIN);
        m.username = username;
        m.password = password == null ? null : new String(password);
        return m;
    }

    public static ChatMessage loginResult(boolean success, Integer clientId, String content) {
        ChatMessage m = new ChatMessage(MessageType.LOGIN_RESULT);
        m.success = success;
        m.clientId = clientId;
        m.content = content;
        return m;
    }

    /** Account creation request; same fields as {@link #login}. */
    public static ChatMessage register(String username, char[] password) {
        ChatMessage m = new ChatMessage(MessageType.REGISTER);
        m.username = username;
        m.password = password == null ? null : new String(password);
        return m;
    }

    public static ChatMessage registerResult(boolean success, Integer clientId, String content) {
        ChatMessage m = new ChatMessage(MessageType.REGISTER_RESULT);
        m.success = success;
        m.clientId = clientId;
        m.content = content;
        return m;
    }

    /** Client-to-server chat text. */
    public static ChatMessage message(String content) {
        ChatMessage m = new ChatMessage(MessageType.MESSAGE);
        m.content = content;
        return m;
    }

    /** Server-to-client chat text enriched with the sender. */
    public static ChatMessage chat(int clientId, String from, String content) {
        ChatMessage m = new ChatMessage(MessageType.MESSAGE);
        m.clientId = clientId;
        m.from = from;
        m.content = content;
        return m;
    }

    public static ChatMessage system(String content) {
        ChatMessage m = new ChatMessage(MessageType.SYSTEM);
        m.content = content;
        return m;
    }

    public static ChatMessage userLeft(int clientId, String from) {
        ChatMessage m = new ChatMessage(MessageType.USER_LEFT);
        m.clientId = clientId;
        m.from = from;
        m.content = from + " đã rời phòng";
        return m;
    }

    public static ChatMessage error(String code) {
        ChatMessage m = new ChatMessage(MessageType.ERROR);
        m.content = code;
        return m;
    }

    public static ChatMessage disconnect() {
        return new ChatMessage(MessageType.DISCONNECT);
    }

    public static ChatMessage messageTo(String to, String content) {
        ChatMessage m = message(content);
        m.to = to;
        return m;
    }

    public static ChatMessage chatIn(String to, int clientId, String from, String content, long timestamp) {
        ChatMessage m = chat(clientId, from, content);
        m.to = to;
        m.timestamp = timestamp;
        return m;
    }

    public static ChatMessage presence(String username, boolean online) {
        ChatMessage m = new ChatMessage(MessageType.PRESENCE);
        m.from = username;
        m.online = online;
        return m;
    }

    public static ChatMessage userList(List<String> members, List<String> onlineUsers) {
        ChatMessage m = new ChatMessage(MessageType.USER_LIST);
        m.members = members;
        m.onlineUsers = onlineUsers;
        return m;
    }

    public static ChatMessage groupCreate(String name, List<String> members) {
        ChatMessage m = new ChatMessage(MessageType.GROUP_CREATE);
        m.groupName = name;
        m.members = members;
        return m;
    }

    public static ChatMessage groupInfo(String groupId, String name, List<String> members, String owner) {
        ChatMessage m = new ChatMessage(MessageType.GROUP_INFO);
        m.to = groupId;
        m.groupName = name;
        m.members = members;
        m.owner = owner;
        return m;
    }

    /** Client-to-server request to add the given usernames to a group. */
    public static ChatMessage groupAdd(String groupId, List<String> usernames) {
        ChatMessage m = new ChatMessage(MessageType.GROUP_ADD);
        m.to = groupId;
        m.members = usernames;
        return m;
    }

    /** Client-to-server request to remove one member; the username travels as a one-element list. */
    public static ChatMessage groupRemove(String groupId, String username) {
        ChatMessage m = new ChatMessage(MessageType.GROUP_REMOVE);
        m.to = groupId;
        m.members = List.of(username);
        return m;
    }

    public static ChatMessage groupLeave(String groupId) {
        ChatMessage m = new ChatMessage(MessageType.GROUP_LEAVE);
        m.to = groupId;
        return m;
    }

    public static ChatMessage groupRename(String groupId, String name) {
        ChatMessage m = new ChatMessage(MessageType.GROUP_RENAME);
        m.to = groupId;
        m.groupName = name;
        return m;
    }

    /** Group event line; the server sets {@code timestamp} when it publishes the notice. */
    public static ChatMessage groupNotice(String groupId, String content) {
        ChatMessage m = new ChatMessage(MessageType.GROUP_NOTICE);
        m.to = groupId;
        m.content = content;
        return m;
    }

    public static ChatMessage fileListRequest(String conversationId) {
        ChatMessage m = new ChatMessage(MessageType.FILE_LIST_REQUEST);
        m.to = conversationId;
        return m;
    }

    /** One line of a shared-file list; {@code uploader} travels in {@code from}. */
    public static ChatMessage fileInfo(String conversationId, String fileId, String fileName, String mime,
                                       long size, String kind, String uploader, long timestamp) {
        ChatMessage m = new ChatMessage(MessageType.FILE_INFO);
        m.to = conversationId;
        m.fileId = fileId;
        m.fileName = fileName;
        m.mime = mime;
        m.size = size;
        m.kind = kind;
        m.from = uploader;
        m.timestamp = timestamp;
        return m;
    }

    /** {@link #fileInfo} for an entry that carries a caption (null when there is none). */
    public static ChatMessage fileInfo(String conversationId, String fileId, String fileName, String mime,
                                       long size, String kind, String uploader, long timestamp, String caption) {
        ChatMessage m = fileInfo(conversationId, fileId, fileName, mime, size, kind, uploader, timestamp);
        m.caption = caption;
        return m;
    }

    public static ChatMessage fileListEnd(String conversationId) {
        ChatMessage m = new ChatMessage(MessageType.FILE_LIST_END);
        m.to = conversationId;
        return m;
    }

    public static ChatMessage historyRequest(String to) {
        ChatMessage m = new ChatMessage(MessageType.HISTORY_REQUEST);
        m.to = to;
        return m;
    }

    public static ChatMessage historyEnd(String to) {
        ChatMessage m = new ChatMessage(MessageType.HISTORY_END);
        m.to = to;
        return m;
    }

    public static ChatMessage fileStart(String fileId, String to, String fileName, String mime, long size, String kind) {
        ChatMessage m = new ChatMessage(MessageType.FILE_START);
        m.fileId = fileId;
        m.to = to;
        m.fileName = fileName;
        m.mime = mime;
        m.size = size;
        m.kind = kind;
        return m;
    }

    /** {@link #fileStart} for an album photo with a caption. */
    public static ChatMessage fileStart(String fileId, String to, String fileName, String mime, long size,
                                        String kind, String caption) {
        ChatMessage m = fileStart(fileId, to, fileName, mime, size, kind);
        m.caption = caption;
        return m;
    }

    public static ChatMessage fileChunk(String fileId, int index, String base64) {
        ChatMessage m = new ChatMessage(MessageType.FILE_CHUNK);
        m.fileId = fileId;
        m.index = index;
        m.data = base64;
        return m;
    }

    public static ChatMessage fileEnd(String fileId) {
        ChatMessage m = new ChatMessage(MessageType.FILE_END);
        m.fileId = fileId;
        return m;
    }

    public static ChatMessage fileGet(String fileId) {
        ChatMessage m = new ChatMessage(MessageType.FILE_GET);
        m.fileId = fileId;
        return m;
    }

    /** Client-to-server request to delete one photo of the sender's album. */
    public static ChatMessage fileDelete(String fileId) {
        ChatMessage m = new ChatMessage(MessageType.FILE_DELETE);
        m.fileId = fileId;
        return m;
    }

    public static ChatMessage fileDeleted(String fileId) {
        ChatMessage m = new ChatMessage(MessageType.FILE_DELETED);
        m.fileId = fileId;
        return m;
    }

    public static ChatMessage error(String code, String fileId, String to) {
        ChatMessage m = error(code);
        m.fileId = fileId;
        m.to = to;
        return m;
    }

    public static ChatMessage userSearch(String query) {
        ChatMessage m = new ChatMessage(MessageType.USER_SEARCH);
        m.query = query;
        return m;
    }

    /** One search hit; {@code relation} is relative to the searching user. */
    public static ChatMessage searchResult(String username, String displayName, String avatarFileId, String relation) {
        ChatMessage m = new ChatMessage(MessageType.SEARCH_RESULT);
        m.username = username;
        m.displayName = displayName;
        m.avatarFileId = avatarFileId;
        m.relation = relation;
        return m;
    }

    public static ChatMessage searchEnd(String query) {
        ChatMessage m = new ChatMessage(MessageType.SEARCH_END);
        m.query = query;
        return m;
    }

    public static ChatMessage friendRequest(String to) {
        ChatMessage m = new ChatMessage(MessageType.FRIEND_REQUEST);
        m.to = to;
        return m;
    }

    /** Answer to a pending request; {@code requester} travels in {@code to}. */
    public static ChatMessage friendResponse(String requester, boolean accept) {
        ChatMessage m = new ChatMessage(MessageType.FRIEND_RESPONSE);
        m.to = requester;
        m.accept = accept;
        return m;
    }

    /** Client-to-server request to end a friendship; the other user travels in {@code to}. */
    public static ChatMessage friendRemove(String username) {
        ChatMessage m = new ChatMessage(MessageType.FRIEND_REMOVE);
        m.to = username;
        return m;
    }

    /** One friend-list line; {@code relation} is one of none, outgoing, incoming, friends. */
    public static ChatMessage friend(String username, String displayName, String avatarFileId, String relation) {
        ChatMessage m = new ChatMessage(MessageType.FRIEND);
        m.username = username;
        m.displayName = displayName;
        m.avatarFileId = avatarFileId;
        m.relation = relation;
        return m;
    }

    public static ChatMessage friendListEnd() {
        return new ChatMessage(MessageType.FRIEND_LIST_END);
    }

    public static ChatMessage profileUpdate(String displayName, String avatarFileId) {
        ChatMessage m = new ChatMessage(MessageType.PROFILE_UPDATE);
        m.displayName = displayName;
        m.avatarFileId = avatarFileId;
        return m;
    }

    /** {@link #profileUpdate} that also changes details or the cover; null keeps, "" clears a detail. */
    public static ChatMessage profileUpdate(String displayName, String avatarFileId, String birthDate,
                                            String gender, String bio, String coverFileId) {
        ChatMessage m = profileUpdate(displayName, avatarFileId);
        m.birthDate = birthDate;
        m.gender = gender;
        m.bio = bio;
        m.coverFileId = coverFileId;
        return m;
    }

    public static ChatMessage profile(String username, String displayName, String avatarFileId) {
        ChatMessage m = new ChatMessage(MessageType.PROFILE);
        m.username = username;
        m.displayName = displayName;
        m.avatarFileId = avatarFileId;
        return m;
    }

    /** The public profile line, which every online user receives. */
    public static ChatMessage profile(String username, String displayName, String avatarFileId, String coverFileId) {
        ChatMessage m = profile(username, displayName, avatarFileId);
        m.coverFileId = coverFileId;
        return m;
    }

    /** Client-to-server request for one user's profile page; the username travels in {@code to}. */
    public static ChatMessage profileRequest(String username) {
        ChatMessage m = new ChatMessage(MessageType.PROFILE_REQUEST);
        m.to = username;
        return m;
    }

    /** Answer to {@link #profileRequest}; the details are null unless the requester may see them. */
    public static ChatMessage profileInfo(String username, String displayName, String avatarFileId,
                                          String coverFileId, String relation, String birthDate, String gender,
                                          String bio) {
        ChatMessage m = new ChatMessage(MessageType.PROFILE_INFO);
        m.username = username;
        m.displayName = displayName;
        m.avatarFileId = avatarFileId;
        m.coverFileId = coverFileId;
        m.relation = relation;
        m.birthDate = birthDate;
        m.gender = gender;
        m.bio = bio;
        return m;
    }

    /** Returns an independent message object while sharing immutable field values and lists. */
    public ChatMessage copy() {
        ChatMessage m = new ChatMessage();
        m.type = type;
        m.username = username;
        m.password = password;
        m.content = content;
        m.from = from;
        m.success = success;
        m.clientId = clientId;
        m.to = to;
        m.timestamp = timestamp;
        m.kind = kind;
        m.fileId = fileId;
        m.fileName = fileName;
        m.mime = mime;
        m.caption = caption;
        m.size = size;
        m.index = index;
        m.data = data;
        m.online = online;
        m.members = members;
        m.onlineUsers = onlineUsers;
        m.groupName = groupName;
        m.owner = owner;
        m.history = history;
        m.displayName = displayName;
        m.avatarFileId = avatarFileId;
        m.coverFileId = coverFileId;
        m.birthDate = birthDate;
        m.gender = gender;
        m.bio = bio;
        m.relation = relation;
        m.query = query;
        m.accept = accept;
        return m;
    }

    /** Parsed type, or empty when {@code type} is null or not a known value. */
    public Optional<MessageType> messageType() {
        return MessageType.fromValue(type);
    }

    public String getType() { return type; }
    public void setType(String type) { this.type = type; }

    public String getUsername() { return username; }
    public void setUsername(String username) { this.username = username; }

    public String getPassword() { return password; }
    public void setPassword(String password) { this.password = password; }

    public String getContent() { return content; }
    public void setContent(String content) { this.content = content; }

    public String getFrom() { return from; }
    public void setFrom(String from) { this.from = from; }

    public Boolean getSuccess() { return success; }
    public void setSuccess(Boolean success) { this.success = success; }

    public Integer getClientId() { return clientId; }
    public void setClientId(Integer clientId) { this.clientId = clientId; }

    public String getTo() { return to; }
    public void setTo(String to) { this.to = to; }

    public Long getTimestamp() { return timestamp; }
    public void setTimestamp(Long timestamp) { this.timestamp = timestamp; }

    public String getKind() { return kind; }
    public void setKind(String kind) { this.kind = kind; }

    public String getFileId() { return fileId; }
    public void setFileId(String fileId) { this.fileId = fileId; }

    public String getFileName() { return fileName; }
    public void setFileName(String fileName) { this.fileName = fileName; }

    public String getMime() { return mime; }
    public void setMime(String mime) { this.mime = mime; }

    public String getCaption() { return caption; }
    public void setCaption(String caption) { this.caption = caption; }

    public Long getSize() { return size; }
    public void setSize(Long size) { this.size = size; }

    public Integer getIndex() { return index; }
    public void setIndex(Integer index) { this.index = index; }

    public String getData() { return data; }
    public void setData(String data) { this.data = data; }

    public Boolean getOnline() { return online; }
    public void setOnline(Boolean online) { this.online = online; }

    public List<String> getMembers() { return members; }
    public void setMembers(List<String> members) { this.members = members; }

    public List<String> getOnlineUsers() { return onlineUsers; }
    public void setOnlineUsers(List<String> onlineUsers) { this.onlineUsers = onlineUsers; }

    public String getGroupName() { return groupName; }
    public void setGroupName(String groupName) { this.groupName = groupName; }

    public String getOwner() { return owner; }
    public void setOwner(String owner) { this.owner = owner; }

    public Boolean getHistory() { return history; }
    public void setHistory(Boolean history) { this.history = history; }

    public String getDisplayName() { return displayName; }
    public void setDisplayName(String displayName) { this.displayName = displayName; }

    public String getAvatarFileId() { return avatarFileId; }
    public void setAvatarFileId(String avatarFileId) { this.avatarFileId = avatarFileId; }

    public String getCoverFileId() { return coverFileId; }
    public void setCoverFileId(String coverFileId) { this.coverFileId = coverFileId; }

    public String getBirthDate() { return birthDate; }
    public void setBirthDate(String birthDate) { this.birthDate = birthDate; }

    public String getGender() { return gender; }
    public void setGender(String gender) { this.gender = gender; }

    public String getBio() { return bio; }
    public void setBio(String bio) { this.bio = bio; }

    public String getRelation() { return relation; }
    public void setRelation(String relation) { this.relation = relation; }

    public String getQuery() { return query; }
    public void setQuery(String query) { this.query = query; }

    public Boolean getAccept() { return accept; }
    public void setAccept(Boolean accept) { this.accept = accept; }

    /** Never prints passwords or attachment payloads. */
    @Override
    public String toString() {
        return "ChatMessage{type=" + type
                + ", username=" + username
                + (password != null ? ", password=***" : "")
                + ", content=" + content
                + ", from=" + from
                + ", success=" + success
                + ", clientId=" + clientId
                + ", to=" + to
                + ", timestamp=" + timestamp
                + (data != null ? ", data=<" + data.length() + " chars>" : "") + "}";
    }
}
