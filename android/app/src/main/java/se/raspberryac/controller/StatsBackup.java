package se.raspberryac.controller;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Private, append-only source pages. Atomic filenames are the durable cursor. */
final class StatsBackup {
    private final File root;
    private final String instance;
    private File directory;
    private String dataset = "";
    private long cursor;

    StatsBackup(File files, String instance) throws Exception {
        this.instance = instance;
        root = new File(files, "stats/" + digest(instance));
        if (!root.isDirectory() && !root.mkdirs()) throw new IOException("Cannot create backup folder");
        File active = new File(root, "active.json");
        if (active.isFile()) {
            JSONObject value = new JSONObject(read(active));
            select(value.getString("dataset_id"));
        }
    }

    synchronized void select(String id) throws Exception {
        if (id == null || id.isEmpty() || id.length() > 200) throw new IOException("Missing source dataset identity");
        if (id.equals(dataset)) return;
        directory = new File(root, digest(id));
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("Cannot create dataset folder");
        dataset = id; cursor = 0;
        for (File page : pages()) {
            String name = page.getName();
            long end = Long.parseLong(name.substring(5, 25));
            cursor = Math.max(cursor, end);
        }
        atomic(new File(root, "active.json"), new JSONObject().put("dataset_id", dataset).toString());
    }

    synchronized long cursor() { return cursor; }
    synchronized String dataset() { return dataset; }
    synchronized JSONObject summary() {
        try { return directory == null ? new JSONObject() : new JSONObject(read(new File(directory, "summary.json"))); }
        catch (Exception ignored) { return new JSONObject(); }
    }

    private JSONObject metadata;

    synchronized JSONObject refresh(JSONObject value) throws Exception {
        select(value.getString("dataset_id"));
        if (value.optInt("phone_model") != 1) {
            metadata = null;
            remember(value);
            return value;
        }
        metadata = value;
        JSONObject previous = summary();
        previous.put("config",value.getJSONObject("config"));
        previous.put("phone_model",1).put("dataset_id",dataset);
        return previous;
    }

    // Snapshot immutable files, then release the lock for potentially long
    // reductions. Save only if this result still describes the current dataset.
    interface Reducer {
        JSONObject calculate(File[] pages, JSONObject metadata) throws Exception;
    }

    JSONObject reduced(Reducer reducer) throws Exception {
        final JSONObject meta;
        final File[] inputs;
        final long end;
        synchronized(this) {
            if (metadata == null) return null;
            meta = metadata; end = cursor;
            JSONObject saved = summary();
            if (saved.optLong("last_source_id",-1)==end && saved.has("simple")
                    && meta.getJSONObject("config").toString().equals(saved.optString("config")))
                return saved;
            inputs = pages();
        }
        JSONObject value = reducer.calculate(inputs,meta);
        synchronized(this) {
            if (cursor!=end || metadata!=meta || !dataset.equals(value.getString("dataset_id"))) return null;
            remember(value);
        }
        return value;
    }

    synchronized void remember(JSONObject value) throws Exception {
        select(value.getString("dataset_id"));
        atomic(new File(directory, "summary.json"), value.toString());
    }

    synchronized void append(JSONObject page) throws Exception {
        String incoming = page.getString("dataset_id");
        if (!incoming.equals(dataset)) throw new IOException("Source dataset changed; refresh stats");
        JSONArray rows = page.getJSONArray("rows");
        long previous = cursor;
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            long id = row.getLong("id");
            if (id <= previous || !row.has("kind") || !row.has("data")) throw new IOException("Invalid source sequence");
            text.append(row.toString()).append('\n'); previous = id;
        }
        long next = page.getLong("next_after_id");
        if (next != previous || (page.optBoolean("has_more") && next <= cursor))
            throw new IOException("Invalid source cursor");
        if (rows.length() == 0) return;
        File target = new File(directory, String.format(Locale.ROOT, "page-%020d.jsonl", next));
        atomic(target, text.toString());
        cursor = next;
    }

    synchronized JSONObject status(boolean complete, String message) {
        JSONObject result = new JSONObject();
        try { result.put("last_id", cursor).put("complete", complete).put("message", message).put("dataset_id", dataset); }
        catch (Exception ignored) { }
        return result;
    }

    void export(OutputStream output) throws Exception {
        final JSONObject value;
        final String exportedDataset;
        final long exportedCursor;
        final File[] exportedPages;
        synchronized (this) {
            if (directory == null) throw new IOException("No backed-up stats yet");
            value = summary(); exportedDataset = dataset; exportedCursor = cursor; exportedPages = pages();
        }
        // Pages are immutable after atomic commit. Slow document providers must
        // never hold the backup lock used by foreground status or source append.
        try (ZipOutputStream zip = new ZipOutputStream(output)) {
            long expected = value.optLong("last_source_id", 0);
            JSONObject manifest = new JSONObject().put("schema_version", 1).put("instance_id", instance)
                .put("dataset_id", exportedDataset).put("last_source_id", exportedCursor)
                .put("summary_last_source_id", expected).put("complete_through_summary_source_id", exportedCursor >= expected)
                .put("source_through_at", value.opt("source_through_at"))
                .put("summary_provisional_live", value.optBoolean("provisional_live"))
                .put("exported_at", System.currentTimeMillis() / 1000.0)
                .put("description", "Model estimates and original controller source rows. Summary may include a provisional current quarter. Contains no pairing credentials.");
            entry(zip, "manifest.json", manifest.toString(2).getBytes(StandardCharsets.UTF_8));
            entry(zip, "summary.json", value.toString(2).getBytes(StandardCharsets.UTF_8));
            zip.putNextEntry(new ZipEntry("source.jsonl"));
            for (File file : exportedPages) {
                try (InputStream input = new FileInputStream(file)) {
                    byte[] buffer = new byte[8192]; int count;
                    while ((count = input.read(buffer)) != -1) zip.write(buffer, 0, count);
                }
            }
            zip.closeEntry();
        }
    }

    private File[] pages() {
        File[] files = directory.listFiles((dir, name) -> name.matches("page-[0-9]{20}\\.jsonl"));
        if (files == null) return new File[0];
        Arrays.sort(files, (a, b) -> a.getName().compareTo(b.getName()));
        return files;
    }
    private static String digest(String value) throws Exception {
        byte[] bytes = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        StringBuilder result = new StringBuilder();
        for (byte b : bytes) result.append(String.format(Locale.ROOT, "%02x", b & 255));
        return result.toString();
    }
    private static String read(File file) throws IOException {
        try (InputStream input = new FileInputStream(file); ByteArrayOutputStream result = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192]; int count;
            while ((count = input.read(buffer)) != -1) result.write(buffer, 0, count);
            return new String(result.toByteArray(), StandardCharsets.UTF_8);
        }
    }
    private static void atomic(File file, String text) throws IOException {
        File temporary = new File(file.getParentFile(), file.getName() + ".tmp");
        try (FileOutputStream output = new FileOutputStream(temporary)) {
            output.write(text.getBytes(StandardCharsets.UTF_8)); output.getFD().sync();
        }
        java.nio.file.Files.move(temporary.toPath(), file.toPath(),
            java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
    }
    private static void entry(ZipOutputStream zip, String name, byte[] bytes) throws IOException {
        zip.putNextEntry(new ZipEntry(name)); zip.write(bytes); zip.closeEntry();
    }
}
