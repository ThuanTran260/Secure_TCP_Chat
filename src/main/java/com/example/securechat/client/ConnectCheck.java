package com.example.securechat.client;

import com.example.securechat.common.Protocol;
import com.example.securechat.common.TlsContexts;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.security.cert.CertPathBuilderException;
import java.security.cert.CertPathValidatorException;
import java.security.cert.CertificateException;
import java.security.cert.CertificateExpiredException;
import java.security.cert.CertificateNotYetValidException;
import java.text.Normalizer;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Properties;
import java.util.Set;
import java.util.function.Predicate;
import javax.net.ssl.SSLContext;

/**
 * One-shot connection check for client machines:
 * {@code ConnectCheck <host> [--port N] [--cert path] [--save path]}.
 *
 * <p>Connects with the same TLS checks as the chat client (chain, validity, host name), closes without
 * logging in, prints one ASCII line (Vietnamese without diacritics, safe on any console code page) and
 * exits with a code a batch file can branch on. On success, {@code --save} records
 * {@code server.host}/{@code server.port} in a properties file, keeping its other keys.
 */
public final class ConnectCheck {

    static final int OK = 0;
    // 1 is left to the JVM itself (e.g. UnsupportedClassVersionError on Java < 17).
    static final int BAD_ARGS = 2;
    static final int CERT_MISSING = 3;
    static final int UNREACHABLE = 4;
    static final int TIMEOUT = 5;
    static final int NAME_MISMATCH = 6;
    static final int UNTRUSTED = 7;
    static final int TLS_ERROR = 8;
    static final int SAVE_FAILED = 9;

    static final String DEFAULT_CERT = "certificates/client/server.crt";
    static final String HOST_KEY = "server.host";
    static final String PORT_KEY = "server.port";

    private ConnectCheck() {}

    public static void main(String[] args) {
        System.exit(run(args, System.out));
    }

    static int run(String[] args, PrintStream out) {
        Options options = Options.parse(args);
        if (options == null) {
            return print(out, BAD_ARGS, "Dia chi IP/cong khong hop le.");
        }
        String host = options.host;
        int port = options.port;

        SSLContext ctx;
        try {
            ctx = TlsContexts.client(options.cert);
        } catch (IOException | GeneralSecurityException e) {
            return print(out, CERT_MISSING, "Khong doc duoc chung chi " + options.cert
                    + ". Hay xin file server.crt tu may chu va dat canh connect.bat.");
        }

        String protocol;
        try (ChatClient client = new ChatClient(ctx)) {
            client.connect(host, port, Protocol.CONNECT_TIMEOUT_MS);
            protocol = client.negotiatedProtocol();
        } catch (IOException | RuntimeException e) {
            int code = classify(e);
            return print(out, code, failureMessage(code, host, port, e));
        }

        if (options.save != null) {
            try {
                save(options.save, host, port);
            } catch (IOException e) {
                return print(out, SAVE_FAILED, "Khong ghi duoc client.properties: " + reason(e) + ".");
            }
        }
        return print(out, OK, "Ket noi thanh cong toi " + host + ":" + port + " (" + protocol + ").");
    }

    /**
     * Maps a connect failure to an exit code. Rules are tried in priority order; each rule looks at the
     * whole cause chain, so a wrapped root cause still decides the result.
     */
    static int classify(Throwable failure) {
        if (anyCause(failure, t -> t instanceof CertificateExpiredException
                || t instanceof CertificateNotYetValidException)) {
            return UNTRUSTED;
        }
        if (anyCause(failure, t -> t instanceof CertificateException && t.getMessage() != null
                && (t.getMessage().contains("No subject alternative") || t.getMessage().contains("No name matching")))) {
            return NAME_MISMATCH;
        }
        if (anyCause(failure, t -> t instanceof CertPathValidatorException || t instanceof CertPathBuilderException)) {
            return UNTRUSTED;
        }
        if (anyCause(failure, t -> t instanceof ConnectException || t instanceof NoRouteToHostException
                || t instanceof UnknownHostException)) {
            return UNREACHABLE;
        }
        if (anyCause(failure, t -> t instanceof SocketTimeoutException)) {
            return TIMEOUT;
        }
        return TLS_ERROR;
    }

    private static boolean anyCause(Throwable failure, Predicate<Throwable> test) {
        // Guard against cyclic cause chains.
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable t = failure; t != null && seen.add(t); t = t.getCause()) {
            if (test.test(t)) {
                return true;
            }
        }
        return false;
    }

    private static String failureMessage(int code, String host, int port, Throwable failure) {
        switch (code) {
            case UNREACHABLE:
                return "Khong ket noi duoc toi " + host + ":" + port + ". Kiem tra IP, server da chay chua, "
                        + "firewall may chu da mo cong " + port + " chua.";
            case TIMEOUT:
                return "Het thoi gian cho. May chu khong tra loi (sai IP hoac bi firewall chan).";
            case NAME_MISMATCH:
                return "Chung chi cua may chu khong co IP " + host
                        + ". Chay lai setup.bat tren may chu voi dung IP roi copy lai server.crt.";
            case UNTRUSTED:
                return "Chung chi khong khop voi may chu nay hoac da het han. Copy lai server.crt moi tu may chu.";
            default:
                return "Loi TLS: " + failure.getClass().getName() + ".";
        }
    }

    /** Writes a sibling temp file and moves it over the target, so a crash never leaves a half file. */
    private static void save(Path file, String host, int port) throws IOException {
        Properties props = new Properties();
        if (Files.exists(file)) {
            try (InputStream in = Files.newInputStream(file)) {
                props.load(in);
            }
        }
        props.setProperty(HOST_KEY, host);
        props.setProperty(PORT_KEY, String.valueOf(port));

        Path dir = file.toAbsolutePath().getParent();
        Path tmp = Files.createTempFile(dir, "client", ".tmp");
        try {
            try (OutputStream out = Files.newOutputStream(tmp)) {
                props.store(out, "Written by ConnectCheck");
            }
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static String reason(IOException e) {
        String message = e.getMessage();
        String name = e.getClass().getSimpleName();
        return message == null || message.isBlank() ? name : name + ": " + message;
    }

    private static int print(PrintStream out, int code, String line) {
        out.println(ascii(line));
        out.flush();
        return code;
    }

    /** Drops diacritics (paths and OS messages may be Vietnamese) and replaces anything else non-ASCII. */
    static String ascii(String text) {
        String stripped = Normalizer.normalize(text.replace('\u0111', 'd').replace('\u0110', 'D'), Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "");
        StringBuilder sb = new StringBuilder(stripped.length());
        for (int i = 0; i < stripped.length(); i++) {
            char c = stripped.charAt(i);
            sb.append(c < 128 ? c : '?');
        }
        return sb.toString();
    }

    private static final class Options {
        final String host;
        final int port;
        final Path cert;
        final Path save;

        private Options(String host, int port, Path cert, Path save) {
            this.host = host;
            this.port = port;
            this.cert = cert;
            this.save = save;
        }

        /** Returns null for any malformed command line. */
        static Options parse(String[] args) {
            String host = null;
            String portText = null;
            String cert = null;
            String save = null;
            for (int i = 0; i < args.length; i++) {
                String arg = args[i];
                if (arg.startsWith("--")) {
                    if (i + 1 >= args.length) {
                        return null;
                    }
                    String value = args[++i];
                    switch (arg) {
                        case "--port":
                            if (portText != null) return null;
                            portText = value;
                            break;
                        case "--cert":
                            if (cert != null) return null;
                            cert = value;
                            break;
                        case "--save":
                            if (save != null) return null;
                            save = value;
                            break;
                        default:
                            return null;
                    }
                } else if (host == null) {
                    host = arg.trim();
                } else {
                    return null;
                }
            }
            if (host == null || host.isEmpty() || host.chars().anyMatch(Character::isWhitespace)) {
                return null;
            }
            int port = Protocol.DEFAULT_PORT;
            if (portText != null) {
                if (!portText.matches("[0-9]{1,5}")) {
                    return null;
                }
                port = Integer.parseInt(portText);
                if (port < 1 || port > 65_535) {
                    return null;
                }
            }
            if ((cert != null && cert.isBlank()) || (save != null && save.isBlank())) {
                return null;
            }
            try {
                return new Options(host, port, Path.of(cert != null ? cert : DEFAULT_CERT),
                        save != null ? Path.of(save) : null);
            } catch (RuntimeException e) {
                // InvalidPathException: characters the file system cannot represent.
                return null;
            }
        }
    }
}
