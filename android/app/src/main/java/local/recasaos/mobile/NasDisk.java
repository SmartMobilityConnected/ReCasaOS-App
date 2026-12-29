package local.recasaos.mobile;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/** Scoped to one view, the active profile and its signed-in account. Never
 * accepts an arbitrary request URL, follows a redirect or records the token. */
final class NasDisk implements Transfer.Volume {
    private static final int CHUNK = 2 * 1024 * 1024;
    private final String origin;
    private final String auth;
    private final boolean owner;
    private volatile HttpURLConnection connection;
    private volatile boolean cancelled;

    NasDisk(String current, String token, boolean owner) throws IOException {
        if (token == null || token.isEmpty() || token.indexOf('\n') >= 0 || token.indexOf('\r') >= 0
                || !Endpoint.normalize(current).equals(current)) throw new Transfer.Failure("Bitte melde dich erneut an.");
        this.origin = current;
        this.auth = token;
        this.owner = owner;
    }

    @Override public String id() { return "nas"; }
    @Override public void cancel() {
        cancelled = true;
        HttpURLConnection active = connection;
        if (active != null) new Thread(active::disconnect, "StorageCancel").start();
    }

    private HttpURLConnection request(String method, String path) throws IOException {
        if (cancelled) throw new InterruptedIOException();
        HttpURLConnection c = ServerTrust.open(origin + path);
        c.setRequestMethod(method);
        c.setConnectTimeout(12000);
        c.setReadTimeout(path.startsWith("v1/file/checksum?") ? 600000 : 90000);
        c.setUseCaches(false);
        c.setInstanceFollowRedirects(false);
        c.setRequestProperty("Accept-Encoding", "identity");
        c.setRequestProperty("Authorization", auth);
        connection = c;
        return c;
    }

    private static void success(HttpURLConnection c) throws IOException {
        int status = c.getResponseCode();
        if (status == 401) throw new Transfer.Failure("Die Sitzung ist abgelaufen. Melde dich erneut an.");
        if (status == 403) throw new Transfer.Failure("Für diesen Ordner fehlt die Berechtigung.");
        if (status == 404) throw new Transfer.Failure("Datei oder Ordner nicht gefunden.");
        if (status == 409) throw new Transfer.Failure("Der Zielname ist bereits belegt.");
        if (status < 200 || status >= 300) throw new Transfer.Failure("Das NAS konnte den Auftrag nicht abschließen.");
    }

    private static String enc(String path) throws IOException {
        return URLEncoder.encode(path, "UTF-8").replace("+", "%20");
    }

    private JSONObject json(String method, String path, Object body) throws IOException {
        HttpURLConnection c = request(method, path);
        try {
            c.setRequestProperty("Accept", "application/json");
            if (body != null) {
                byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type","application/json");
                c.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream out = c.getOutputStream()) { out.write(bytes); }
            }
            success(c);
            ByteArrayOutputStream result = new ByteArrayOutputStream();
            try (InputStream input = c.getInputStream()) {
                byte[] block = new byte[16384];
                for (int n; (n = input.read(block)) != -1;) {
                    if (cancelled) throw new InterruptedIOException();
                    if (result.size() + n > 24 * 1024 * 1024) throw new Transfer.Failure("Das Verzeichnis ist zu groß.");
                    result.write(block,0,n);
                }
            }
            JSONObject reply = new JSONObject(new String(result.toByteArray(),StandardCharsets.UTF_8));
            if (reply.optInt("success") != 200) throw new Transfer.Failure("Das NAS hat den Vorgang abgelehnt.");
            return reply;
        } catch (JSONException ex) {
            throw new Transfer.Failure("Die Antwort des NAS war ungültig.");
        } finally { c.disconnect(); connection = null; }
    }

    @Override public List<Transfer.Item> children(String path) throws IOException {
        return listing(path,false);
    }

    @Override public List<Transfer.Item> completeDirectory(String path) throws IOException {
        return listing(path,true);
    }

    private List<Transfer.Item> listing(String path, boolean whole) throws IOException {
        JSONObject data = json("GET","v1/folder?path="+enc(Transfer.path(path)), null).optJSONObject("data");
        JSONArray list = data == null ? null : data.optJSONArray("content");
        JSONArray errors = data == null ? null : data.optJSONArray("unreadable");
        // The NAS omits active operations and internal .temp folders from
        // content, while still including them in total. Never remove such a tree.
        if (list == null || (whole && ((errors != null && errors.length() > 0)
                || data.optLong("total",-1) != list.length())))
            throw new Transfer.Failure("Nicht alle Dateien im NAS-Ordner sind lesbar.");
        List<Transfer.Item> result = new ArrayList<>();
        for (int i=0; i<list.length(); i++) {
            JSONObject value = list.optJSONObject(i);
            if (value == null || !value.has("is_dir")) throw new IOException();
            String file = Transfer.child(path, value.optString("name",""));
            if (!file.equals(value.optString("path"))) throw new Transfer.Failure("Unbekannter Dateipfad.");
            boolean directory = value.optBoolean("is_dir");
            result.add(new Transfer.Item(file, directory, directory ? 0 : value.optLong("size",-1),
                    value.optString("modified", value.optString("date"))));
        }
        return result;
    }

    @Override public InputStream read(String path) throws IOException {
        HttpURLConnection c = request("GET","v1/file?path="+enc(Transfer.path(path)));
        try {
            success(c);
            return new FilterInputStream(c.getInputStream()) {
                @Override public void close() throws IOException {
                    try { super.close(); }
                    finally { c.disconnect(); connection = null; }
                }
            };
        } catch (IOException e) {
            c.disconnect();
            connection = null;
            throw e;
        }
    }

    @Override public String digest(String path, long size, AtomicBoolean stop) throws IOException {
        Transfer.check(stop);
        JSONObject data = json("GET","v1/file/checksum?path="+enc(Transfer.path(path)), null).optJSONObject("data");
        if (data == null || !data.optString("checksum").matches("[a-f0-9]{64}") || size != data.optLong("size",-1))
            throw new Transfer.Failure("Die Prüfsumme der NAS-Datei ist nicht verfügbar.");
        return data.optString("checksum");
    }

    @Override public void checkStream(String path, long length, String hash, AtomicBoolean stop) throws IOException {
        if (!hash.equals(digest(path,length,stop)))
            throw new Transfer.Failure("Die empfangenen Daten stimmen nicht mit der NAS-Datei überein.");
    }

    private void free(String path) throws IOException {
        for (Transfer.Item item : children(Transfer.parent(path)))
            if (item.path().equals(path)) throw new Transfer.Failure("Der Zielname ist bereits belegt.");
    }

    @Override public void folder(String path) throws IOException {
        free(path);
        try { json("POST","v1/folder",new JSONObject().put("path",Transfer.path(path))); }
        catch (JSONException ex) { throw new IOException(); }
    }

    private static void part(StringBuilder form, String boundary, String name, Object value) {
        form.append("--").append(boundary).append("\r\nContent-Disposition: form-data; name=\"")
                .append(name).append("\"\r\n\r\n").append(value).append("\r\n");
    }

    private void chunk(String dir, String file, String transfer, int number, long chunks,
                       long size, int amount, InputStream in) throws IOException {
        String boundary = "RC" + UUID.randomUUID().toString().replace("-","");
        StringBuilder form = new StringBuilder();
        part(form,boundary,"path",dir);
        part(form,boundary,"filename",file);
        part(form,boundary,"relativePath",file);
        part(form,boundary,"identifier",transfer);
        part(form,boundary,"totalSize",size);
        part(form,boundary,"chunkSize",CHUNK);
        part(form,boundary,"chunkNumber",number);
        part(form,boundary,"totalChunks",chunks);
        part(form,boundary,"currentChunkSize",amount);
        // Original name is applied only by a final, non-overwriting rename.
        form.append("--").append(boundary).append("\r\nContent-Disposition: form-data; name=\"file\"; filename=\"part\"\r\n")
                .append("Content-Type: application/octet-stream\r\n\r\n");
        byte[] head = form.toString().getBytes(StandardCharsets.UTF_8);
        byte[] tail = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8);
        HttpURLConnection c = request("POST","v2/casaos/file/upload");
        try {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type","multipart/form-data; boundary="+boundary);
            c.setFixedLengthStreamingMode(head.length+amount+tail.length);
            try (OutputStream out = c.getOutputStream()) {
                out.write(head);
                int left = amount;
                byte[] block = new byte[131072];
                while (left > 0) {
                    int n = in.read(block,0,Math.min(left,block.length));
                    if (n < 0) throw new Transfer.Failure("Die Quelle hat sich geändert.");
                    out.write(block,0,n);
                    left -= n;
                }
                out.write(tail);
            }
            success(c);
        } finally { c.disconnect(); connection = null; }
    }

    @Override public void put(String path, InputStream from, long length) throws IOException {
        if (length < 0) {
            // A share provider may expose a non-seekable stream without a length.
            java.io.File spool=java.io.File.createTempFile("share-", ".part");
            try {
                try(java.io.OutputStream out=new java.io.FileOutputStream(spool)){Transfer.stream(from,out);}
                try(InputStream input=new java.io.FileInputStream(spool)){put(path,input,spool.length());}
            } finally {spool.delete();}
            return;
        }
        String dir = Transfer.parent(Transfer.path(path));
        String identifier = UUID.randomUUID().toString();
        String temp = "recasa-" + identifier + ".part";
        long chunks = Math.max(1,(length + CHUNK - 1) / CHUNK);
        boolean uploaded = false, committed = false;
        try {
            for (int n=1; n<=chunks; n++)
                chunk(dir,temp,identifier,n,chunks,length,(int)Math.min(CHUNK,length-(n-1L)*CHUNK),from);
            uploaded = true;
            if (from.read() != -1) throw new Transfer.Failure("Die Quelle hat sich geändert.");
            free(path);
            json("PUT","v1/file/name",new JSONObject().put("old_path",Transfer.child(dir,temp)).put("new_path",path));
            committed = true;
        } catch (JSONException ex) { throw new IOException(); }
        finally {
            if (!committed) {
                try {
                    // A finished upload has left the chunk queue. If the final
                    // rename failed, only our own generated name may be removed.
                    NasDisk cleanup = new NasDisk(origin,auth,owner);
                    if (uploaded) {
                        Transfer.Item part = Transfer.index(cleanup.children(dir)).get(Transfer.child(dir,temp));
                        if (part != null && !part.folder() && part.bytes() == length) cleanup.remove(part);
                    } else {
                        HttpURLConnection abort = cleanup.request("DELETE","v2/casaos/file/upload?path="+enc(dir)+
                                "&relativePath="+enc(temp)+"&identifier="+enc(identifier));
                        try { abort.getResponseCode(); } finally { abort.disconnect(); }
                    }
                } catch (IOException ignored) { }
            }
        }
    }

    @Override public void remove(Transfer.Item item) throws IOException {
        if ("/".equals(item.path())) throw new IOException();
        String suffix = owner ? "?to_trash=true" : "";
        json("DELETE","v1/batch"+suffix,new JSONArray().put(Transfer.path(item.path())));
    }
}
