package com.gaeul.allin;

import com.gaeul.allin.json.JSONArray;
import com.gaeul.allin.json.JSONObject;

import java.io.BufferedWriter;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.SimpleDateFormat;
import java.util.Comparator;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.TimeUnit;

/**
 * Long-term scalability guardrails for heavy users (70k+ delivered patches, multi-month archives,
 * cross-month boundary failure patches, and non-blocking archive heatmap / recent-session reads).
 */
public final class UsageLedgerScalabilityOfflineTest {
    private static int checks;

    private static void check(boolean ok, String why) {
        checks++;
        if (!ok) throw new AssertionError(why);
    }

    private static String monthOf(long ts) {
        return new SimpleDateFormat("yyyyMM", Locale.US).format(new Date(ts));
    }

    private static void crossRotationSettlement(Path root, long now) throws Exception {
        UsageLedger.init(root.toFile());
        long previous = UsageLedger.maxFileBytes;
        try {
            UsageLedger.maxFileBytes = 1L;
            UsageLedger.Row old = new UsageLedger.Row();
            old.t = now - TimeUnit.DAYS.toMillis(3);
            old.status = 200;
            old.prov = "fixture";
            old.model = "m";
            old.terminal = true;
            old.requestId = "before-rotation";
            old.attempt = 1;
            UsageLedger.record(old);
            UsageLedger.Row newer = new UsageLedger.Row();
            newer.t = now;
            newer.status = 200;
            newer.prov = "fixture";
            newer.model = "m";
            newer.terminal = true;
            newer.requestId = "after-rotation";
            newer.attempt = 1;
            UsageLedger.record(newer);
            check(UsageLedger.heatmap().getJSONObject("totals").getLong("failed") == 0, "warm archive has no failures");
            UsageLedger.settleDelivery(old, false, 502, "fixture failure", null, null, null);
            check(UsageLedger.summary(7, "provider").getJSONObject("totals").getLong("failed") == 1, "summary sees cross-file settlement");
            check(UsageLedger.heatmap().getJSONObject("totals").getLong("failed") == 1, "warmed archive sees cross-file settlement");
        } finally {
            UsageLedger.maxFileBytes = previous;
        }
    }

    private static String sessionRow(String id, long t) {
        return new JSONObject().put("t", t).put("requestId", id).put("attempt", 1)
                .put("prov", "fixture").put("model", "m").put("st", 200).put("terminal", true).toString() + "\n";
    }

    private static void recentOrdering(Path root, long now) throws Exception {
        Path dir = Files.createDirectories(root.resolve("usage"));
        Path earlier = dir.resolve("ledger-200001.jsonl");
        Path later = dir.resolve("ledger-200002.jsonl");
        Files.write(earlier, (sessionRow("clock-shifted", now) + sessionRow("earlier-tie", now - 1000)).getBytes(StandardCharsets.UTF_8));
        Files.write(later, sessionRow("later-tie", now - 1000).getBytes(StandardCharsets.UTF_8));
        Files.setLastModifiedTime(earlier, java.nio.file.attribute.FileTime.fromMillis(now - TimeUnit.DAYS.toMillis(4)));
        UsageLedger.init(root.toFile());
        JSONArray recent = UsageLedger.recentRequests(2);
        check("clock-shifted".equals(recent.getJSONObject(0).getString("requestId")), "file date cannot hide newer session");
        check("later-tie".equals(recent.getJSONObject(1).getString("requestId")), "newest file wins timestamp tie");
        check(recent.toString().equals(UsageLedger.recentRequests(2, false, "fixture").toString()), "recent paths agree on row order and detail");
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("allin-ledger-scale-");
        try {
            Path usageDir = root.resolve("usage");
            Files.createDirectories(usageDir);

            long now = System.currentTimeMillis();
            long dayMs = 86_400_000L;
            long oldMonthTs = now - 65L * dayMs;
            long prevMonthTs = now - 32L * dayMs;
            String oldMonthName = "ledger-" + monthOf(oldMonthTs) + ".jsonl";
            String prevMonthName = "ledger-" + monthOf(prevMonthTs) + ".jsonl";
            String curMonthName = "ledger-" + monthOf(now) + ".jsonl";
            if (oldMonthName.equals(prevMonthName)) oldMonthName = "ledger-202501.jsonl";
            if (prevMonthName.equals(curMonthName)) prevMonthName = "ledger-202502.jsonl";

            // 1) Old archive month (40,000 rows + 40,000 benign delivered patches + 4 failure patches)
            File oldFile = usageDir.resolve(oldMonthName).toFile();
            int oldRows = 40_000;
            try (BufferedWriter bw = Files.newBufferedWriter(oldFile.toPath(), StandardCharsets.UTF_8)) {
                for (int i = 0; i < oldRows; i++) {
                    long ts = oldMonthTs - (long) (oldRows - i) * 10L;
                    String reqId = "old-" + i;
                    bw.write("{\"t\":" + ts + ",\"prov\":\"deepseek\",\"model\":\"m\",\"st\":200,\"in\":4,\"out\":6,"
                            + "\"terminal\":true,\"usageSource\":\"known\",\"inputKnown\":true,\"outputKnown\":true,"
                            + "\"requestId\":\"" + reqId + "\",\"attempt\":1}\n");
                    if (i < 4) {
                        bw.write("{\"_patch\":\"delivery\",\"requestId\":\"" + reqId + "\",\"attempt\":1,\"t\":" + ts
                                + ",\"deliveryStatus\":\"failed\",\"st\":502,\"err\":\"old fail\",\"failurePhase\":\"downstream_delivery\"}\n");
                    } else {
                        bw.write("{\"_patch\":\"delivery\",\"requestId\":\"" + reqId + "\",\"attempt\":1,\"t\":" + ts
                                + ",\"deliveryStatus\":\"delivered\"}\n");
                    }
                }
            }
            oldFile.setLastModified(oldMonthTs);

            // 2) Previous month with 1 row whose failure patch lands in current month (midnight month-boundary test)
            File prevFile = usageDir.resolve(prevMonthName).toFile();
            long boundaryTs = now - 2L * dayMs;
            try (BufferedWriter bw = Files.newBufferedWriter(prevFile.toPath(), StandardCharsets.UTF_8)) {
                bw.write("{\"t\":" + boundaryTs + ",\"prov\":\"codex\",\"model\":\"m\",\"st\":200,\"in\":5,\"out\":5,"
                        + "\"terminal\":true,\"usageSource\":\"known\",\"inputKnown\":true,\"outputKnown\":true,"
                        + "\"requestId\":\"cross-month-fail\",\"attempt\":1}\n");
            }
            prevFile.setLastModified(boundaryTs);

            // 3) Current month (30,000 rows + 30,000 patches => 70,000 total patches > MAX_PATCH_CACHE=65536!)
            File curFile = usageDir.resolve(curMonthName).toFile();
            int curRows = 30_000;
            try (BufferedWriter bw = Files.newBufferedWriter(curFile.toPath(), StandardCharsets.UTF_8)) {
                // Cross-month failure patch for the row in prevFile
                bw.write("{\"_patch\":\"delivery\",\"requestId\":\"cross-month-fail\",\"attempt\":1,\"t\":" + boundaryTs
                        + ",\"deliveryStatus\":\"failed\",\"st\":502,\"err\":\"boundary fail\",\"failurePhase\":\"downstream_delivery\"}\n");
                for (int i = 0; i < curRows; i++) {
                    long ts = now - (long) (curRows - i) * 50L;
                    String reqId = "cur-" + i;
                    bw.write("{\"t\":" + ts + ",\"prov\":\"doubao-work\",\"model\":\"m\",\"st\":200,\"in\":6,\"out\":4,"
                            + "\"terminal\":true,\"usageSource\":\"known\",\"inputKnown\":true,\"outputKnown\":true,"
                            + "\"requestId\":\"" + reqId + "\",\"attempt\":1}\n");
                    if (i < 7) {
                        bw.write("{\"_patch\":\"delivery\",\"requestId\":\"" + reqId + "\",\"attempt\":1,\"t\":" + ts
                                + ",\"deliveryStatus\":\"failed\",\"st\":502,\"err\":\"cur fail\",\"failurePhase\":\"downstream_delivery\"}\n");
                    } else {
                        bw.write("{\"_patch\":\"delivery\",\"requestId\":\"" + reqId + "\",\"attempt\":1,\"t\":" + ts
                                + ",\"deliveryStatus\":\"delivered\"}\n");
                    }
                }
            }

            UsageLedger.init(root.toFile());

            // A) summary(7): >70k total patches must NOT overflow; all 8 in-window failures (1 boundary + 7 cur) preserved;
            //    and the newest recent row must still hydrate deliveryStatus="delivered" via targeted lookup!
            long tSum0 = System.nanoTime();
            JSONObject sum7 = UsageLedger.summary(7, "provider");
            long sum7Ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - tSum0);
            JSONObject sumTotals = sum7.getJSONObject("totals");
            JSONObject sumStorage = sum7.getJSONObject("storage");
            check(!sumStorage.optBoolean("patchBucketOverflow", false), "70k benign patches must not overflow summary: " + sumStorage);
            check(sumTotals.getLong("requests") == curRows + 1, "summary(7) requests mismatch: " + sumTotals);
            check(sumTotals.getLong("failed") == 8L, "summary(7) failed (7 cur + 1 boundary) mismatch: " + sumTotals);
            JSONArray sumRecent = sum7.getJSONArray("recent");
            check(sumRecent.length() == 50 && "delivered".equals(sumRecent.getJSONObject(0).optString("deliveryStatus")),
                    "summary(7) recent[0] must hydrate deliveryStatus=delivered: " + sumRecent.optJSONObject(0));

            // B) heatmap(): 70,001 rows + 70,001 patches across 3 files must NOT overflow & must count all 12 failures (4+1+7)
            long tHeat0 = System.nanoTime();
            JSONObject heat1 = UsageLedger.heatmap();
            long heat1Ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - tHeat0);
            JSONObject hTot1 = heat1.getJSONObject("totals");
            check(!heat1.getJSONObject("storage").optBoolean("patchBucketOverflow", false), "70k benign patches must not overflow heatmap");
            check(hTot1.getLong("requests") == oldRows + 1 + curRows, "heatmap requests mismatch: " + hTot1);
            check(hTot1.getLong("tokens") == (long) (oldRows + 1 + curRows) * 10L, "heatmap tokens mismatch: " + hTot1);
            check(hTot1.getLong("failed") == 12L, "heatmap failed (4 old + 1 boundary + 7 cur) mismatch: " + hTot1);

            // C) Record 1 live row to invalidate 10s query cache -> repeat heatmap() must reuse archive fileHeatCache!
            UsageLedger.Row live = new UsageLedger.Row();
            live.t = System.currentTimeMillis();
            live.prov = "doubao-work";
            live.model = "m";
            live.status = 200;
            live.in = 15;
            live.out = 5;
            live.terminal = true;
            live.usageSource = "known";
            live.inputKnown = true;
            live.outputKnown = true;
            live.requestId = "live-after-archive-cache";
            live.attempt = 1;
            UsageLedger.record(live);
            UsageLedger.settleDelivery(live, true, 200, null, null, null, null);

            long tHeat2 = System.nanoTime();
            JSONObject heat2 = UsageLedger.heatmap();
            long heat2Ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - tHeat2);
            JSONObject hTot2 = heat2.getJSONObject("totals");
            check(hTot2.getLong("requests") == oldRows + 1 + curRows + 1, "post-live heatmap requests mismatch: " + hTot2);
            check(hTot2.getLong("tokens") == (long) (oldRows + 1 + curRows) * 10L + 20L, "post-live heatmap tokens mismatch: " + hTot2);
            check(hTot2.getLong("failed") == 12L, "post-live heatmap failed mismatch: " + hTot2);

            // D) recentRequests(50): reverse-chronological fast path skips old archive & hydrates deliveryStatus="delivered"
            long tSess0 = System.nanoTime();
            UsageLedger.QueryRows sess = UsageLedger.recentRequestsWithStatus(50, false, null);
            long sessMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - tSess0);
            check(!sess.patchBucketOverflow, "recentRequests(50) must not overflow patches");
            check(sess.rows.length() == 50, "recentRequests(50) length=" + sess.rows.length());
            check("live-after-archive-cache".equals(sess.rows.getJSONObject(0).optString("requestId"))
                    && "delivered".equals(sess.rows.getJSONObject(0).optString("deliveryStatus")),
                    "recentRequests(50)[0] mismatch: " + sess.rows.optJSONObject(0));

            // E) Performance ceilings (prevents future O(N^2) regressions in CI)
            check(sum7Ms < 4000L && heat1Ms < 5000L && heat2Ms < 3000L && sessMs < 3000L,
                    "70k-row scalability latency regression: sum7Ms=" + sum7Ms + " heat1Ms=" + heat1Ms
                            + " heat2Ms=" + heat2Ms + " sessMs=" + sessMs);

            crossRotationSettlement(root.resolve("rotate-check"), System.currentTimeMillis());
            recentOrdering(root.resolve("recent-check"), System.currentTimeMillis());

            System.out.println("UsageLedgerScalabilityOfflineTest PASS checks=" + checks
                    + " rows=70002 sum7Ms=" + sum7Ms + " heat1Ms=" + heat1Ms
                    + " heat2Ms=" + heat2Ms + " sessMs=" + sessMs);
        } finally {
            java.lang.reflect.Method closeWriter = UsageLedger.class.getDeclaredMethod("closeWriter");
            closeWriter.setAccessible(true);
            closeWriter.invoke(null);
            try (java.util.stream.Stream<Path> walk = Files.walk(root)) {
                walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                    try { Files.deleteIfExists(p); } catch (Exception ignored) {}
                });
            }
        }
    }
}
