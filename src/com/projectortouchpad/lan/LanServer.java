package com.projectortouchpad.lan;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

final class LanServer {
    interface Receiver {
        boolean enqueue(LanServer server, long generation, String commands);
        String feedback();
    }

    private final ServerSocket listener;
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(
        8, 8, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(8));
    private final Set<Socket> sockets = new HashSet<>();
    private final SecureRandom random = new SecureRandom();
    private final Receiver receiver;
    private final Predicate<String> saveTrust;
    private final byte[][] assets;
    private final int mask;
    private final int subnet;
    private final String host;
    final String url;
    private volatile boolean stopped;
    private String code;
    private String token;
    private String trustDigest;
    private InetAddress owner;
    private long codeUntil;
    private long nextAttempt;
    private int failures;
    private long lastContact;
    private long nextInput;
    private long generation;

    LanServer(Inet4Address address, int prefix, int port, byte[][] assets, Receiver receiver,
            String trustDigest, Predicate<String> saveTrust)
            throws IOException {
        if (!address.isSiteLocalAddress() || prefix < 8 || prefix > 32) {
            throw new IOException("需要可用的私有 IPv4 局域网地址");
        }
        this.assets = assets;
        this.receiver = receiver;
        this.trustDigest = trustDigest;
        this.saveTrust = saveTrust;
        mask = -1 << (32 - prefix);
        subnet = ipv4(address) & mask;
        listener = new ServerSocket();
        try {
            listener.setReuseAddress(true);
            listener.bind(new InetSocketAddress(address, port), 12);
        } catch (IOException failure) {
            listener.close();
            throw failure;
        }
        host = address.getHostAddress() + ":" + listener.getLocalPort();
        url = "http://" + host;
        resetSession();
    }

    void start() {
        Thread thread = new Thread(this::accept, "touchpad-listener");
        thread.setDaemon(true);
        thread.start();
    }

    private static long now() {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime());
    }

    synchronized boolean rotate() {
        if (!trustDigest.isEmpty() && !saveTrust.test("")) return false;
        trustDigest = "";
        resetSession();
        return true;
    }

    private void resetSession() {
        generation++;
        token = null;
        owner = null;
        lastContact = 0;
        nextInput = 0;
        failures = 0;
        nextAttempt = 0;
        code = String.format(Locale.ROOT, "%08d", random.nextInt(100_000_000));
        codeUntil = now() + 120_000;
    }

    synchronized String pairingCode() {
        if (token != null || !trustDigest.isEmpty()) return "已配对";
        return now() < codeUntil ? code : "已过期";
    }

    synchronized boolean connected() {
        return !stopped && token != null && now() - lastContact < 3000;
    }

    synchronized boolean active(long version) {
        return version == generation && connected();
    }

    void stop() {
        stopped = true;
        synchronized (this) {
            resetSession();
        }
        try { listener.close(); } catch (IOException ignored) { }
        synchronized (sockets) {
            for (Socket socket : sockets) close(socket);
        }
        workers.shutdownNow();
    }

    private static void close(Socket socket) {
        try { socket.close(); } catch (IOException ignored) { }
    }

    private static int ipv4(InetAddress address) {
        int number = 0;
        for (byte value : address.getAddress()) number = (number << 8) | (value & 255);
        return number;
    }

    private void accept() {
        while (!stopped) {
            Socket socket;
            try {
                socket = listener.accept();
            } catch (IOException closed) {
                break;
            }
            InetAddress peer = socket.getInetAddress();
            if (!(peer instanceof Inet4Address) || !peer.isSiteLocalAddress()
                    || (ipv4(peer) & mask) != subnet) {
                close(socket);
                continue;
            }
            synchronized (sockets) {
                if (stopped) {
                    close(socket);
                    break;
                }
                sockets.add(socket);
            }
            try {
                workers.execute(() -> serve(socket));
            } catch (java.util.concurrent.RejectedExecutionException busy) {
                remove(socket);
            }
        }
    }

    private void remove(Socket socket) {
        close(socket);
        synchronized (sockets) { sockets.remove(socket); }
    }

    private void serve(Socket socket) {
        try {
            socket.setSoTimeout(4000);
            socket.setTcpNoDelay(true);
            BufferedInputStream in = new BufferedInputStream(socket.getInputStream());
            BufferedOutputStream out = new BufferedOutputStream(socket.getOutputStream());
            while (!stopped && handle(in, out, socket.getInetAddress())) {
                // One request at a time per connection.
            }
        } catch (IOException ignored) {
        } finally {
            remove(socket);
        }
    }

    private boolean handle(BufferedInputStream in, BufferedOutputStream out, InetAddress peer)
            throws IOException {
        long deadline = now() + 4000;
        String[] request = line(in, 1024, deadline).split(" ", -1);
        if (request.length != 3 || !request[2].equals("HTTP/1.1")) return false;
        Map<String, String> headers = new HashMap<>();
        for (int count = 0; ; count++) {
            String header = line(in, 2048, deadline);
            if (header.isEmpty()) break;
            int colon = header.indexOf(':');
            if (count >= 32 || colon <= 0) return false;
            String name = header.substring(0, colon).toLowerCase(Locale.ROOT);
            if (headers.put(name, header.substring(colon + 1).trim()) != null) return false;
        }
        if (!host.equals(headers.get("host")) || headers.containsKey("transfer-encoding")
                || headers.containsKey("expect")) {
            return send(out, 403, "请求地址无效", false);
        }
        boolean keep = !"close".equalsIgnoreCase(headers.get("connection"));
        String length = headers.getOrDefault("content-length", "0");
        if (!length.matches("[0-9]{1,4}")) return send(out, 400, "请求长度无效", false);
        int size = Integer.parseInt(length);
        if (size > 4096) return send(out, 400, "请求过长", false);

        if (request[0].equals("GET") && size == 0) {
            switch (request[1]) {
                case "/": return send(out, 200, "text/html", assets[0], keep);
                case "/app.js": return send(out, 200, "text/javascript", assets[1], keep);
                case "/style.css": return send(out, 200, "text/css", assets[2], keep);
                default: return send(out, 404, "页面不存在", keep);
            }
        }
        if (!request[0].equals("POST")
                || !url.equals(headers.get("origin"))
                || !"1".equals(headers.get("x-touchpad"))
                || !"text/plain".equals(headers.get("content-type"))) {
            return send(out, 403, "请求来源无效", false);
        }
        byte[] bytes = new byte[size];
        for (int offset = 0; offset < size; ) {
            int read = in.read(bytes, offset, size - offset);
            if (read < 0 || now() > deadline) throw new EOFException();
            offset += read;
        }
        String body = new String(bytes, StandardCharsets.UTF_8);
        Reply reply = process(request[1], body, headers.get("x-session"), peer);
        return send(out, reply.status, reply.body, keep);
    }

    private synchronized Reply process(String path, String body, String secret, InetAddress peer) {
        if (stopped) return new Reply(401, "控制已停止");
        long time = now();
        if (path.equals("/pair")) {
            if (token != null || !trustDigest.isEmpty()) {
                return new Reply(409, "投影已配对，换设备请在投影端重新配对");
            }
            if (time >= codeUntil || failures >= 8) {
                return new Reply(410, "请在投影端刷新配对码");
            }
            if (time < nextAttempt) return new Reply(429, "请稍等一秒再试");
            nextAttempt = time + 1000;
            String[] values = body.split(" ", -1);
            if (!equal(code, values[0]) || (values.length != 1
                    && !(values.length == 2 && values[1].equals("remember")))) {
                failures++;
                if (failures >= 8) codeUntil = 0;
                return new Reply(401, "配对码错误");
            }
            String credential = "";
            if (values.length == 2) {
                credential = newKey();
                String digest = digest(credential);
                if (!saveTrust.test(digest)) return new Reply(500, "无法保存配对，请重试");
                trustDigest = digest;
            }
            openSession(peer, time);
            return new Reply(200, credential.isEmpty() ? token : token + "\n" + credential);
        }
        if (path.equals("/resume")) {
            if (!body.isEmpty() || trustDigest.isEmpty() || !isKey(secret)
                    || !equal(trustDigest, digest(secret))) {
                return new Reply(401, "手机配对已失效，请重新配对");
            }
            if (connected()) return new Reply(409, "控制已在其他页面打开，关闭旧页面后会重连");
            openSession(peer, time);
            return new Reply(200, token);
        }
        if (!path.equals("/control")) return new Reply(404, "接口不存在");
        if (token == null || !peer.equals(owner) || !equal(token, secret)) {
            return new Reply(401, "配对已失效，请重新连接");
        }
        if (!body.isEmpty() && !validCommands(body)) return new Reply(400, "操作格式无效");
        if (!body.isEmpty() && time < nextInput) return new Reply(429, "操作过快");
        if (time - lastContact >= 3000) generation++;
        lastContact = time;
        if (!body.isEmpty()) {
            nextInput = time + 12;
            if (!receiver.enqueue(this, generation, body)) return new Reply(429, "操作过快");
        }
        return new Reply(200, receiver.feedback());
    }

    private void openSession(InetAddress peer, long time) {
        generation++;
        token = newKey();
        owner = peer;
        lastContact = time;
        nextInput = 0;
    }

    private String newKey() {
        byte[] key = new byte[32];
        random.nextBytes(key);
        return hex(key);
    }

    private static boolean isKey(String key) {
        return key != null && key.matches("[0-9a-f]{64}");
    }

    private static String digest(String key) {
        try {
            return hex(MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException missing) {
            throw new AssertionError(missing);
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte part : bytes) {
            result.append(Character.forDigit((part & 255) >>> 4, 16));
            result.append(Character.forDigit(part & 15, 16));
        }
        return result.toString();
    }

    private static final java.util.regex.Pattern COMMAND = java.util.regex.Pattern.compile(
        "m -?[0-9]{1,5} -?[0-9]{1,5}|s -?[0-9]{1,4} -?[0-9]{1,4}"
        + "|down|up|tap|double|long|back|home|left|right|above|below|ok"
        + "|text-start|text-end|text (?:[A-Za-z0-9_-]{2,3200}|-)");

    private static boolean validCommands(String body) {
        String[] lines = body.split("\n", -1);
        if (lines.length > 12) return false;
        for (String line : lines) if (!COMMAND.matcher(line).matches()) return false;
        return true;
    }

    private static boolean equal(String expected, String actual) {
        return actual != null && MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8));
    }

    private static String line(BufferedInputStream in, int max, long deadline) throws IOException {
        StringBuilder result = new StringBuilder();
        while (result.length() < max && now() <= deadline) {
            int b = in.read();
            if (b == '\r' && in.read() == '\n') return result.toString();
            if (b < 32 || b > 126) throw new EOFException();
            result.append((char) b);
        }
        throw new IOException("HTTP header limit");
    }

    private static boolean send(BufferedOutputStream out, int status, String text, boolean keep)
            throws IOException {
        return send(out, status, "text/plain", text.getBytes(StandardCharsets.UTF_8), keep);
    }

    private static boolean send(BufferedOutputStream out, int status, String type, byte[] data,
            boolean keep) throws IOException {
        String headers = "HTTP/1.1 " + status + (status == 200 ? " OK" : " Error")
            + "\r\nContent-Type: " + type + "; charset=utf-8\r\nContent-Length: " + data.length
            + "\r\nConnection: " + (keep ? "keep-alive" : "close")
            + "\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff"
            + "\r\nReferrer-Policy: no-referrer\r\nX-Frame-Options: DENY"
            + "\r\nContent-Security-Policy: default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; frame-ancestors 'none'; form-action 'none'\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.US_ASCII));
        out.write(data);
        out.flush();
        return keep;
    }

    private static final class Reply {
        final int status;
        final String body;

        Reply(int status, String body) {
            this.status = status;
            this.body = body;
        }
    }
}
