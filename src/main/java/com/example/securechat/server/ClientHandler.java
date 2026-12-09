package com.example.securechat.server;

import static com.example.securechat.server.ChatServer.LOG;

import com.example.securechat.common.AccountRules;
import com.example.securechat.common.LineReader;
import com.example.securechat.common.MessageTooLargeException;
import com.example.securechat.common.Protocol;
import com.example.securechat.model.ChatMessage;
import com.example.securechat.model.ConversationIds;
import com.example.securechat.model.InvalidMessageException;
import com.example.securechat.model.JsonCodec;
import com.example.securechat.model.MessageType;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLSocket;

/**
 * Runs one client connection on its own thread: TLS handshake, login, then the read loop.
 * Every way out of the loop ends in {@link ChatServer#removeClient}.
 */
final class ClientHandler implements Runnable {

    static final String LOGIN_BAD_CREDENTIALS = "Username hoặc Password không đúng";
    static final String LOGIN_ALREADY_ONLINE = "Tài khoản đang online";
    static final String LOGIN_THROTTLED = "Đăng nhập sai quá nhiều lần, thử lại sau";

    static final String REGISTER_INVALID_USERNAME = AccountRules.INVALID_USERNAME_MESSAGE;
    static final String REGISTER_WEAK_PASSWORD = AccountRules.WEAK_PASSWORD_MESSAGE;
    static final String REGISTER_TAKEN = "Tên đăng nhập đã tồn tại";
    static final String REGISTER_THROTTLED = "Đăng ký quá nhiều lần, thử lại sau";
    static final String REGISTER_FULL = "Máy chủ đã đủ số tài khoản tối đa";
    static final String REGISTER_FAILED = "Không lưu được tài khoản, thử lại sau";

    /** Error code for a chat message that could not be stored, and so was not delivered. */
    static final String MESSAGE_NOT_SAVED = "MESSAGE_NOT_SAVED";

    /** Search query length bounds (after trimming) and the number of hits returned. */
    private static final int MAX_QUERY_LENGTH = 30;
    private static final int FILE_LIST_LIMIT = 200;
    private static final int MAX_SEARCH_RESULTS = 10;

    /** Register throttle key: one bucket per IP; '*' can never appear in a valid username. */
    private static final String REGISTER_THROTTLE_KEY = "*register*";

    private final ChatServer server;
    private final int id;
    private final SSLSocket socket;
    private final String ip;

    /** Name this connection claimed in the registry; only touched by the handler thread. */
    private String claimedUsername;

    ClientHandler(ChatServer server, int id, SSLSocket socket) {
        this.server = server;
        this.id = id;
        this.socket = socket;
        this.ip = socket.getInetAddress().getHostAddress();
    }

    @Override
    public void run() {
        try {
            serve();
        } finally {
            server.socketDone(socket);
        }
    }

    private void serve() {
        ClientSession session;
        LineReader reader;
        String protocol;
        try {
            socket.setSoTimeout(Protocol.HANDSHAKE_TIMEOUT_MS);
            socket.startHandshake();
            protocol = socket.getSession().getProtocol();
            reader = new LineReader(socket.getInputStream(), Protocol.MAX_LINE_BYTES);
            session = new ClientSession(id, ip, socket.getOutputStream(), socket,
                    server.options().sendQueueCapacity());
        } catch (IOException | RuntimeException e) {
            // Plain TCP, a bad protocol version or a stalled handshake all end here, before any registry entry.
            LOG.warning("[BLOCK] TLS handshake failed: client " + id + " (" + ip + ")");
            closeQuietly();
            return;
        }

        session.start(e -> server.removeClient(id, ChatServer.REASON_SEND_FAILED));
        server.registry().add(session);
        LOG.info("[PASS] TLS authenticated: client " + id + " (" + ip + ") " + protocol);

        String reason = "internal error";
        try {
            reason = readLoop(session, reader);
        } catch (RuntimeException e) {
            // Log the type only; the message of an exception raised while parsing could echo client input.
            LOG.warning("Unexpected error in client " + id + ": " + e.getClass().getSimpleName());
            reason = "internal error: " + e.getClass().getSimpleName();
        } finally {
            // Idempotent: the reason is only logged if nobody (e.g. the writer) removed the client first.
            server.removeClient(id, reason);
            if (claimedUsername != null) {
                // Covers a failure between claiming the name and markAuthenticated(); no-op otherwise.
                server.registry().releaseUsername(claimedUsername, id);
            }
        }
    }

    /** Reads until the connection should end and returns the reason for the disconnect log. */
    private String readLoop(ClientSession session, LineReader reader) {
        // One overall budget for logging in: it is not renewed by garbage sent before authenticating.
        long loginDeadline = System.nanoTime() + server.options().loginTimeout().toNanos();
        while (true) {
            try {
                if (!session.isAuthenticated()) {
                    long remainingNanos = loginDeadline - System.nanoTime();
                    if (remainingNanos <= 0) {
                        return "login timeout";
                    }
                    // soTimeout 0 would mean "wait forever", so never round down to 0.
                    socket.setSoTimeout((int) Math.min(Integer.MAX_VALUE,
                            Math.max(1, TimeUnit.NANOSECONDS.toMillis(remainingNanos))));
                }
                String line = reader.readLine();
                if (line == null) {
                    return "connection closed";
                }
                ChatMessage message;
                try {
                    message = JsonCodec.decode(line);
                } catch (InvalidMessageException e) {
                    if (!session.send(ChatMessage.error("INVALID_JSON"))) {
                        return ChatServer.REASON_SEND_QUEUE_FULL;
                    }
                    continue;
                }
                String closeReason = session.isAuthenticated()
                        ? handleAuthenticated(session, message)
                        : handleUnauthenticated(session, message);
                if (closeReason != null) {
                    return closeReason;
                }
            } catch (MessageTooLargeException e) {
                // The stream cannot be re-synchronised after an overlong line, so reply and close.
                session.send(ChatMessage.error("MESSAGE_TOO_LARGE"));
                return "message too large";
            } catch (SocketTimeoutException e) {
                return session.isAuthenticated() ? "io error: SocketTimeoutException" : "login timeout";
            } catch (IOException e) {
                return "io error: " + e.getClass().getSimpleName();
            }
        }
    }

    /** Returns null to keep reading, or the reason to close the connection. */
    private String handleUnauthenticated(ClientSession session, ChatMessage message) throws IOException {
        MessageType type = message.messageType().orElse(null);
        if (type == MessageType.LOGIN) {
            return handleLogin(session, message);
        }
        if (type == MessageType.REGISTER) {
            return handleRegister(session, message);
        }
        return session.send(ChatMessage.error("NOT_AUTHENTICATED")) ? null : ChatServer.REASON_SEND_QUEUE_FULL;
    }

    private String handleLogin(ClientSession session, ChatMessage message) throws IOException {
        String username = UserStore.normalize(message.getUsername());
        LoginThrottle throttle = server.options().throttle();

        if (throttle.isLocked(ip, username)) {
            // Checked before verifying so a locked pair cannot be used to keep guessing.
            LOG.warning("[BLOCK] Login throttled: client " + id);
            session.send(ChatMessage.loginResult(false, null, LOGIN_THROTTLED));
            return "login throttled";
        }

        char[] password = message.getPassword() == null ? new char[0] : message.getPassword().toCharArray();
        boolean valid;
        try {
            valid = server.users().verify(message.getUsername(), password);
        } finally {
            Arrays.fill(password, '\0');
            message.setPassword(null);
        }

        if (!valid) {
            throttle.recordFailure(ip, username);
            LOG.warning("[BLOCK] Login failed: client " + id);
            session.send(ChatMessage.loginResult(false, null, LOGIN_BAD_CREDENTIALS));
            return "login failed";
        }
        if (!server.registry().tryClaimUsername(username, id)) {
            session.send(ChatMessage.loginResult(false, null, LOGIN_ALREADY_ONLINE));
            return "username already online";
        }

        throttle.recordSuccess(ip, username);
        return completeLogin(session, username, ChatMessage.loginResult(true, id, null), false);
    }

    /**
     * Creates an account and logs the connection into it. Every attempt counts against the per-IP
     * register throttle; every failure replies, logs without username or password, and closes.
     */
    private String handleRegister(ClientSession session, ChatMessage message) throws IOException {
        LoginThrottle throttle = server.options().registerThrottle();
        if (throttle.isLocked(ip, REGISTER_THROTTLE_KEY)) {
            message.setPassword(null);
            return rejectRegister(session, "throttled", REGISTER_THROTTLED);
        }
        throttle.recordFailure(ip, REGISTER_THROTTLE_KEY);

        String username = UserStore.normalize(message.getUsername());
        char[] password = message.getPassword() == null ? null : message.getPassword().toCharArray();
        String encoded;
        try {
            if (!AccountRules.validUsername(username)) {
                return rejectRegister(session, "invalid username", REGISTER_INVALID_USERNAME);
            }
            if (!AccountRules.validPassword(password)) {
                return rejectRegister(session, "weak password", REGISTER_WEAK_PASSWORD);
            }
            // Hashed before touching the store, so the slow PBKDF2 never runs under its lock.
            encoded = PasswordHasher.hash(password, server.users().hashIterations());
        } finally {
            if (password != null) {
                Arrays.fill(password, '\0');
            }
            message.setPassword(null);
        }

        switch (server.users().register(username, encoded)) {
            case TAKEN:
                return rejectRegister(session, "taken", REGISTER_TAKEN);
            case FULL:
                return rejectRegister(session, "full", REGISTER_FULL);
            case FAILED:
                // UserStore already logged the exception type.
                return rejectRegister(session, "save failed", REGISTER_FAILED);
            case CREATED:
            default:
                break;
        }
        if (!server.registry().tryClaimUsername(username, id)) {
            // Only possible if another connection logged into the brand-new account first.
            return rejectRegister(session, "save failed", REGISTER_FAILED);
        }
        LOG.info("[PASS] Registered: client " + id);
        return completeLogin(session, username, ChatMessage.registerResult(true, id, null), true);
    }

    private String rejectRegister(ClientSession session, String why, String content) {
        LOG.warning("[BLOCK] Register rejected (" + why + "): client " + id);
        session.send(ChatMessage.registerResult(false, null, content));
        return "register failed";
    }

    /**
     * Turns a connection whose username is already claimed into an authenticated session: sends
     * {@code result}, the roster and group list, then announces the user. A {@code newAccount}
     * also broadcasts the roster first, because everyone else's member list has changed.
     */
    private String completeLogin(ClientSession session, String username, ChatMessage result, boolean newAccount)
            throws IOException {
        claimedUsername = username;
        // The result is queued before the session becomes visible to broadcasts, otherwise another
        // client's join notice could reach this client ahead of its own login_result.
        if (!session.send(result)) {
            return ChatServer.REASON_SEND_QUEUE_FULL;
        }
        session.markAuthenticated(username);
        socket.setSoTimeout(0);
        if (!sendSocialState(session, username)) return ChatServer.REASON_SEND_QUEUE_FULL;
        if (!sendChecked(session, roster())) return ChatServer.REASON_SEND_QUEUE_FULL;
        // Under the group lock, so a change made meanwhile cannot be overtaken by this older snapshot.
        if (!server.groupCommands().sendGroupsOf(username, group -> sendChecked(session, group))) {
            return ChatServer.REASON_SEND_QUEUE_FULL;
        }
        if (newAccount) {
            // Everyone's member list gained an entry; this session receives a duplicate, which is harmless.
            server.broadcast(roster());
        }
        server.broadcast(ChatMessage.presence(username, true));
        server.broadcast(ChatMessage.system(username + " đã tham gia"));
        return null;
    }

    /**
     * Sends the user's own profile, one {@code friend} line per relationship, the end marker, and then one
     * {@code profile} line for every other user with a customised display name, avatar or cover, so lobby and group
     * messages from non-friends show names and avatars. Held under the friend store's lock so a concurrent
     * request or profile update cannot slip a newer line in between the snapshot and the queued lines
     * (a stale line would overwrite the newer state).
     */
    private boolean sendSocialState(ClientSession session, String username) {
        ProfileStore.Profile own = server.profiles().get(username);
        if (!sendChecked(session, publicProfile(own))) return false;
        synchronized (server.friends()) {
            List<Map.Entry<String, FriendStore.Relation>> relations =
                    new ArrayList<>(server.friends().relationsOf(username).entrySet());
            relations.sort(Map.Entry.comparingByKey());
            for (Map.Entry<String, FriendStore.Relation> entry : relations) {
                if (!sendChecked(session, server.friendLine(entry.getKey(), entry.getValue()))) return false;
            }
            if (!sendChecked(session, ChatMessage.friendListEnd())) return false;
            // At most one line per registered user (UserStore.MAX_USERS), well inside the send queue.
            for (ProfileStore.Profile profile : server.profiles().customProfiles()) {
                if (profile.username().equals(username)) continue;
                if (!sendChecked(session, publicProfile(profile))) return false;
            }
        }
        return true;
    }

    private ChatMessage roster() {
        return ChatMessage.userList(server.users().usernames(), server.registry().authenticatedSnapshot()
                .stream().map(ClientSession::username).sorted().toList());
    }

    /** Routes one message of an authenticated session. Returns null to keep reading, or the close reason. */
    private String handleAuthenticated(ClientSession session, ChatMessage message) throws IOException {
        MessageType type = message.messageType().orElse(null);
        if (type == null) {
            return reply(session, "UNKNOWN_TYPE");
        }
        switch (type) {
            case MESSAGE:
                return handleChat(session, message);
            case GROUP_CREATE:
                return groupResult(session, server.groupCommands().create(session.username(), message));
            case GROUP_ADD:
                return groupResult(session, server.groupCommands().add(session.username(), message));
            case GROUP_REMOVE:
                return groupResult(session, server.groupCommands().remove(session.username(), message));
            case GROUP_LEAVE:
                return groupResult(session, server.groupCommands().leave(session.username(), message));
            case GROUP_RENAME:
                return groupResult(session, server.groupCommands().rename(session.username(), message));
            case HISTORY_REQUEST:
                return handleHistory(session, message);
            case FILE_LIST_REQUEST:
                return handleFileList(session, message);
            case USER_SEARCH:
                return handleSearch(session, message);
            case FRIEND_REQUEST:
                return handleFriendRequest(session, message);
            case FRIEND_RESPONSE:
                return handleFriendResponse(session, message);
            case FRIEND_REMOVE:
                return handleFriendRemove(session, message);
            case PROFILE_UPDATE:
                return handleProfileUpdate(session, message);
            case PROFILE_REQUEST:
                return handleProfileRequest(session, message);
            case FILE_START:
                server.fileTransfers().onStart(session, message); return null;
            case FILE_CHUNK:
                server.fileTransfers().onChunk(session, message); return null;
            case FILE_END:
                server.fileTransfers().onEnd(session, message); return null;
            case FILE_GET:
                server.fileTransfers().onGet(session, message); return null;
            case FILE_DELETE:
                server.fileTransfers().onDelete(session, message); return null;
            case LOGIN:
            case REGISTER:
                message.setPassword(null);
                return reply(session, "ALREADY_AUTHENTICATED");
            case DISCONNECT:
                return "client requested";
            default:
                // login_result, system, user_left and error only ever travel server -> client.
                return reply(session, "UNKNOWN_TYPE");
        }
    }

    private String handleChat(ClientSession session, ChatMessage message) throws IOException {
        String to = conversation(message);
        String error = server.sendError(session.username(), to);
        if (error != null) return reply(session, error, message.getFileId(), to);
        String content = message.getContent();
        if (content == null || content.isBlank()) {
            return reply(session, "EMPTY_MESSAGE");
        }
        // The server adds clientId and from, so the outgoing line is longer than the incoming one and
        // must be checked on its own: an oversized line would break the 4096-byte limit for receivers.
        ChatMessage chat = ChatMessage.chatIn(to, id, session.username(), content, server.clock().millis());
        try {
            if (!server.publish(chat)) {
                return reply(session, "MESSAGE_TOO_LARGE");
            }
        } catch (IOException e) {
            // Only storing can fail here, so nothing was delivered; the connection itself is fine.
            LOG.warning("Message not stored: " + e.getClass().getSimpleName() + ": " + e.getMessage());
            return reply(session, MESSAGE_NOT_SAVED, null, to);
        }
        return null;
    }

    /** Turns a {@link GroupCommands} result into the reply: null means the change was applied. */
    private String groupResult(ClientSession session, String errorCode) {
        return errorCode == null ? null : reply(session, errorCode);
    }

    /** Answers a {@code user_search} with up to ten {@code search_result} lines and a {@code search_end}. */
    private String handleSearch(ClientSession session, ChatMessage message) {
        String query = message.getQuery() == null ? "" : message.getQuery().strip();
        if (query.isEmpty() || query.length() > MAX_QUERY_LENGTH) return reply(session, "INVALID_QUERY");
        String me = session.username();
        // "@binh" is an ID lookup: exact username match only, never a name search.
        boolean idOnly = query.startsWith("@");
        String idQuery = (idOnly ? query.substring(1) : query).strip().toLowerCase(Locale.ROOT);
        String nameKey = ProfileStore.searchKey(query);

        record Hit(String username, ProfileStore.Profile profile, FriendStore.Relation relation, String sortKey) {}
        List<Hit> hits = new ArrayList<>();
        for (String username : server.users().usernames()) {
            if (username.equals(me)) continue;
            ProfileStore.Profile profile = server.profiles().get(username);
            boolean idHit = !idQuery.isEmpty() && username.equals(idQuery);
            // An empty key (e.g. only combining marks) would match every name, so it never counts.
            boolean nameHit = !idOnly && !nameKey.isEmpty()
                    && ProfileStore.searchKey(profile.displayName()).contains(nameKey);
            if (idHit || nameHit) {
                hits.add(new Hit(username, profile, server.friends().relation(me, username),
                        ProfileStore.searchKey(profile.displayName())));
            }
        }
        hits.sort(Comparator
                .comparing((Hit hit) -> hit.relation() != FriendStore.Relation.FRIENDS)
                .thenComparing(Hit::sortKey)
                .thenComparing(Hit::username));
        for (Hit hit : hits.subList(0, Math.min(MAX_SEARCH_RESULTS, hits.size()))) {
            if (!sendChecked(session, ChatMessage.searchResult(hit.username(), hit.profile().displayName(),
                    hit.profile().avatarFileId(), hit.relation().name().toLowerCase(Locale.ROOT)))) {
                return ChatServer.REASON_SEND_QUEUE_FULL;
            }
        }
        return sendChecked(session, ChatMessage.searchEnd(query)) ? null : ChatServer.REASON_SEND_QUEUE_FULL;
    }

    private String handleFriendRequest(ClientSession session, ChatMessage message) throws IOException {
        String me = session.username();
        String target = UserStore.normalize(message.getTo());
        if (!server.users().exists(target)) return reply(session, "USER_NOT_FOUND");
        if (target.equals(me)) return reply(session, "INVALID_QUERY");
        // The store call and both notifications share one lock, so two users requesting each other at
        // the same moment cannot interleave their notices (a late "outgoing" would hide "friends").
        synchronized (server.friends()) {
            FriendStore.Relation before = server.friends().relation(me, target);
            FriendStore.Relation relation = server.friends().request(me, target);
            server.sendToUser(me, server.friendLine(target, relation));
            // The target only hears about a real change: a repeated request or one to a friend is a no-op.
            if (before == FriendStore.Relation.NONE || before == FriendStore.Relation.INCOMING) {
                server.sendToUser(target, server.friendLine(me, relation == FriendStore.Relation.FRIENDS
                        ? FriendStore.Relation.FRIENDS : FriendStore.Relation.INCOMING));
            }
        }
        return null;
    }

    private String handleFriendResponse(ClientSession session, ChatMessage message) throws IOException {
        String me = session.username();
        String requester = UserStore.normalize(message.getTo());
        if (message.getAccept() == null || requester.equals(me)) return reply(session, "INVALID_QUERY");
        if (!server.users().exists(requester)) return reply(session, "USER_NOT_FOUND");
        boolean accept = message.getAccept();
        synchronized (server.friends()) {
            if (!server.friends().respond(me, requester, accept)) {
                // No such pending request: tell the responder the real state so a stale view can correct itself.
                server.sendToUser(me, server.friendLine(requester, server.friends().relation(me, requester)));
            } else if (accept) {
                server.sendToUser(me, server.friendLine(requester, FriendStore.Relation.FRIENDS));
                server.sendToUser(requester, server.friendLine(me, FriendStore.Relation.FRIENDS));
            } else {
                server.sendToUser(me, server.friendLine(requester, FriendStore.Relation.NONE));
                server.sendToUser(requester, server.friendLine(me, FriendStore.Relation.NONE));
            }
        }
        return null;
    }

    /** Ends a friendship and tells both sides; groups and stored direct history are not touched. */
    private String handleFriendRemove(ClientSession session, ChatMessage message) throws IOException {
        String me = session.username();
        String target = UserStore.normalize(message.getTo());
        if (!server.users().exists(target)) return reply(session, "USER_NOT_FOUND");
        if (target.equals(me)) return reply(session, "INVALID_QUERY");
        synchronized (server.friends()) {
            if (!server.friends().unfriend(me, target)) return reply(session, "NOT_FRIENDS");
            server.sendToUser(me, server.friendLine(target, FriendStore.Relation.NONE));
            server.sendToUser(target, server.friendLine(me, FriendStore.Relation.NONE));
        }
        return null;
    }

    /**
     * Applies a change of display name, avatar, cover or details, then sends the public part of the stored
     * profile to every online user, the sender included, so names and avatars show in the lobby and groups
     * too. A null field keeps its current value. Taken under the friend store's lock (the same lock as
     * {@link #sendSocialState}) so two quick updates reach everyone in order and a logging-in user never
     * gets a stale snapshot.
     */
    private String handleProfileUpdate(ClientSession session, ChatMessage message) {
        String me = session.username();
        String avatarFileId = message.getAvatarFileId();
        String coverFileId = message.getCoverFileId();
        try {
            String name = message.getDisplayName() == null ? null : ProfileStore.normalizeDisplayName(message.getDisplayName());
            String birthDate = message.getBirthDate() == null ? null
                    : ProfileStore.normalizeBirthDate(message.getBirthDate(),
                            LocalDate.now(server.clock().withZone(ZoneId.systemDefault())));
            String gender = message.getGender() == null ? null : ProfileStore.normalizeGender(message.getGender());
            String bio = message.getBio() == null ? null : ProfileStore.normalizeBio(message.getBio());
            if (avatarFileId != null && !ownsProfileImage(me, avatarFileId, FileTransfers.AVATAR_KIND)) {
                return reply(session, "INVALID_PROFILE");
            }
            if (coverFileId != null && !ownsProfileImage(me, coverFileId, FileTransfers.COVER_KIND)) {
                return reply(session, "INVALID_PROFILE");
            }
            ProfileStore.Profile current = server.profiles().get(me);
            String candidate = JsonCodec.encode(ChatMessage.profile(me, name == null ? current.displayName() : name,
                    avatarFileId == null ? current.avatarFileId() : avatarFileId,
                    coverFileId == null ? current.coverFileId() : coverFileId));
            if (!Protocol.fitsLine(candidate)) return reply(session, "INVALID_PROFILE");
            synchronized (server.friends()) {
                ProfileStore.Profile updated = server.profiles().update(me,
                        new ProfileStore.Change(name, avatarFileId, birthDate, gender, bio, coverFileId));
                // The line was size-checked above, and broadcast skips sessions that are not authenticated yet.
                server.broadcast(publicProfile(updated));
            }
            return null;
        } catch (IllegalArgumentException e) {
            return reply(session, "INVALID_PROFILE");
        } catch (IOException e) {
            LOG.warning("Profile save failed: " + e.getClass().getSimpleName());
            return reply(session, "INVALID_PROFILE");
        }
    }

    /**
     * Answers with one user's profile; birth date, gender and bio only go to the owner and to friends.
     * Taken under the friend store's lock so the answer cannot overtake a newer friendship change.
     */
    private String handleProfileRequest(ClientSession session, ChatMessage message) {
        String me = session.username();
        String target = UserStore.normalize(message.getTo());
        if (!server.users().exists(target)) return reply(session, "USER_NOT_FOUND");
        synchronized (server.friends()) {
            boolean self = target.equals(me);
            FriendStore.Relation relation = self ? null : server.friends().relation(me, target);
            boolean detailed = self || relation == FriendStore.Relation.FRIENDS;
            ProfileStore.Profile profile = server.profiles().get(target);
            ChatMessage info = ChatMessage.profileInfo(target, profile.displayName(), profile.avatarFileId(),
                    profile.coverFileId(), self ? "self" : relation.name().toLowerCase(Locale.ROOT),
                    detailed ? profile.birthDate() : null,
                    detailed ? profile.gender() : null,
                    detailed ? profile.bio() : null);
            return sendChecked(session, info) ? null : ChatServer.REASON_SEND_QUEUE_FULL;
        }
    }

    /** The broadcast view of a profile: never carries birth date, gender or bio. */
    private static ChatMessage publicProfile(ProfileStore.Profile profile) {
        return ChatMessage.profile(profile.username(), profile.displayName(), profile.avatarFileId(),
                profile.coverFileId());
    }

    /** True when the file is a completed {@code kind} upload by {@code user} into their own {@code avatar:<user>}. */
    private boolean ownsProfileImage(String user, String fileId, String kind) throws IOException {
        FileStore.FileMeta meta = server.files().meta(fileId).orElse(null);
        return meta != null && user.equals(meta.uploader())
                && ConversationIds.avatar(user).equals(meta.conversationId())
                && kind.equals(meta.kind());
    }

    private String handleHistory(ClientSession session, ChatMessage message) throws IOException {
        String to = conversation(message);
        String error = server.conversationError(session.username(), to);
        if (error != null) return reply(session, error, null, to);
        for (ChatMessage stored : server.history().recent(to, Protocol.HISTORY_LIMIT)) {
            ChatMessage history = stored.copy();
            history.setHistory(true);
            String line = JsonCodec.encode(history);
            if (!Protocol.fitsLine(line)) return reply(session, "MESSAGE_TOO_LARGE", null, to);
            if (!session.enqueueBulk(line, Duration.ofSeconds(30))) return ChatServer.REASON_SEND_QUEUE_FULL;
        }
        return sendChecked(session, ChatMessage.historyEnd(to)) ? null : ChatServer.REASON_SEND_QUEUE_FULL;
    }

    /** Lists the completed files of a group, DM or album the user can read; the lobby has no shared-file list. */
    private String handleFileList(ClientSession session, ChatMessage message) throws IOException {
        String to = message.getTo();
        String error;
        if (ConversationIds.isAlbum(to)) {
            // An album is not a chat conversation, so conversationError does not know it.
            error = server.canAccess(session.username(), to) ? null : "NOT_FRIENDS";
        } else {
            error = ConversationIds.isLobby(to) ? "UNKNOWN_CONVERSATION"
                    : server.conversationError(session.username(), to);
        }
        if (error != null) return reply(session, error, null, to);
        for (FileStore.StoredFile file : server.files().list(to, FILE_LIST_LIMIT)) {
            FileStore.FileMeta meta = file.meta();
            String line = JsonCodec.encode(ChatMessage.fileInfo(to, meta.fileId(), meta.fileName(), meta.mime(),
                    meta.size(), meta.kind(), meta.uploader(), file.uploadedAt(), meta.caption()));
            // Up to 200 lines: bulk enqueue keeps room for ordinary messages, like history replies.
            if (!session.enqueueBulk(line, Duration.ofSeconds(30))) return ChatServer.REASON_SEND_QUEUE_FULL;
        }
        return sendChecked(session, ChatMessage.fileListEnd(to)) ? null : ChatServer.REASON_SEND_QUEUE_FULL;
    }

    private static String conversation(ChatMessage message) {
        return message.getTo() == null ? ConversationIds.LOBBY : message.getTo();
    }

    private static boolean sendChecked(ClientSession session, ChatMessage message) {
        String line = JsonCodec.encode(message);
        return session.enqueue(Protocol.fitsLine(line) ? line : JsonCodec.encode(ChatMessage.error("MESSAGE_TOO_LARGE")));
    }

    /** Queues an error reply; a full queue means the client is too slow and gets dropped. */
    private String reply(ClientSession session, String errorCode) {
        return session.send(ChatMessage.error(errorCode)) ? null : ChatServer.REASON_SEND_QUEUE_FULL;
    }

    private String reply(ClientSession session, String code, String fileId, String to) {
        return sendChecked(session, ChatMessage.error(code, fileId, to)) ? null : ChatServer.REASON_SEND_QUEUE_FULL;
    }

    private void closeQuietly() {
        try {
            socket.close();
        } catch (IOException ignored) {
            // Nothing useful to do when closing a dead connection.
        }
    }
}
