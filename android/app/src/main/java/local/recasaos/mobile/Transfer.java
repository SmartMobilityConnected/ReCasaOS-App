package local.recasaos.mobile;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/** Shared copy/move semantics for Android storage volumes and the ReCasaOS API.
 * Paths are absolute within one volume. A normal copy never replaces an existing item.
 * Move is copy, verify both sides, then remove only the individually checked sources. */
final class Transfer {
    /** Only these fixed, localized messages may appear in the UI. */
    static final class Failure extends IOException {
        Failure(String feedback) { super(feedback); }
    }

    record Item(String path, boolean folder, long bytes, String modified) {
        String name() { return base(path); }
    }

    interface Volume {
        String id();
        List<Item> children(String path) throws IOException;
        default List<Item> completeDirectory(String path) throws IOException { return children(path); }
        default long folderSize(String path, AtomicBoolean stop) throws IOException {
            return Transfer.folderSize(path, stop, this::completeDirectory);
        }
        InputStream read(String path) throws IOException;
        void folder(String path) throws IOException;
        void put(String path, InputStream from, long length) throws IOException;
        void remove(Item value) throws IOException;
        default void cancel() {}
        default void checkStream(String path, long length, String hash, AtomicBoolean stop) throws IOException {}
        default String digest(String path, long size, AtomicBoolean stop) throws IOException {
            MessageDigest hash = sha();
            long count = 0;
            try (InputStream input = read(path)) {
                byte[] block = new byte[128 * 1024];
                for (int n; (n = input.read(block)) >= 0;) {
                    check(stop);
                    count += n;
                    hash.update(block, 0, n);
                }
            }
            if (size >= 0 && size != count) throw new Transfer.Failure("Die Dateigröße stimmt nicht überein.");
            return hex(hash.digest());
        }
    }

    interface Progress { void report(String phase, int files, long bytes, long total); }

    record Result(int files, int folders, long bytes, int renamed) {}
    private record Step(Item source, String target) {}
    private record Receipt(Step step, long size, String hash) {}

    private final Volume from, to;
    private final Progress progress;
    private final AtomicBoolean stopped = new AtomicBoolean();
    private final ArrayList<Step> work = new ArrayList<>();
    private final ArrayList<Receipt> copies = new ArrayList<>();
    private long planned, copied;
    private int files, folders, renamed;
    private boolean unknown;

    Transfer(Volume from, Volume to, Progress progress) {
        this.from = from;
        this.to = to;
        this.progress = progress;
    }

    static String base(String path) { return path.substring(path.lastIndexOf('/') + 1); }
    static String parent(String path) {
        int slash = path.lastIndexOf('/');
        return slash <= 0 ? "/" : path.substring(0, slash);
    }

    static String child(String folder, String name) throws IOException {
        if (name == null || !Endpoint.filePart(name)) throw new Transfer.Failure("Ungültiger Dateiname.");
        return ("/".equals(folder) ? "" : folder) + "/" + name;
    }

    static String path(String path) throws IOException {
        if ("/".equals(path)) return path;
        if (path == null || !path.startsWith("/")) throw new Transfer.Failure("Ungültiger Pfad.");
        for (String part : path.substring(1).split("/", -1))
            if (!Endpoint.filePart(part)) throw new Transfer.Failure("Ungültiger Pfad.");
        return path;
    }

    static MessageDigest sha() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    static String hex(byte[] bytes) {
        char[] chars = "0123456789abcdef".toCharArray();
        StringBuilder text = new StringBuilder(2 * bytes.length);
        for (byte b : bytes) text.append(chars[(b >> 4) & 15]).append(chars[b & 15]);
        return text.toString();
    }

    private volatile boolean paused;
    boolean paused() { return paused; }
    synchronized void pause(boolean value) {
        paused = value;
        notifyAll();
    }
    private synchronized void checkpoint() throws InterruptedIOException {
        while(paused && !stopped.get()) {
            try { wait(); }
            catch(InterruptedException e){Thread.currentThread().interrupt();throw new InterruptedIOException();}
        }
        check(stopped);
    }

    void cancel() {
        stopped.set(true);
        pause(false);
        from.cancel();
        if (from != to) to.cancel();
    }

    static void check(AtomicBoolean stop) throws InterruptedIOException {
        if (stop.get() || Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
    }

    boolean stopped() { return stopped.get(); }

    private void update(String title) throws InterruptedIOException {
        checkpoint();
        progress.report(title, files, copied, unknown ? -1 : planned);
    }

    private static String freeName(Item source, Set<String> used) {
        String name = source.name();
        int dot = source.folder() ? -1 : name.lastIndexOf('.');
        String start = dot > 0 ? name.substring(0, dot) : name;
        String suffix = dot > 0 ? name.substring(dot) : "";
        String candidate = name;
        for (int i = 2; !used.add(candidate.toLowerCase(Locale.ROOT)); i++)
            candidate = start + " (" + i + ")" + suffix;
        return candidate;
    }

    static Map<String,Item> index(List<Item> list) throws IOException {
        Map<String,Item> map = new HashMap<>();
        for (Item value : list)
            if (map.put(value.path(), value) != null) throw new Transfer.Failure("Ein Name ist doppelt vorhanden.");
        return map;
    }

    interface DirectoryReader { List<Item> list(String path) throws IOException; }

    // Sum logical file lengths, including hidden files. Never read payloads
    // or return a partial total when metadata is missing.
    static long folderSize(String root, AtomicBoolean stop, DirectoryReader reader) throws IOException {
        ArrayDeque<String> folders = new ArrayDeque<>();
        folders.push(path(root));
        long bytes = 0;
        while (!folders.isEmpty()) {
            check(stop);
            String folder = folders.pop();
            for (Item item : reader.list(folder)) {
                check(stop);
                if (!child(folder, item.name()).equals(item.path())) throw new IOException();
                if (item.folder()) folders.push(item.path());
                else {
                    if (item.bytes() < 0 || item.bytes() > Long.MAX_VALUE - bytes) throw new IOException();
                    bytes += item.bytes();
                }
            }
        }
        return bytes;
    }

    private void plan(List<String> selection, String target, boolean move) throws IOException {
        update("Auswahl prüfen");
        path(target);
        Set<String> used = new HashSet<>();
        for (Item value : to.children(target)) used.add(value.name().toLowerCase(Locale.ROOT));
        ArrayDeque<Step> todo = new ArrayDeque<>();
        Set<String> visited = new HashSet<>();
        Map<String,Map<String,Item>> roots = new HashMap<>();
        if (selection.isEmpty()) throw new Transfer.Failure("Keine Auswahl.");
        for (String selected : selection) {
            path(selected);
            if ("/".equals(selected)) throw new Transfer.Failure("Wähle Dateien oder Ordner im Speicher aus.");
            if (from.id().equals(to.id())) {
                String dest = target.toLowerCase(Locale.ROOT), old = selected.toLowerCase(Locale.ROOT);
                if (dest.equals(old) || dest.startsWith(old + "/"))
                    throw new Transfer.Failure("Ein Ordner kann nicht in sich selbst kopiert werden.");
                if (move && dest.equals(parent(old))) throw new Transfer.Failure("Quelle und Ziel sind gleich.");
            }
            String folder = parent(selected);
            if (!roots.containsKey(folder)) roots.put(folder, index(from.children(folder)));
            Item item = roots.get(folder).get(selected);
            if (item == null) throw new Transfer.Failure("Die Auswahl ist nicht mehr verfügbar.");
            String name = freeName(item, used);
            if (!name.equals(item.name())) renamed++;
            todo.add(new Step(item, child(target, name)));
        }
        while (!todo.isEmpty()) {
            check(stopped);
            Step step = todo.removeFirst();
            Item item = step.source();
            if (!visited.add(item.path())) throw new Transfer.Failure("Die Auswahl enthält einen Eintrag mehrfach.");
            work.add(step);
            if (item.folder()) {
                Set<String> siblingNames = new HashSet<>();
                for (Item next : from.completeDirectory(item.path())) {
                    if (!child(item.path(), next.name()).equals(next.path())) throw new IOException();
                    String name = freeName(next, siblingNames);
                    if (!name.equals(next.name())) renamed++;
                    todo.add(new Step(next, child(step.target(), name)));
                }
            } else if (item.bytes() < 0) unknown = true;
            else planned += item.bytes();
        }
    }

    private final class Counting extends FilterInputStream {
        private final Item source;
        private final MessageDigest hash;
        private String expected;
        long count;
        Counting(Item source, MessageDigest hash) throws IOException {
            super(new DigestInputStream(from.read(source.path()),hash));
            this.source = source;
            this.hash = hash;
        }

        private void end() throws IOException {
            if (expected != null) return;
            if (source.bytes() >= 0 && source.bytes() != count)
                throw new Failure("Die Quelldatei hat sich geändert.");
            // Validate a NAS download before the local disk gives the temporary
            // file its visible name. A failed stream never becomes a final file.
            expected = hex(hash.digest());
            from.checkStream(source.path(),count,expected,stopped);
            check(stopped);
        }
        @Override public int read(byte[] b, int off, int len) throws IOException {
            check(stopped);
            int n = in.read(b, off, len);
            if (n > 0) advance(n);
            if (n == -1) end();
            return n;
        }
        @Override public int read() throws IOException {
            check(stopped);
            int value = in.read();
            if (value >= 0) advance(1);
            else end();
            return value;
        }
        void advance(int n) throws IOException {
            count += n;
            copied += n;
            update("Kopieren");
        }
    }

    static void stream(InputStream from, OutputStream to) throws IOException {
        byte[] block = new byte[128 * 1024];
        for (int n; (n = from.read(block)) != -1;) {
            if (n > 0) to.write(block, 0, n);
        }
    }

    Result run(List<String> selection, String target, boolean move) throws IOException {
        plan(selection, target, move);
        for (Step step : work) {
            update("Kopieren");
            Item source = step.source();
            if (source.folder()) {
                to.folder(step.target());
                folders++;
                continue;
            }
            String expected;
            long count;
            try (Counting in = new Counting(source,sha())) {
                to.put(step.target(), in, source.bytes());
                count = in.count;
                if (in.expected == null && in.read() != -1)
                    throw new Transfer.Failure("Die Quelldatei hat sich geändert.");
                expected = in.expected;
            }
            update("Kopie prüfen");
            if (!expected.equals(to.digest(step.target(), count, stopped)))
                throw new Transfer.Failure("Die Kopie stimmt nicht mit der Quelle überein.");
            files++;
            copies.add(new Receipt(step, count, expected));
        }
        if (move) removeVerified();
        return new Result(files, folders, copied, renamed);
    }

    private void removeVerified() throws IOException {
        update("Originale prüfen");
        // Finish the complete set before removing a single source. New files
        // inside a directory must never be swallowed by a recursive delete.
        Map<String,Receipt> verified = new HashMap<>();
        for (Receipt receipt : copies) {
            checkpoint();
            Item item = receipt.step().source();
            if (!receipt.hash().equals(from.digest(item.path(), receipt.size(), stopped)))
                throw new Transfer.Failure("Ein Original wurde geändert. Die Quelle bleibt erhalten.");
            verified.put(item.path(),receipt);
        }
        Map<String,List<Item>> expected = new HashMap<>();
        for (Step step : work) {
            Item file = step.source();
            if (file.folder()) expected.computeIfAbsent(file.path(), k -> new ArrayList<>());
            expected.computeIfAbsent(parent(file.path()), k -> new ArrayList<>()).add(file);
        }
        Set<String> full = new HashSet<>();
        for (Step s : work) if (s.source().folder()) full.add(s.source().path());
        for (Map.Entry<String,List<Item>> group : expected.entrySet()) {
            checkpoint();
            Map<String,Item> current = index(full.contains(group.getKey())
                    ? from.completeDirectory(group.getKey()) : from.children(group.getKey()));
            if (full.contains(group.getKey()) && current.size() != group.getValue().size())
                throw new Transfer.Failure("Der Inhalt des Quellordners wurde geändert.");
            for (Item item : group.getValue()) {
                if (!item.equals(current.get(item.path()))) throw new Transfer.Failure("Die Auswahl hat sich geändert.");
            }
        }
        update("Verschieben");
        for (int i = work.size() - 1; i >= 0; i--) {
            checkpoint();
            Item item = work.get(i).source();
            if (item.folder()) {
                if (!from.completeDirectory(item.path()).isEmpty())
                    throw new Transfer.Failure("Ein Quellordner ist nicht mehr leer.");
                // This also checks that the destination of an empty directory still exists.
                to.children(work.get(i).target());
            } else {
                Receipt copy = verified.get(item.path());
                if (!copy.hash().equals(to.digest(copy.step().target(),copy.size(),stopped)))
                    throw new Failure("Das Ziel wurde geändert. Das zugehörige Original bleibt erhalten.");
            }
            checkpoint();
            from.remove(item);
        }
    }
}
