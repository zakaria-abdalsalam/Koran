package com.modelsoft.quran;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lightweight loopback-only HTTP/1.1 server that streams Quran pages, search API,
 * user state, and uncompressed MP3 assets (with full HTTP Range 206 support) directly
 * from inside the APK.
 */
public final class QuranLocalServer {
    public interface AssetSource {
        boolean exists(String assetPath);
        long length(String assetPath);
        InputStream open(String assetPath) throws IOException;
        InputStream openRange(String assetPath, long start, long length) throws IOException;
    }

    public interface StateStore {
        String read();
        void write(String json);
    }

    private static final class VerseEntry {
        final int sura;
        final int aya;
        final int page;
        final String rawJson;
        final String normalizedBase;
        final String normalizedImlaei;

        VerseEntry(int sura, int aya, int page, String rawJson, String normalizedBase, String normalizedImlaei) {
            this.sura = sura;
            this.aya = aya;
            this.page = page;
            this.rawJson = rawJson;
            this.normalizedBase = normalizedBase;
            this.normalizedImlaei = normalizedImlaei;
        }
    }

    private static final class SuraEntry {
        final int number;
        final String name;
        final String normalizedBase;
        final String normalizedImlaei;

        SuraEntry(int number, String name, String normalizedBase, String normalizedImlaei) {
            this.number = number;
            this.name = name;
            this.normalizedBase = normalizedBase;
            this.normalizedImlaei = normalizedImlaei;
        }
    }

    private static final int MAX_SEARCH_RESULTS = 80;
    private static final String SURA_PREFIX_NORMALIZED = "سوره ";

    private static final Pattern PAGE_NUM_PATTERN = Pattern.compile("^([1-9][0-9]{0,2})$");
    private static final Pattern AUDIO_NAME_PATTERN = Pattern.compile("^([0-9]{3})\\.ogg$");
    private static final Pattern IMAGE_NAME_PATTERN = Pattern.compile("^([0-9]{3})\\.webp$");
    private static final java.util.Set<String> ALLOWED_UI_FONTS = java.util.Set.of(
            "IBMPlexSansArabic-Regular.ttf",
            "IBMPlexSansArabic-Medium.ttf",
            "IBMPlexSansArabic-SemiBold.ttf",
            "IBMPlexSansArabic-Bold.ttf",
            "thmanyahsans-Regular.otf",
            "thmanyahsans-Medium.otf",
            "thmanyahsans-Bold.otf"
    );
    private static final Pattern RANGE_PATTERN = Pattern.compile("^bytes=([0-9]*)-([0-9]*)$");
    private static final Pattern JSON_KIND_PATTERN = Pattern.compile("\"kind\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern JSON_PAGE_PATTERN = Pattern.compile("\"page\"\\s*:\\s*([0-9]+)");
    private static final Pattern JSON_BM_PATTERN = Pattern.compile("\"bookmarks\"\\s*:\\s*\\[([^\\]]*)\\]");

    private final AssetSource assets;
    private final StateStore stateStore;
    private final Object stateLock = new Object();

    private byte[] indexJsonBytes;
    private final byte[][] pageJsonBytes = new byte[605][];
    private final List<VerseEntry> allVerses = new ArrayList<>(6236);
    private final List<SuraEntry> allSuras = new ArrayList<>(114);
    private final Map<Integer, Integer> verseIndexByRef = new HashMap<>(8192);
    private boolean dataLoaded;

    private ServerSocket serverSocket;
    private ExecutorService executor;
    private volatile boolean running;
    private int port;

    public QuranLocalServer(AssetSource assets, StateStore stateStore) {
        this.assets = assets;
        this.stateStore = stateStore;
    }

    public synchronized void start() throws IOException {
        if (running) return;
        if (!dataLoaded) {
            loadReaderData();
            dataLoaded = true;
        }
        serverSocket = new ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"));
        port = serverSocket.getLocalPort();
        running = true;
        executor = Executors.newCachedThreadPool();
        Thread acceptThread = new Thread(this::acceptLoop, "quran-local-server");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    public synchronized void stop() {
        running = false;
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
            serverSocket = null;
        }
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
    }

    public int getPort() {
        return port;
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket socket = serverSocket.accept();
                socket.setSoTimeout(30000);
                ExecutorService exec = this.executor;
                if (exec != null && !exec.isShutdown()) {
                    exec.execute(() -> handleClient(socket));
                } else {
                    socket.close();
                }
            } catch (IOException ignored) {
                if (!running) break;
            }
        }
    }

    private void handleClient(Socket socket) {
        try (Socket s = socket;
             InputStream in = new BufferedInputStream(s.getInputStream(), 8192);
             OutputStream out = new BufferedOutputStream(s.getOutputStream(), 32768)) {

            String requestLine = readLineAscii(in);
            if (requestLine == null || requestLine.isEmpty()) return;
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) {
                sendJsonError(out, 400, "Bad Request", "طلب غير صالح");
                return;
            }
            String method = parts[0].toUpperCase(Locale.ROOT);
            String target = parts[1];

            Map<String, String> headers = new HashMap<>();
            String line;
            while ((line = readLineAscii(in)) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0) {
                    headers.put(line.substring(0, colon).trim().toLowerCase(Locale.ROOT), line.substring(colon + 1).trim());
                }
            }

            String rawPath = target;
            String rawQuery = "";
            int qIdx = target.indexOf('?');
            if (qIdx >= 0) {
                rawPath = target.substring(0, qIdx);
                rawQuery = target.substring(qIdx + 1);
            }

            // Reject path traversal attempts early before any dispatch.
            if (rawPath.contains("..") || rawPath.contains("%2e") || rawPath.contains("%2E") || rawPath.contains("\\")) {
                sendJsonError(out, 404, "Not Found", "المسار غير موجود");
                return;
            }

            boolean isStatePost = "POST".equals(method) && "/api/v1/me".equals(rawPath);
            if (!"GET".equals(method) && !"HEAD".equals(method) && !isStatePost) {
                sendJsonError(out, 405, "Method Not Allowed", "طريقة طلب غير مدعومة");
                return;
            }
            boolean headOnly = "HEAD".equals(method);

            if ("/".equals(rawPath) || "/index.html".equals(rawPath)) {
                serveAsset(out, "web/index.html", "text/html; charset=utf-8", "no-store", headers, headOnly);
            } else if ("/app.js".equals(rawPath)) {
                serveAsset(out, "web/app.js", "application/javascript; charset=utf-8", "no-store", headers, headOnly);
            } else if ("/api/v1/index".equals(rawPath)) {
                sendBytes(out, 200, "OK", "application/json; charset=utf-8", "private, max-age=86400", indexJsonBytes, headOnly);
            } else if (rawPath.startsWith("/api/v1/pages/")) {
                String numStr = rawPath.substring("/api/v1/pages/".length());
                Matcher m = PAGE_NUM_PATTERN.matcher(numStr);
                if (!m.matches()) {
                    sendJsonError(out, 404, "Not Found", "الصفحة غير موجودة");
                    return;
                }
                int page = Integer.parseInt(numStr);
                if (page < 1 || page > 604 || pageJsonBytes[page] == null) {
                    sendJsonError(out, 404, "Not Found", "الصفحة غير موجودة");
                    return;
                }
                sendBytes(out, 200, "OK", "application/json; charset=utf-8", "private, max-age=86400", pageJsonBytes[page], headOnly);
            } else if ("/api/v1/search".equals(rawPath)) {
                handleSearch(out, rawQuery, headOnly);
            } else if ("/api/v1/me".equals(rawPath)) {
                handleState(out, in, method, headers, headOnly);
            } else if ("/assets/AmiriQuran-Regular.ttf".equals(rawPath)) {
                serveAsset(out, "assets/AmiriQuran-Regular.ttf", "font/ttf", "private, max-age=31536000, immutable", headers, headOnly);
            } else if (rawPath.startsWith("/assets/fonts/")) {
                String name = rawPath.substring("/assets/fonts/".length());
                if (!ALLOWED_UI_FONTS.contains(name)) {
                    sendJsonError(out, 404, "Not Found", "الخط غير موجود");
                    return;
                }
                String contentType = name.endsWith(".otf") ? "font/otf" : "font/ttf";
                serveAsset(out, "assets/fonts/" + name, contentType, "private, max-age=31536000, immutable", headers, headOnly);
            } else if (rawPath.startsWith("/assets/pages/")) {
                String name = rawPath.substring("/assets/pages/".length());
                Matcher m = IMAGE_NAME_PATTERN.matcher(name);
                if (!m.matches()) {
                    sendJsonError(out, 404, "Not Found", "الصورة غير موجودة");
                    return;
                }
                int n = Integer.parseInt(m.group(1));
                if (n < 1 || n > 604) {
                    sendJsonError(out, 404, "Not Found", "الصورة غير موجودة");
                    return;
                }
                serveAsset(out, "assets/pages/" + name, "image/webp", "private, max-age=31536000, immutable", headers, headOnly);
            } else if (rawPath.startsWith("/assets/audio/islam-sobhi/")) {
                String name = rawPath.substring("/assets/audio/islam-sobhi/".length());
                Matcher m = AUDIO_NAME_PATTERN.matcher(name);
                if (!m.matches()) {
                    sendJsonError(out, 404, "Not Found", "التلاوة غير موجودة");
                    return;
                }
                int sura = Integer.parseInt(m.group(1));
                if (sura < 1 || sura > 114) {
                    sendJsonError(out, 404, "Not Found", "التلاوة غير موجودة");
                    return;
                }
                serveAsset(out, "assets/audio/islam-sobhi/" + name, "audio/ogg", "private, max-age=31536000, immutable", headers, headOnly);
            } else {
                sendJsonError(out, 404, "Not Found", "المسار غير موجود");
            }
        } catch (IOException ignored) {
            // Client closed connection while scrubbing audio — normal behavior.
        }
    }

    private void handleSearch(OutputStream out, String rawQuery, boolean headOnly) throws IOException {
        String raw = getQueryParam(rawQuery, "q").trim();
        String asciiRaw = toAsciiDigits(raw);
        String qBase = normalizeArabicBase(asciiRaw);
        String qImlaei = normalizeArabicImlaei(asciiRaw);
        int qLen = Math.max(
                qBase.codePointCount(0, qBase.length()),
                qImlaei.codePointCount(0, qImlaei.length())
        );
        int rawLen = raw.codePointCount(0, raw.length());
        if (qLen < 2 || rawLen > 120) {
            sendJsonError(out, 400, "Bad Request", "اكتب حرفين على الأقل وبحد أقصى ١٢٠ حرفًا");
            return;
        }

        StringBuilder sb = new StringBuilder(1024);
        sb.append("{\"results\":[");
        int total = 0;
        int added = 0;
        boolean[] seen = new boolean[allVerses.size()];

        // 1. Famous aliases (e.g., آية الكرسي / ايه الكرسي -> 2:255).
        if ("ايه الكرسي".equals(qImlaei) || "ايه الكرسي".equals(qBase)) {
            Integer idx = lookupVerseIndex(2, 255);
            if (idx != null && !seen[idx]) {
                seen[idx] = true;
                total++;
                if (added < MAX_SEARCH_RESULTS) {
                    if (added > 0) sb.append(',');
                    sb.append(allVerses.get(idx).rawJson);
                    added++;
                }
            }
        }

        // 2. Direct sura:aya reference (e.g., 2:255 or ٢:٢٥٥).
        boolean matchedSpecificRef = false;
        int[] ref = parseSuraAyaRef(asciiRaw);
        if (ref == null) {
            // 3. Sura name + aya reference (e.g., البقرة 255 or سورة البقرة ٢٥٥).
            ref = parseSuraNameAyaRef(asciiRaw);
        }
        if (ref != null) {
            Integer idx = lookupVerseIndex(ref[0], ref[1]);
            if (idx != null && !seen[idx]) {
                seen[idx] = true;
                total++;
                if (added < MAX_SEARCH_RESULTS) {
                    if (added > 0) sb.append(',');
                    sb.append(allVerses.get(idx).rawJson);
                    added++;
                }
                matchedSpecificRef = true;
            }
        }

        // 4. Exact sura name match (ignoring optional prefix "سورة ").
        if (!matchedSpecificRef) {
            SuraEntry matchedSura = findSuraByName(stripSuraPrefix(qBase), stripSuraPrefix(qImlaei));
            if (matchedSura != null) {
                for (int i = 0; i < allVerses.size(); i++) {
                    VerseEntry entry = allVerses.get(i);
                    if (entry.sura == matchedSura.number && !seen[i]) {
                        seen[i] = true;
                        total++;
                        if (added < MAX_SEARCH_RESULTS) {
                            if (added > 0) sb.append(',');
                            sb.append(entry.rawJson);
                            added++;
                        }
                    }
                }
            }
        }

        // 5. Dual-index text matching (Base + Imlaei) with deduplication.
        boolean sameQuery = qBase.equals(qImlaei);
        boolean hasBase = !qBase.isEmpty();
        boolean hasImlaei = !qImlaei.isEmpty();
        for (int i = 0; i < allVerses.size(); i++) {
            if (seen[i]) continue;
            VerseEntry entry = allVerses.get(i);
            boolean matches = (hasBase && entry.normalizedBase.contains(qBase))
                    || (hasImlaei && entry.normalizedImlaei.contains(qImlaei));
            if (!matches && !sameQuery) {
                matches = (hasImlaei && entry.normalizedBase.contains(qImlaei))
                        || (hasBase && entry.normalizedImlaei.contains(qBase));
            }
            if (matches) {
                seen[i] = true;
                total++;
                if (added < MAX_SEARCH_RESULTS) {
                    if (added > 0) sb.append(',');
                    sb.append(entry.rawJson);
                    added++;
                }
            }
        }

        sb.append("],\"total\":").append(total).append('}');
        sendBytes(out, 200, "OK", "application/json; charset=utf-8", "no-store", sb.toString().getBytes(StandardCharsets.UTF_8), headOnly);
    }

    private Integer lookupVerseIndex(int sura, int aya) {
        if (sura < 1 || sura > 114 || aya < 1 || aya >= 1024) return null;
        return verseIndexByRef.get((sura << 10) | aya);
    }

    private int[] parseSuraAyaRef(String asciiRaw) {
        int colon = asciiRaw.indexOf(':');
        if (colon <= 0 || colon >= asciiRaw.length() - 1) return null;
        if (asciiRaw.indexOf(':', colon + 1) >= 0) return null;
        String left = asciiRaw.substring(0, colon).trim();
        String right = asciiRaw.substring(colon + 1).trim();
        int sura = parseSmallPositiveInt(left);
        int aya = parseSmallPositiveInt(right);
        if (sura < 1 || sura > 114 || aya < 1) return null;
        return new int[]{sura, aya};
    }

    private int[] parseSuraNameAyaRef(String asciiRaw) {
        int lastSpace = asciiRaw.lastIndexOf(' ');
        if (lastSpace <= 0 || lastSpace >= asciiRaw.length() - 1) return null;
        String right = asciiRaw.substring(lastSpace + 1).trim();
        int aya = parseSmallPositiveInt(right);
        if (aya < 1) return null;
        String namePart = asciiRaw.substring(0, lastSpace).trim();
        if (namePart.isEmpty()) return null;
        String nBase = stripSuraPrefix(normalizeArabicBase(namePart));
        String nImlaei = stripSuraPrefix(normalizeArabicImlaei(namePart));
        SuraEntry sura = findSuraByName(nBase, nImlaei);
        if (sura == null) return null;
        return new int[]{sura.number, aya};
    }

    private static int parseSmallPositiveInt(String s) {
        if (s.isEmpty() || s.length() > 3) return -1;
        int val = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') return -1;
            val = val * 10 + (c - '0');
        }
        return val > 0 ? val : -1;
    }

    private SuraEntry findSuraByName(String qBase, String qImlaei) {
        if (qBase.isEmpty() && qImlaei.isEmpty()) return null;
        String altBase = "الرحمان".equals(qBase) ? "الرحمن" : qBase;
        String altImlaei = "الرحمان".equals(qImlaei) ? "الرحمن" : qImlaei;
        for (SuraEntry s : allSuras) {
            if ((!altBase.isEmpty() && (s.normalizedBase.equals(altBase) || s.normalizedImlaei.equals(altBase)))
                    || (!altImlaei.isEmpty() && (s.normalizedBase.equals(altImlaei) || s.normalizedImlaei.equals(altImlaei)))) {
                return s;
            }
        }
        return null;
    }

    private static String stripSuraPrefix(String normalized) {
        if (normalized.startsWith(SURA_PREFIX_NORMALIZED)) {
            return normalized.substring(SURA_PREFIX_NORMALIZED.length()).trim();
        }
        return normalized;
    }

    static String toAsciiDigits(String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder sb = null;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            char mapped = c;
            if (c >= '\u0660' && c <= '\u0669') {
                mapped = (char) ('0' + (c - '\u0660'));
            } else if (c >= '\u06F0' && c <= '\u06F9') {
                mapped = (char) ('0' + (c - '\u06F0'));
            }
            if (mapped != c) {
                if (sb == null) {
                    sb = new StringBuilder(s.length());
                    sb.append(s, 0, i);
                }
                sb.append(mapped);
            } else if (sb != null) {
                sb.append(c);
            }
        }
        return sb != null ? sb.toString() : s;
    }

    private void handleState(OutputStream out, InputStream in, String method, Map<String, String> headers, boolean headOnly) throws IOException {
        synchronized (stateLock) {
            int page = 1;
            Set<Integer> bookmarks = new LinkedHashSet<>();
            String saved = stateStore.read();
            if (saved != null && !saved.isEmpty()) {
                Matcher pm = JSON_PAGE_PATTERN.matcher(saved);
                if (pm.find()) {
                    int parsed = Integer.parseInt(pm.group(1));
                    if (parsed >= 1 && parsed <= 604) page = parsed;
                }
                Matcher bm = JSON_BM_PATTERN.matcher(saved);
                if (bm.find()) {
                    String inner = bm.group(1).trim();
                    if (!inner.isEmpty()) {
                        for (String tok : inner.split(",")) {
                            try {
                                int b = Integer.parseInt(tok.trim());
                                if (b >= 1 && b <= 604) bookmarks.add(b);
                            } catch (NumberFormatException ignored) {
                            }
                        }
                    }
                }
            }

            if (!"POST".equals(method)) {
                sendBytes(out, 200, "OK", "application/json; charset=utf-8", "no-store", serializeState(page, bookmarks), headOnly);
                return;
            }

            if (!"XMLHttpRequest".equals(headers.get("x-requested-with"))) {
                sendJsonError(out, 403, "Forbidden", "طلب غير صالح");
                return;
            }

            int contentLen = 0;
            String cl = headers.get("content-length");
            if (cl != null) {
                try {
                    contentLen = Integer.parseInt(cl);
                } catch (NumberFormatException e) {
                    sendJsonError(out, 400, "Bad Request", "طلب غير صالح");
                    return;
                }
            }
            if (contentLen <= 0 || contentLen > 1024) {
                sendJsonError(out, 400, "Bad Request", "طلب غير صالح");
                return;
            }
            byte[] bodyBytes = new byte[contentLen];
            int readTotal = 0;
            while (readTotal < contentLen) {
                int r = in.read(bodyBytes, readTotal, contentLen - readTotal);
                if (r < 0) break;
                readTotal += r;
            }
            String body = new String(bodyBytes, 0, readTotal, StandardCharsets.UTF_8);

            Matcher km = JSON_KIND_PATTERN.matcher(body);
            Matcher pm = JSON_PAGE_PATTERN.matcher(body);
            if (!km.find() || !pm.find()) {
                sendJsonError(out, 400, "Bad Request", "طلب غير صالح");
                return;
            }
            String kind = km.group(1);
            int targetPage = Integer.parseInt(pm.group(1));
            if (targetPage < 1 || targetPage > 604) {
                sendJsonError(out, 400, "Bad Request", "رقم الصفحة غير صحيح");
                return;
            }

            if ("progress".equals(kind)) {
                page = targetPage;
            } else if ("bookmark".equals(kind)) {
                if (bookmarks.contains(targetPage)) {
                    bookmarks.remove(targetPage);
                } else {
                    if (bookmarks.size() >= 200) {
                        sendJsonError(out, 400, "Bad Request", "الحد الأقصى ٢٠٠ علامة");
                        return;
                    }
                    bookmarks.add(targetPage);
                }
            } else {
                sendJsonError(out, 400, "Bad Request", "عملية غير معروفة");
                return;
            }

            byte[] updated = serializeState(page, bookmarks);
            stateStore.write(new String(updated, StandardCharsets.UTF_8));
            sendBytes(out, 200, "OK", "application/json; charset=utf-8", "no-store", updated, headOnly);
        }
    }

    private byte[] serializeState(int page, Set<Integer> bookmarks) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"page\":").append(page).append(",\"bookmarks\":[");
        int i = 0;
        for (int b : bookmarks) {
            if (i++ > 0) sb.append(',');
            sb.append(b);
        }
        sb.append("]}");
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private void serveAsset(
            OutputStream out,
            String assetPath,
            String contentType,
            String cacheControl,
            Map<String, String> headers,
            boolean headOnly
    ) throws IOException {
        if (!assets.exists(assetPath)) {
            sendJsonError(out, 404, "Not Found", "الملف غير موجود");
            return;
        }
        long total = assets.length(assetPath);
        if (total < 0) {
            sendJsonError(out, 500, "Internal Server Error", "تعذر قراءة الملف");
            return;
        }

        String rangeHeader = headers.get("range");
        if (rangeHeader != null && !rangeHeader.isEmpty()) {
            Matcher m = RANGE_PATTERN.matcher(rangeHeader.trim());
            if (!m.matches()) {
                sendRangeNotSatisfiable(out, total);
                return;
            }
            String sStr = m.group(1);
            String eStr = m.group(2);
            long start;
            long end;
            if (sStr.isEmpty() && !eStr.isEmpty()) {
                long suffix = Long.parseLong(eStr);
                start = Math.max(0, total - suffix);
                end = total - 1;
            } else {
                start = sStr.isEmpty() ? 0 : Long.parseLong(sStr);
                end = eStr.isEmpty() ? total - 1 : Math.min(Long.parseLong(eStr), total - 1);
            }
            if (start < 0 || start >= total || start > end) {
                sendRangeNotSatisfiable(out, total);
                return;
            }
            long len = end - start + 1;
            String hdr = "HTTP/1.1 206 Partial Content\r\n"
                    + "Content-Type: " + contentType + "\r\n"
                    + "Content-Length: " + len + "\r\n"
                    + "Content-Range: bytes " + start + "-" + end + "/" + total + "\r\n"
                    + "Accept-Ranges: bytes\r\n"
                    + "Cache-Control: " + cacheControl + "\r\n"
                    + "X-Content-Type-Options: nosniff\r\n"
                    + "Connection: close\r\n\r\n";
            out.write(hdr.getBytes(StandardCharsets.US_ASCII));
            if (!headOnly) {
                try (InputStream stream = assets.openRange(assetPath, start, len)) {
                    copyExact(stream, out, len);
                }
            }
            out.flush();
            return;
        }

        String hdr = "HTTP/1.1 200 OK\r\n"
                + "Content-Type: " + contentType + "\r\n"
                + "Content-Length: " + total + "\r\n"
                + "Accept-Ranges: bytes\r\n"
                + "Cache-Control: " + cacheControl + "\r\n"
                + "X-Content-Type-Options: nosniff\r\n"
                + "Connection: close\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.US_ASCII));
        if (!headOnly) {
            try (InputStream stream = assets.open(assetPath)) {
                copyExact(stream, out, total);
            }
        }
        out.flush();
    }

    private void copyExact(InputStream in, OutputStream out, long remaining) throws IOException {
        byte[] buf = new byte[32768];
        while (remaining > 0) {
            int toRead = (int) Math.min(buf.length, remaining);
            int r = in.read(buf, 0, toRead);
            if (r < 0) break;
            out.write(buf, 0, r);
            remaining -= r;
        }
    }

    private void sendRangeNotSatisfiable(OutputStream out, long total) throws IOException {
        String hdr = "HTTP/1.1 416 Range Not Satisfiable\r\n"
                + "Content-Range: bytes */" + total + "\r\n"
                + "Content-Length: 0\r\n"
                + "Connection: close\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    private void sendJsonError(OutputStream out, int code, String reason, String message) throws IOException {
        byte[] body = ("{\"error\":\"" + escapeJson(message) + "\"}").getBytes(StandardCharsets.UTF_8);
        sendBytes(out, code, reason, "application/json; charset=utf-8", "no-store", body, false);
    }

    private void sendBytes(
            OutputStream out,
            int code,
            String reason,
            String contentType,
            String cacheControl,
            byte[] body,
            boolean headOnly
    ) throws IOException {
        String hdr = "HTTP/1.1 " + code + " " + reason + "\r\n"
                + "Content-Type: " + contentType + "\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Cache-Control: " + cacheControl + "\r\n"
                + "X-Content-Type-Options: nosniff\r\n"
                + "Connection: close\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.US_ASCII));
        if (!headOnly) out.write(body);
        out.flush();
    }

    private String readLineAscii(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(128);
        int b;
        boolean sawAny = false;
        while ((b = in.read()) != -1) {
            sawAny = true;
            if (b == '\n') break;
            if (b != '\r') buf.write(b);
            if (buf.size() > 8192) throw new IOException("Header line too long");
        }
        return sawAny ? buf.toString(StandardCharsets.US_ASCII.name()) : null;
    }

    private String getQueryParam(String query, String key) {
        if (query == null || query.isEmpty()) return "";
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            String k = eq >= 0 ? pair.substring(0, eq) : pair;
            if (key.equals(k)) {
                String v = eq >= 0 ? pair.substring(eq + 1) : "";
                try {
                    return URLDecoder.decode(v, StandardCharsets.UTF_8.name());
                } catch (Exception e) {
                    return "";
                }
            }
        }
        return "";
    }

    private static String escapeJson(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    static String normalizeArabic(String s) {
        return normalizeArabicImlaei(s);
    }

    static String normalizeArabicBase(String s) {
        return normalizeArabicInternal(s, false);
    }

    static String normalizeArabicImlaei(String s) {
        return normalizeArabicInternal(s, true);
    }

    private static String normalizeArabicInternal(String s, boolean imlaei) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(s.length());
        boolean prevSpace = true;
        int prevOrigBaseCp = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);

            if (cp == '\u0640') {
                continue;
            }
            if (cp == '\u06E7') {
                // Small high yeh (e.g., إِبْرَٰهِـۧمَ) -> ي in both forms.
                sb.append('\u064A');
                prevSpace = false;
                prevOrigBaseCp = '\u064A';
                continue;
            }
            if (cp == '\u0670') {
                // Dagger alif: dropped in Base; context-aware in Imlaei.
                if (imlaei) {
                    int nextCp = nextBaseCodePoint(s, i, false);
                    if (prevOrigBaseCp == '\u0648' && nextCp == '\u0629') {
                        // ٱلصَّلَوٰة -> الصلاه, ٱلزَّكَوٰة -> الزكاه, ٱلْحَيَوٰة -> الحياه
                        if (sb.length() > 0 && sb.charAt(sb.length() - 1) == '\u0648') {
                            sb.setCharAt(sb.length() - 1, '\u0627');
                        }
                        prevOrigBaseCp = '\u0627';
                    } else if (prevOrigBaseCp != '\u0649') {
                        // Do not add ا after original alif maqsura ى (e.g., عَلَىٰ, مُوسَىٰ, إِلَىٰ, حَتَّىٰ).
                        sb.append('\u0627');
                        prevSpace = false;
                        prevOrigBaseCp = '\u0627';
                    }
                }
                continue;
            }
            if (Character.getType(cp) == Character.NON_SPACING_MARK) {
                continue;
            }

            if (cp == '\u0621') {
                // Drop ء when followed by ا/أ/إ/آ/ٱ/ٰ (skipping marks and tatweel).
                int nextCp = nextBaseCodePoint(s, i, true);
                if (isAlifOrDagger(nextCp)) {
                    continue;
                }
            }

            int origCp = cp;
            switch (cp) {
                case '\u0623': // أ
                case '\u0625': // إ
                case '\u0622': // آ
                case '\u0671': // ٱ
                    cp = '\u0627'; // ا
                    break;
                case '\u0649': // ى
                    cp = '\u064A'; // ي
                    break;
                case '\u0629': // ة
                    cp = '\u0647'; // ه
                    break;
                case '\u0624': // ؤ
                case '\u0626': // ئ
                    if (imlaei) cp = '\u0621'; // ء
                    break;
                default:
                    break;
            }
            if (Character.isLetterOrDigit(cp)) {
                sb.appendCodePoint(Character.toLowerCase(cp));
                prevSpace = false;
                prevOrigBaseCp = origCp;
            } else if (Character.isWhitespace(cp)) {
                if (!prevSpace) {
                    sb.append(' ');
                    prevSpace = true;
                }
                prevOrigBaseCp = ' ';
            } else {
                prevOrigBaseCp = 0;
            }
        }
        int len = sb.length();
        while (len > 0 && sb.charAt(len - 1) == ' ') len--;
        String out = sb.substring(0, len);
        if (imlaei && !out.isEmpty()) {
            out = out.replace("ياايها", "يا ايها");
            out = out.replace("هاءلاء", "هءلاء");
            out = out.replace("هاولاء", "هءلاء");
            out = out.replace("هولاء", "هءلاء");
            out = out.replace("سموات", "سماوات");
            out = replaceStandaloneWord(out, "شء", "شيء");
        }
        return out;
    }

    private static int nextBaseCodePoint(String s, int fromIndex, boolean includeDagger) {
        int i = fromIndex;
        while (i < s.length()) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == '\u0640') continue;
            if (cp == '\u06E7') return cp;
            if (cp == '\u0670') {
                if (includeDagger) return cp;
                continue;
            }
            if (Character.getType(cp) == Character.NON_SPACING_MARK) continue;
            return cp;
        }
        return 0;
    }

    private static boolean isAlifOrDagger(int cp) {
        return cp == '\u0627' || cp == '\u0623' || cp == '\u0625'
                || cp == '\u0622' || cp == '\u0671' || cp == '\u0670';
    }

    private static String replaceStandaloneWord(String text, String target, String replacement) {
        int idx = text.indexOf(target);
        if (idx < 0) return text;
        int tLen = target.length();
        StringBuilder sb = new StringBuilder(text.length() + 4);
        int pos = 0;
        while (idx >= 0) {
            boolean leftOk = (idx == 0 || text.charAt(idx - 1) == ' ');
            int end = idx + tLen;
            boolean rightOk = (end == text.length() || text.charAt(end) == ' ');
            sb.append(text, pos, idx);
            sb.append(leftOk && rightOk ? replacement : target);
            pos = end;
            idx = text.indexOf(target, pos);
        }
        sb.append(text, pos, text.length());
        return sb.toString();
    }

    private void loadReaderData() throws IOException {
        String raw;
        try (InputStream stream = assets.open("data/reader.json");
             ByteArrayOutputStream out = new ByteArrayOutputStream(2 * 1024 * 1024)) {
            byte[] buf = new byte[32768];
            int r;
            while ((r = stream.read(buf)) != -1) out.write(buf, 0, r);
            raw = out.toString(StandardCharsets.UTF_8.name());
        }

        allVerses.clear();
        allSuras.clear();
        verseIndexByRef.clear();

        // Extract top-level "index":{...} slice verbatim.
        int indexKey = raw.indexOf("\"index\"");
        if (indexKey < 0) throw new IOException("reader.json missing index");
        int indexStart = raw.indexOf('{', indexKey);
        int indexEnd = findMatchingBrace(raw, indexStart, '{', '}');
        String indexJson = raw.substring(indexStart, indexEnd + 1);
        indexJsonBytes = indexJson.getBytes(StandardCharsets.UTF_8);

        // Extract sura index entries from indexJsonBytes for exact sura-name and ref lookups.
        int surasKey = indexJson.indexOf("\"suras\"");
        if (surasKey >= 0) {
            int sArrStart = indexJson.indexOf('[', surasKey);
            if (sArrStart >= 0) {
                int sArrEnd = findMatchingBrace(indexJson, sArrStart, '[', ']');
                int sPos = sArrStart + 1;
                while (sPos < sArrEnd) {
                    int objStart = indexJson.indexOf('{', sPos);
                    if (objStart < 0 || objStart >= sArrEnd) break;
                    int objEnd = findMatchingBrace(indexJson, objStart, '{', '}');
                    String obj = indexJson.substring(objStart, objEnd + 1);
                    int number = extractIntField(obj, "\"number\"");
                    String name = extractStringField(obj, "\"name\"");
                    if (number >= 1 && number <= 114 && name != null && !name.isEmpty()) {
                        allSuras.add(new SuraEntry(
                                number,
                                name,
                                normalizeArabicBase(name),
                                normalizeArabicImlaei(name)
                        ));
                    }
                    sPos = objEnd + 1;
                }
            }
        }

        // Extract top-level "verses":[...] array and group by page while indexing normalized text.
        int versesKey = raw.indexOf("\"verses\"", indexEnd);
        if (versesKey < 0) throw new IOException("reader.json missing verses");
        int arrStart = raw.indexOf('[', versesKey);
        int arrEnd = findMatchingBrace(raw, arrStart, '[', ']');

        @SuppressWarnings("unchecked")
        List<String>[] byPage = new List[605];
        for (int p = 1; p <= 604; p++) byPage[p] = new ArrayList<>();

        int pos = arrStart + 1;
        while (pos < arrEnd) {
            int objStart = raw.indexOf('{', pos);
            if (objStart < 0 || objStart >= arrEnd) break;
            int objEnd = findMatchingBrace(raw, objStart, '{', '}');
            String obj = raw.substring(objStart, objEnd + 1);
            int sura = extractIntField(obj, "\"sura\"");
            int aya = extractIntField(obj, "\"aya\"");
            int page = extractIntField(obj, "\"page\"");
            String text = extractStringField(obj, "\"text\"");
            if (page >= 1 && page <= 604 && text != null) {
                byPage[page].add(obj);
                int idx = allVerses.size();
                allVerses.add(new VerseEntry(
                        sura,
                        aya,
                        page,
                        obj,
                        normalizeArabicBase(text),
                        normalizeArabicImlaei(text)
                ));
                if (sura >= 1 && sura <= 114 && aya >= 1 && aya < 1024) {
                    verseIndexByRef.put((sura << 10) | aya, idx);
                }
            }
            pos = objEnd + 1;
        }

        for (int p = 1; p <= 604; p++) {
            StringBuilder sb = new StringBuilder(1024);
            sb.append("{\"number\":").append(p).append(",\"verses\":[");
            List<String> list = byPage[p];
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append(list.get(i));
            }
            sb.append("]}");
            pageJsonBytes[p] = sb.toString().getBytes(StandardCharsets.UTF_8);
        }
    }

    private static int findMatchingBrace(String s, int openPos, char open, char close) throws IOException {
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = openPos; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == open) {
                depth++;
            } else if (c == close) {
                depth--;
                if (depth == 0) return i;
            }
        }
        throw new IOException("Unbalanced JSON near position " + openPos);
    }

    private static int extractIntField(String obj, String quotedKey) {
        int idx = obj.indexOf(quotedKey);
        if (idx < 0) return -1;
        int colon = obj.indexOf(':', idx + quotedKey.length());
        if (colon < 0) return -1;
        int i = colon + 1;
        while (i < obj.length() && Character.isWhitespace(obj.charAt(i))) i++;
        int start = i;
        while (i < obj.length() && Character.isDigit(obj.charAt(i))) i++;
        return i > start ? Integer.parseInt(obj.substring(start, i)) : -1;
    }

    private static String extractStringField(String obj, String quotedKey) {
        int idx = obj.indexOf(quotedKey);
        if (idx < 0) return null;
        int colon = obj.indexOf(':', idx + quotedKey.length());
        if (colon < 0) return null;
        int openQuote = obj.indexOf('"', colon + 1);
        if (openQuote < 0) return null;
        StringBuilder sb = new StringBuilder();
        for (int i = openQuote + 1; i < obj.length(); i++) {
            char c = obj.charAt(i);
            if (c == '\\' && i + 1 < obj.length()) {
                char next = obj.charAt(++i);
                switch (next) {
                    case '"': sb.append('"'); break;
                    case '\\': sb.append('\\'); break;
                    case '/': sb.append('/'); break;
                    case 'n': sb.append('\n'); break;
                    case 'r': sb.append('\r'); break;
                    case 't': sb.append('\t'); break;
                    case 'u':
                        if (i + 4 < obj.length()) {
                            String hex = obj.substring(i + 1, i + 5);
                            sb.append((char) Integer.parseInt(hex, 16));
                            i += 4;
                        }
                        break;
                    default: sb.append(next); break;
                }
            } else if (c == '"') {
                return sb.toString();
            } else {
                sb.append(c);
            }
        }
        return null;
    }
}
