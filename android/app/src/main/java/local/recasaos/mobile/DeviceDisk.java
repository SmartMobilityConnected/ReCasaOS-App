package local.recasaos.mobile;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/** Only user-visible storage roots reported by Android are used by the app. */
final class DeviceDisk implements Transfer.Volume {
    private final File root;
    private final String key;

    DeviceDisk(String key, File root) throws IOException {
        this.root = root.getCanonicalFile();
        if (this.root.getParentFile() == null || !this.root.isDirectory()) throw new IOException();
        this.key = key;
    }

    @Override public String id() { return key; }

    File resolve(String path) throws IOException {
        if (Transfer.path(path).equals("/")) return root;
        File entry = new File(root, path.substring(1));
        if (!entry.equals(entry.getCanonicalFile()) || Files.isSymbolicLink(entry.toPath()))
            throw new Transfer.Failure("Eine Verknüpfung kann nicht als Ordner verwendet werden.");
        return entry;
    }

    private static Transfer.Item item(File entry, String virtual) throws IOException {
        if (Files.isSymbolicLink(entry.toPath())) throw new Transfer.Failure("Der Ordner enthält eine Verknüpfung.");
        boolean folder = entry.isDirectory();
        if (!folder && !entry.isFile()) throw new Transfer.Failure("Ein Eintrag ist nicht lesbar.");
        return new Transfer.Item(virtual, folder, folder ? 0 : entry.length(), Long.toString(entry.lastModified()));
    }

    @Override public List<Transfer.Item> children(String path) throws IOException {
        File[] entries = resolve(path).listFiles();
        if (entries == null) throw new Transfer.Failure("Dieser Ordner ist nicht zugänglich.");
        List<Transfer.Item> items = new ArrayList<>();
        for (File file : entries)
            items.add(item(file, Transfer.child(path, file.getName())));
        return items;
    }

    @Override public InputStream read(String path) throws IOException {
        return new FileInputStream(resolve(path));
    }

    @Override public void folder(String path) throws IOException {
        if (!resolve(path).mkdir()) throw new Transfer.Failure("Ordner konnte nicht angelegt werden.");
    }

    @Override public void put(String path, InputStream from, long length) throws IOException {
        File target = resolve(path);
        if (target.exists()) throw new Transfer.Failure("Der Zielname ist bereits belegt.");
        File temporary = File.createTempFile(".recasa-", ".part", target.getParentFile());
        try {
            try (FileOutputStream stream = new FileOutputStream(temporary)) {
                Transfer.stream(from, stream);
                stream.getFD().sync();
            }
            if (length >= 0 && temporary.length() != length) throw new Transfer.Failure("Die Dateigröße hat sich geändert.");
            Files.move(temporary.toPath(), resolve(path).toPath());
        } finally {
            Files.deleteIfExists(temporary.toPath());
        }
    }

    void rename(Transfer.Item expected, String name) throws IOException {
        if ("/".equals(expected.path())) throw new IOException();
        File file = resolve(expected.path());
        if (!expected.equals(item(file,expected.path()))) throw new IOException();
        File target = resolve(Transfer.child(Transfer.parent(expected.path()),name));
        if (target.exists()) throw new Transfer.Failure("Der Zielname ist bereits belegt.");
        Files.move(file.toPath(),target.toPath());
    }

    @Override public void remove(Transfer.Item expected) throws IOException {
        if ("/".equals(expected.path())) throw new IOException();
        File file = resolve(expected.path());
        Transfer.Item now = item(file, expected.path());
        if (expected.folder() ? !now.folder() : !expected.equals(now))
            throw new Transfer.Failure("Die Quelldatei wurde geändert.");
        Files.delete(file.toPath());
    }
}
