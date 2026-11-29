package com.gaeul.allin;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Croli 的 OAuth 2.0 授权码 + PKCE 流程，回调落在本机 127.0.0.1 随机端口。
 *
 * <p>Clerk（clerk.croli.net）是标准 OIDC 提供方，支持 GitHub 登录。授权页在 WebView 里打开，
 * 用户在页面上点「Continue with GitHub」完成登录；回调既可以由 WebView 导航拦截
 * （{@link #acceptCallbackNavigation}），也可以由后台 accept 线程接收（浏览器场景），
 * 两条路都走同一套 state 校验，先到先得。</p>
 *
 * <p>安全边界与 {@link RaccoonAuthorizationFlow} 一致：只绑定回环、校验 Host、
 * state 必须恰好出现一次且常量时间比较、超时与 close 都会唤醒等待方。</p>
 */
public final class CroliAuthorizationFlow implements AutoCloseable {
    public static final String AUTHORIZE_URL = "https://clerk.croli.net/oauth/authorize";
    public static final String TOKEN_URL = "https://clerk.croli.net/oauth/token";
    public static final String CLIENT_ID = "znV4SkcUsY1AektQ";
    static final String CALLBACK_PATH = "/callback";
    static final long DEFAULT_TIMEOUT_MILLIS = 5L * 60L * 1000L;
    private static final int MAX_QUERY = 12288;

    public static final class Callback {
        public final String code;
        public final boolean denied;
        public final boolean timedOut;
        private Callback(String code, boolean denied, boolean timedOut) {
            this.code = code; this.denied = denied; this.timedOut = timedOut;
        }
    }

    public interface Listener { void onCallback(Callback callback); }

    private final ServerSocket server;
    private final String state;
    private final String verifier;
    private final String challenge;
    private final long deadlineNanos;
    private final Listener listener;
    private final AtomicBoolean finished = new AtomicBoolean();
    private final Thread acceptThread;

    private CroliAuthorizationFlow(long timeoutMillis, Listener listener) throws IOException {
        if (timeoutMillis <= 0 || timeoutMillis > DEFAULT_TIMEOUT_MILLIS || listener == null)
            throw new IllegalArgumentException("invalid Croli authorization flow arguments");
        this.listener = listener;
        this.verifier = randomVerifier();
        this.challenge = challengeOf(verifier);
        this.state = randomState();
        this.server = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"));
        this.server.setSoTimeout(1000);
        this.deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        this.acceptThread = new Thread(this::acceptLoop, "croli-oauth-callback");
        this.acceptThread.setDaemon(true);
        this.acceptThread.start();
    }

    public static CroliAuthorizationFlow start(Listener listener) throws IOException {
        return new CroliAuthorizationFlow(DEFAULT_TIMEOUT_MILLIS, listener);
    }

    public String redirectUri() {
        return "http://127.0.0.1:" + server.getLocalPort() + CALLBACK_PATH;
    }

    /** PKCE 的 code_verifier，换 token 时必须原样回传。 */
    public String codeVerifier() { return verifier; }

    public String authorizeUrl() {
        return AUTHORIZE_URL + "?client_id=" + encode(CLIENT_ID)
                + "&response_type=code"
                + "&redirect_uri=" + encode(redirectUri())
                + "&scope=" + encode("openid profile email")
                + "&code_challenge=" + encode(challenge)
                + "&code_challenge_method=S256"
                + "&state=" + encode(state);
    }

    public String stateForTest() { return state; }
    public String challengeForTest() { return challenge; }
    public int portForTest() { return server.getLocalPort(); }

    /** True only for the exact loopback callback endpoint belonging to this pending flow. */
    public boolean ownsCallbackUrl(String value) {
        try {
            URI uri = new URI(value);
            return "http".equalsIgnoreCase(uri.getScheme()) && "127.0.0.1".equals(uri.getHost())
                    && uri.getPort() == server.getLocalPort() && uri.getRawUserInfo() == null
                    && CALLBACK_PATH.equals(uri.getPath()) && uri.getRawFragment() == null;
        } catch (Exception ignored) { return false; }
    }

    /** Handle a WebView navigation to the registered redirect without letting it load. */
    public boolean acceptCallbackNavigation(String value) {
        if (!ownsCallbackUrl(value) || finished.get()) return false;
        try {
            URI uri = new URI(value);
            Callback callback = validateQuery(uri.getRawQuery());
            if (callback == null) return false;
            complete(callback);
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private void acceptLoop() {
        while (!finished.get() && System.nanoTime() < deadlineNanos) {
            Socket socket = null;
            try {
                socket = server.accept();
                socket.setSoTimeout(3000);
                if (!socket.getInetAddress().isLoopbackAddress()) {
                    reply(socket, 403, "Forbidden");
                    continue;
                }
                Request request = readRequest(socket);
                if (request == null || !validHost(request.host) || !"GET".equals(request.method)) {
                    reply(socket, 400, "Invalid callback");
                    continue;
                }
                URI uri = new URI(request.target);
                if (!CALLBACK_PATH.equals(uri.getPath())) {
                    reply(socket, 404, "Not found");
                    continue;
                }
                Callback callback = validateQuery(uri.getRawQuery());
                if (callback == null) {
                    reply(socket, 400, "Callback validation failed");
                    continue;
                }
                reply(socket, 200, "Authorization received. Return to All In.");
                complete(callback);
            } catch (SocketTimeoutException ignored) {
                // Poll the bounded flow deadline and cancellation flag.
            } catch (Exception ignored) {
                if (socket != null) try { reply(socket, 400, "Invalid callback"); } catch (Exception ignoredAgain) { }
            } finally {
                if (socket != null) try { socket.close(); } catch (IOException ignored) { }
            }
        }
        if (!finished.get()) complete(new Callback("", false, true));
    }

    private boolean validHost(String host) {
        return host != null && host.equals("127.0.0.1:" + server.getLocalPort());
    }

    private Callback validateQuery(String query) {
        if (System.nanoTime() >= deadlineNanos || finished.get()) return null;
        Map<String, List<String>> values = parseQuery(query);
        if (values == null || values.get("state") == null || values.get("state").size() != 1
                || !constantTimeEquals(state, values.get("state").get(0))) return null;
        List<String> errors = values.get("error");
        if (errors != null) {
            if (values.containsKey("code") || errors.size() != 1 || errors.get(0).isEmpty()) return null;
            return new Callback("", true, false);
        }
        List<String> codes = values.get("code");
        if (codes == null || codes.size() != 1) return null;
        String code = codes.get(0);
        if (code.isEmpty() || code.length() > 4096) return null;
        return new Callback(code, false, false);
    }

    private synchronized void complete(Callback callback) {
        if (!finished.compareAndSet(false, true)) return;
        try { listener.onCallback(callback); } catch (Throwable ignored) { }
        closeQuietly();
    }

    private void closeQuietly() {
        try { server.close(); } catch (IOException ignored) { }
    }

    @Override public void close() {
        finished.set(true);
        closeQuietly();
    }

    // ---- helpers ----

    private static final class Request {
        final String method, target, host;
        Request(String method, String target, String host) { this.method = method; this.target = target; this.host = host; }
    }

    private static Request readRequest(Socket socket) throws IOException {
        InputStream in = socket.getInputStream();
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') break;
            if (buffer.size() >= 4096) return null;
            if (b != '\r') buffer.write(b);
        }
        String line = new String(buffer.toByteArray(), StandardCharsets.ISO_8859_1);
        String[] parts = line.split(" ");
        if (parts.length < 3) return null;
        String host = null;
        // 读剩余的头部行，只取 Host
        for (int i = 0; i < 64; i++) {
            ByteArrayOutputStream header = new ByteArrayOutputStream();
            while ((b = in.read()) != -1) {
                if (b == '\n') break;
                if (header.size() >= 4096) return null;
                if (b != '\r') header.write(b);
            }
            String value = new String(header.toByteArray(), StandardCharsets.ISO_8859_1);
            if (value.isEmpty()) break;
            int colon = value.indexOf(':');
            if (colon > 0 && "host".equalsIgnoreCase(value.substring(0, colon).trim()))
                host = value.substring(colon + 1).trim();
        }
        return new Request(parts[0], parts[1], host);
    }

    private static void reply(Socket socket, int status, String text) throws IOException {
        byte[] body = (text + "\n").getBytes(StandardCharsets.UTF_8);
        String head = "HTTP/1.1 " + status + " " + (status == 200 ? "OK" : "Error") + "\r\n"
                + "Content-Type: text/plain; charset=utf-8\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Referrer-Policy: no-referrer\r\n"
                + "Content-Security-Policy: default-src 'none'\r\n"
                + "Connection: close\r\n\r\n";
        OutputStream out = socket.getOutputStream();
        out.write(head.getBytes(StandardCharsets.ISO_8859_1));
        out.write(body);
        out.flush();
    }

    private static Map<String, List<String>> parseQuery(String query) {
        if (query == null || query.length() > MAX_QUERY) return null;
        Map<String, List<String>> values = new HashMap<>();
        if (query.isEmpty()) return values;
        for (String pair : query.split("&", -1)) {
            int equals = pair.indexOf('=');
            String key = equals < 0 ? pair : pair.substring(0, equals);
            String value = equals < 0 ? "" : pair.substring(equals + 1);
            try {
                key = URLDecoderCompat.decode(key);
                value = URLDecoderCompat.decode(value);
            } catch (Exception invalid) { return null; }
            if (key.isEmpty() || key.length() > 256) return null;
            List<String> list = values.get(key);
            if (list == null) { list = new java.util.ArrayList<>(1); values.put(key, list); }
            list.add(value);
        }
        return values;
    }

    private static boolean constantTimeEquals(String expected, String actual) {
        if (expected == null || actual == null) return false;
        byte[] a = expected.getBytes(StandardCharsets.UTF_8);
        byte[] b = actual.getBytes(StandardCharsets.UTF_8);
        if (a.length != b.length) return false;
        int diff = 0;
        for (int i = 0; i < a.length; i++) diff |= a[i] ^ b[i];
        return diff == 0;
    }

    private static String randomVerifier() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return base64Url(bytes);
    }

    private static String challengeOf(String verifier) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return base64Url(digest);
        } catch (Exception impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static String base64Url(byte[] bytes) {
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String randomState() {
        byte[] bytes = new byte[16];
        new SecureRandom().nextBytes(bytes);
        StringBuilder out = new StringBuilder();
        for (byte value : bytes) out.append(String.format("%02x", value));
        return out.toString();
    }

    private static String encode(String value) {
        try { return URLEncoder.encode(value, "UTF-8"); }
        catch (Exception impossible) { throw new IllegalStateException(impossible); }
    }

    /** 只解码查询参数用的 URLDecoder 包装，避免与 java.net.URLDecoder 的签名干扰。 */
    private static final class URLDecoderCompat {
        static String decode(String value) {
            try { return java.net.URLDecoder.decode(value, "UTF-8"); }
            catch (Exception impossible) { throw new IllegalStateException(impossible); }
        }
    }
}
