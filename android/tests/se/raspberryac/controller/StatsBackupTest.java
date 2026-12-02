package se.raspberryac.controller;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.zip.*;
import org.json.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Runs on Android's real JSON and filesystem implementation using app_process. */
public final class StatsBackupTest {
    private static int checks;
    private static void check(boolean value, String label) {
        if (!value) throw new AssertionError(label); checks++;
    }
    private static JSONObject row(long id) throws Exception {
        return new JSONObject().put("id", id).put("kind", "runtime").put("at", id)
            .put("data", new JSONObject().put("duration", 900));
    }
    private static JSONObject page(String dataset, long after, long... ids) throws Exception {
        JSONArray rows = new JSONArray(); for (long id : ids) rows.put(row(id));
        return new JSONObject().put("dataset_id", dataset).put("rows", rows).put("next_after_id", after).put("has_more", false);
    }
    private static File findSourcePage(File directory) {
        File[] children = directory.listFiles(); if (children == null) return null;
        for (File file : children) {
            if (file.getName().endsWith(".jsonl")) return file;
            if (file.isDirectory()) { File match = findSourcePage(file); if (match != null) return match; }
        }
        return null;
    }
    public static void main(String[] args) throws Exception {
        File files = new File(args[0]); files.mkdirs();
        StatsBackup backup = new StatsBackup(files, "pi-a"); check(backup.cursor() == 0, "fresh backup cursor");
        backup.remember(new JSONObject().put("dataset_id", "data-a").put("last_source_id", 3));
        backup.append(page("data-a", 2, 1, 2)); check(backup.cursor() == 2, "durable page advances cursor");
        StatsBackup restarted = new StatsBackup(files, "pi-a");
        check(restarted.cursor() == 2 && restarted.summary().optString("dataset_id").equals("data-a"), "restart recovers source and summary");
        try { restarted.append(page("data-a", 2, 2)); throw new AssertionError("duplicate accepted"); }
        catch (IOException expected) { check(restarted.cursor() == 2, "duplicate replay rejected without mutation"); }
        try { restarted.append(page("data-a", 4, 3)); throw new AssertionError("invalid cursor accepted"); }
        catch (IOException expected) { check(restarted.cursor() == 2, "mismatched cursor rejected without mutation"); }
        try { restarted.append(page("other-data", 3, 3)); throw new AssertionError("wrong dataset accepted"); }
        catch (IOException expected) { check(restarted.cursor() == 2, "wrong dataset rejected"); }
        restarted.append(page("data-a", 3, 3)); check(restarted.cursor() == 3, "valid retry resumes");
        check(new StatsBackup(files, "pi-b").cursor() == 0, "Pi backups isolated");
        restarted.select("data-b"); check(restarted.cursor() == 0, "replacement dataset starts separate source");
        restarted.select("data-a"); check(restarted.cursor() == 3, "old dataset retained");
        File sourcePage = findSourcePage(files);
        try (FileOutputStream partial = new FileOutputStream(new File(sourcePage.getParentFile(), "page-00000000000000000099.jsonl.tmp"))) {
            partial.write("interrupted partial page".getBytes(StandardCharsets.UTF_8));
        }
        check(new StatsBackup(files, "pi-a").cursor() == 3, "interrupted temporary page never advances restart cursor");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(); restarted.export(bytes);
        String source = "", manifest = "";
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            ZipEntry entry; while ((entry = zip.getNextEntry()) != null) {
                ByteArrayOutputStream value = new ByteArrayOutputStream(); byte[] buffer = new byte[1024]; int count;
                while ((count = zip.read(buffer)) != -1) value.write(buffer, 0, count);
                if (entry.getName().equals("source.jsonl")) source = new String(value.toByteArray(), StandardCharsets.UTF_8);
                if (entry.getName().equals("manifest.json")) manifest = new String(value.toByteArray(), StandardCharsets.UTF_8);
            }
        }
        String[] lines = source.trim().split("\\n");
        check(lines.length == 3 && new JSONObject(lines[0]).getLong("id") == 1 && new JSONObject(lines[2]).getLong("id") == 3, "ZIP contains each original source row once");
        check(new JSONObject(manifest).getBoolean("complete_through_summary_source_id"), "ZIP coverage watermark");
        check(!source.contains("token") && !manifest.contains("token"), "export contains no credentials");
        CountDownLatch writing = new CountDownLatch(1), release = new CountDownLatch(1), status = new CountDownLatch(1);
        Thread export = new Thread(() -> {
            try {
                restarted.export(new OutputStream() {
                    @Override public void write(int value) throws IOException {
                        writing.countDown(); try { release.await(3, TimeUnit.SECONDS); }
                        catch (InterruptedException error) { throw new IOException(error); }
                    }
                });
            } catch (Exception error) { throw new RuntimeException(error); }
        });
        export.start(); check(writing.await(2, TimeUnit.SECONDS), "slow provider export started");
        new Thread(() -> { restarted.status(true, "check"); status.countDown(); }).start();
        boolean responsive = status.await(300, TimeUnit.MILLISECONDS); release.countDown(); export.join(3000);
        check(responsive, "slow ZIP provider does not block foreground backup status");
        System.out.println("StatsBackup: " + checks + " Android-runtime checks passed");
    }
}
