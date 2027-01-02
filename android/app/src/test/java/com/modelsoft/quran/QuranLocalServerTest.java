package com.modelsoft.quran;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class QuranLocalServerTest {
    private QuranLocalServer server;
    private File assetsRoot;
    private final AtomicReference<String> storedState = new AtomicReference<>("");

    @Before
    public void setUp() throws Exception {
        // Use the real workspace-quran assets directly for faithful integration tests.
        assetsRoot = new File(System.getProperty("user.dir"), "../../workspace-quran");
        if (!new File(assetsRoot, "server/data/reader.json").isFile()) {
            assetsRoot = new File("/home/marwan/المستندات/workspace-plugin/workspace-quran");
        }
        final File root = assetsRoot;
        QuranLocalServer.AssetSource source = new QuranLocalServer.AssetSource() {
            private File resolve(String assetPath) {
                if ("data/reader.json".equals(assetPath)) {
                    return new File(root, "server/data/reader.json");
                }
                if ("web/index.html".equals(assetPath)) {
                    return new File(root, "../quran-android/web/public/index.html");
                }
                if (assetPath.startsWith("assets/audio/islam-sobhi/")) {
                    return new File(root, "../quran-android/audio-opus-clean/" + assetPath.substring("assets/audio/islam-sobhi/".length()));
                }
                if (assetPath.startsWith("assets/pages/")) {
                    return new File(root, "../quran-android/pages-compact/" + assetPath.substring("assets/pages/".length()));
                }
                if (assetPath.startsWith("assets/fonts/")) {
                    return new File(root, "../quran-android/web/fonts/" + assetPath.substring("assets/fonts/".length()));
                }
                return new File(root, assetPath);
            }

            @Override
            public boolean exists(String assetPath) {
                return resolve(assetPath).isFile();
            }

            @Override
            public long length(String assetPath) {
                File f = resolve(assetPath);
                return f.isFile() ? f.length() : -1;
            }

            @Override
            public InputStream open(String assetPath) throws IOException {
                return new FileInputStream(resolve(assetPath));
            }

            @Override
            public InputStream openRange(String assetPath, long start, long length) throws IOException {
                FileInputStream fis = new FileInputStream(resolve(assetPath));
                long skipped = 0;
                while (skipped < start) {
                    long n = fis.skip(start - skipped);
                    if (n <= 0) break;
                    skipped += n;
                }
                return fis;
            }
        };

        QuranLocalServer.StateStore store = new QuranLocalServer.StateStore() {
            @Override
            public String read() {
                return storedState.get();
            }

            @Override
            public void write(String json) {
                storedState.set(json);
            }
        };

        server = new QuranLocalServer(source, store);
        server.start();
    }

    @After
    public void tearDown() {
        if (server != null) server.stop();
    }

    private HttpURLConnection open(String path, String method) throws IOException {
        URL url = new URL("http://127.0.0.1:" + server.getPort() + path);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(5000);
        return conn;
    }

    private String readBody(HttpURLConnection conn) throws IOException {
        InputStream in = conn.getResponseCode() >= 400 ? conn.getErrorStream() : conn.getInputStream();
        if (in == null) return "";
        try (InputStream stream = in; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int r;
            while ((r = stream.read(buf)) != -1) out.write(buf, 0, r);
            return out.toString(StandardCharsets.UTF_8.name());
        }
    }

    private byte[] readBytes(HttpURLConnection conn) throws IOException {
        try (InputStream stream = conn.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int r;
            while ((r = stream.read(buf)) != -1) out.write(buf, 0, r);
            return out.toByteArray();
        }
    }

    @Test
    public void servesIndexAndValidPagesOnly() throws Exception {
        HttpURLConnection idx = open("/api/v1/index", "GET");
        assertEquals(200, idx.getResponseCode());
        String idxBody = readBody(idx);
        assertTrue(idxBody.contains("\"suras\""));
        assertTrue(idxBody.contains("\"number\":114"));
        assertTrue(idxBody.contains("\"number\":604"));

        HttpURLConnection p1 = open("/api/v1/pages/1", "GET");
        assertEquals(200, p1.getResponseCode());
        assertTrue(readBody(p1).contains("\"sura\":1"));

        HttpURLConnection p604 = open("/api/v1/pages/604", "GET");
        assertEquals(200, p604.getResponseCode());
        assertTrue(readBody(p604).contains("\"sura\":114"));

        for (String bad : new String[]{"/api/v1/pages/0", "/api/v1/pages/605", "/api/v1/pages/001", "/api/v1/pages/../reader.json"}) {
            HttpURLConnection c = open(bad, "GET");
            assertEquals("Expected 404 for " + bad, 404, c.getResponseCode());
        }
    }

    @Test
    public void searchFindsAyatAlKursiAndRejectsShortQuery() throws Exception {
        String q = URLEncoder.encode("الله لا اله الا هو الحي القيوم", "UTF-8");
        HttpURLConnection ok = open("/api/v1/search?q=" + q, "GET");
        assertEquals(200, ok.getResponseCode());
        String body = readBody(ok);
        assertTrue("Expected Ayat al-Kursi in search response", body.contains("\"sura\":2") && body.contains("\"aya\":255") && body.contains("\"page\":42"));

        String shortQ = URLEncoder.encode("ا", "UTF-8");
        HttpURLConnection bad = open("/api/v1/search?q=" + shortQ, "GET");
        assertEquals(400, bad.getResponseCode());
    }

    @Test
    public void persistsStateAndValidatesMutations() throws Exception {
        HttpURLConnection get0 = open("/api/v1/me", "GET");
        assertEquals(200, get0.getResponseCode());
        assertEquals("{\"page\":1,\"bookmarks\":[]}", readBody(get0).trim());

        // Missing X-Requested-With -> 403
        HttpURLConnection noHeader = open("/api/v1/me", "POST");
        noHeader.setDoOutput(true);
        try (OutputStream os = noHeader.getOutputStream()) {
            os.write("{\"kind\":\"progress\",\"page\":42}".getBytes(StandardCharsets.UTF_8));
        }
        assertEquals(403, noHeader.getResponseCode());

        // Valid progress update
        HttpURLConnection postProg = open("/api/v1/me", "POST");
        postProg.setRequestProperty("X-Requested-With", "XMLHttpRequest");
        postProg.setRequestProperty("Content-Type", "application/json");
        postProg.setDoOutput(true);
        try (OutputStream os = postProg.getOutputStream()) {
            os.write("{\"kind\":\"progress\",\"page\":42}".getBytes(StandardCharsets.UTF_8));
        }
        assertEquals(200, postProg.getResponseCode());
        assertTrue(readBody(postProg).contains("\"page\":42"));

        // Valid bookmark toggle on
        HttpURLConnection postBm = open("/api/v1/me", "POST");
        postBm.setRequestProperty("X-Requested-With", "XMLHttpRequest");
        postBm.setRequestProperty("Content-Type", "application/json");
        postBm.setDoOutput(true);
        try (OutputStream os = postBm.getOutputStream()) {
            os.write("{\"kind\":\"bookmark\",\"page\":42}".getBytes(StandardCharsets.UTF_8));
        }
        assertEquals(200, postBm.getResponseCode());
        assertTrue(readBody(postBm).contains("[42]"));

        // Invalid page 605 -> 400
        HttpURLConnection badPage = open("/api/v1/me", "POST");
        badPage.setRequestProperty("X-Requested-With", "XMLHttpRequest");
        badPage.setDoOutput(true);
        try (OutputStream os = badPage.getOutputStream()) {
            os.write("{\"kind\":\"progress\",\"page\":605}".getBytes(StandardCharsets.UTF_8));
        }
        assertEquals(400, badPage.getResponseCode());

        // Verify persistence
        HttpURLConnection get1 = open("/api/v1/me", "GET");
        assertEquals(200, get1.getResponseCode());
        String saved = readBody(get1);
        assertTrue(saved.contains("\"page\":42") && saved.contains("[42]"));
        assertFalse(storedState.get().isEmpty());
    }

    @Test
    public void servesAudioWithByteRangeAndBlocksTraversal() throws Exception {
        File ogg = new File(assetsRoot, "../quran-android/audio-opus-clean/002.ogg");
        byte[] first100 = Arrays.copyOf(Files.readAllBytes(ogg.toPath()), 100);

        HttpURLConnection partial = open("/assets/audio/islam-sobhi/002.ogg", "GET");
        partial.setRequestProperty("Range", "bytes=0-99");
        assertEquals(206, partial.getResponseCode());
        assertEquals("audio/ogg", partial.getContentType());
        assertEquals("bytes", partial.getHeaderField("Accept-Ranges"));
        assertEquals("bytes 0-99/" + ogg.length(), partial.getHeaderField("Content-Range"));
        assertArrayEquals(first100, readBytes(partial));

        for (String bad : new String[]{
                "/assets/decorations/mushaf-frame.webp",
                "/assets/audio/islam-sobhi/000.ogg",
                "/assets/audio/islam-sobhi/115.ogg",
                "/assets/audio/islam-sobhi/1.ogg",
                "/assets/audio/islam-sobhi/002.mp3",
                "/assets/audio/islam-sobhi/../data/reader.json",
                "/assets/pages/000.webp",
                "/assets/pages/605.webp",
                "/assets/fonts/../data/reader.json",
                "/assets/fonts/unknown.ttf",
                "/assets/fonts/unknown.otf"
        }) {
            HttpURLConnection c = open(bad, "GET");
            assertEquals("Expected 404 for " + bad, 404, c.getResponseCode());
        }

        HttpURLConnection font = open("/assets/fonts/IBMPlexSansArabic-Regular.ttf", "GET");
        assertEquals(200, font.getResponseCode());
        assertEquals("font/ttf", font.getContentType());
        assertTrue(readBytes(font).length > 100000);
    }

    @Test
    public void servesThmanyahSansOtfFontsAndRejectsUnknownOtf() throws Exception {
        for (String name : new String[]{
                "thmanyahsans-Regular.otf",
                "thmanyahsans-Medium.otf",
                "thmanyahsans-Bold.otf"
        }) {
            HttpURLConnection font = open("/assets/fonts/" + name, "GET");
            assertEquals("Expected 200 for " + name, 200, font.getResponseCode());
            assertEquals("Expected font/otf for " + name, "font/otf", font.getContentType());
            assertTrue("Expected non-trivial size for " + name, readBytes(font).length > 20000);
        }

        HttpURLConnection unknown = open("/assets/fonts/unknown.otf", "GET");
        assertEquals(404, unknown.getResponseCode());
    }

    private String search(String query) throws Exception {
        String encoded = URLEncoder.encode(query, "UTF-8");
        HttpURLConnection conn = open("/api/v1/search?q=" + encoded, "GET");
        assertEquals("Expected 200 for search: " + query, 200, conn.getResponseCode());
        return readBody(conn);
    }

    private int extractTotal(String body) {
        Matcher m = Pattern.compile("\"total\"\\s*:\\s*([0-9]+)").matcher(body);
        assertTrue("Missing total field in: " + body, m.find());
        return Integer.parseInt(m.group(1));
    }

    private List<String> extractRefs(String body) {
        List<String> refs = new ArrayList<>();
        Matcher m = Pattern.compile("\\{\"sura\"\\s*:\\s*([0-9]+)\\s*,\\s*\"aya\"\\s*:\\s*([0-9]+)").matcher(body);
        while (m.find()) {
            refs.add(m.group(1) + ":" + m.group(2));
        }
        return refs;
    }

    private void assertNoDuplicates(String query, List<String> refs) {
        Set<String> seen = new HashSet<>();
        for (String ref : refs) {
            assertTrue("Duplicate verse " + ref + " for query: " + query, seen.add(ref));
        }
    }

    @Test
    public void searchMatchesImlaeiAgainstUthmaniOrthography() throws Exception {
        String[][] cases = new String[][]{
                {"الصلاة", "2:3"},
                {"الزكاة", "2:43"},
                {"الحياة", "2:85"},
                {"القرآن", "2:185"},
                {"القران", "2:185"},
                {"إبراهيم", "2:124"},
                {"ابراهيم", "2:124"},
                {"إسماعيل", "2:125"},
                {"سليمان", "2:102"},
                {"إسرائيل", "2:40"},
                {"القيامة", "2:85"},
                {"السماوات", "2:255"},
                {"السموات", "2:255"},
                {"العالمين", "1:2"},
                {"يا أيها", "2:21"},
                {"ياأيها", "2:21"},
                {"الرحمن", "1:1"},
                {"الرحمان", "1:1"},
                {"إنا أعطيناك الكوثر", "108:1"},
                {"آيات", "2:99"}
        };
        for (String[] tc : cases) {
            String query = tc[0];
            String expectedRef = tc[1];
            String body = search(query);
            int total = extractTotal(body);
            List<String> refs = extractRefs(body);
            assertTrue("Expected total > 0 for query: " + query + ", got body=" + body, total > 0);
            assertFalse("Expected non-empty results for query: " + query, refs.isEmpty());
            assertTrue("Expected " + expectedRef + " in results for query: " + query + ", got " + refs, refs.contains(expectedRef));
            assertNoDuplicates(query, refs);
        }
    }

    @Test
    public void searchTreatsTaMarbutaAndHaEquivalently() throws Exception {
        String[][] pairs = new String[][]{
                {"الجنه", "الجنة"},
                {"التوبه", "التوبة"},
                {"المغفره", "المغفرة"}
        };
        for (String[] pair : pairs) {
            String bodyHa = search(pair[0]);
            String bodyTa = search(pair[1]);
            int totalHa = extractTotal(bodyHa);
            int totalTa = extractTotal(bodyTa);
            assertTrue("Expected total > 0 for " + pair[0], totalHa > 0);
            assertEquals("Expected same total for " + pair[0] + " and " + pair[1], totalTa, totalHa);
            assertEquals("Expected same first page of results for " + pair[0] + " and " + pair[1], extractRefs(bodyTa), extractRefs(bodyHa));
        }
    }

    @Test
    public void searchResolvesAyatAlKursiAlias() throws Exception {
        for (String q : new String[]{"آية الكرسي", "ايه الكرسي"}) {
            String body = search(q);
            List<String> refs = extractRefs(body);
            assertFalse("Expected non-empty results for alias: " + q, refs.isEmpty());
            assertEquals("Expected 2:255 first for alias: " + q, "2:255", refs.get(0));
            assertNoDuplicates(q, refs);
        }
    }

    @Test
    public void searchResolvesSuraAyaReferences() throws Exception {
        for (String q : new String[]{"2:255", "٢:٢٥٥", "البقرة 255", "سورة البقرة ٢٥٥"}) {
            String body = search(q);
            List<String> refs = extractRefs(body);
            assertFalse("Expected non-empty results for ref: " + q, refs.isEmpty());
            assertEquals("Expected 2:255 first for ref: " + q, "2:255", refs.get(0));
            assertNoDuplicates(q, refs);
        }
    }

    @Test
    public void searchMatchesSuraNamesWithoutDuplicates() throws Exception {
        String[][] cases = new String[][]{
                {"الفاتحة", "1:1"},
                {"سورة البقرة", "2:1"},
                {"الإخلاص", "112:1"},
                {"الاخلاص", "112:1"}
        };
        for (String[] tc : cases) {
            String query = tc[0];
            String firstExpected = tc[1];
            String body = search(query);
            int total = extractTotal(body);
            List<String> refs = extractRefs(body);
            assertTrue("Expected total > 0 for sura: " + query, total > 0);
            assertFalse("Expected non-empty results for sura: " + query, refs.isEmpty());
            assertTrue("Expected results capped at 80 for sura: " + query, refs.size() <= 80);
            assertEquals("Expected " + firstExpected + " first for sura: " + query, firstExpected, refs.get(0));
            assertNoDuplicates(query, refs);
        }
    }
}
