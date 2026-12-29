package local.recasaos.mobile;

import android.content.Context;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.Random;
import java.util.UUID;

/** Run only via Checks on a disposable emulator with storage.mjs on loopback. */
final class FileApiChecks {
    private static final String SERVER = "http://127.0.0.1:39149/";
    private int count;
    private void check(boolean value, String test) {
        if (!value) throw new AssertionError(test);
        count++;
    }

    private Transfer.Result send(Transfer.Volume from, Transfer.Volume to, String source,
                                 String dest, boolean move) throws IOException {
        return new Transfer(from,to,(phase,files,bytes,total)->{}).run(Collections.singletonList(source),dest,move);
    }

    private static void removeFixture(File base) throws IOException {
        File[] children = base.listFiles();
        if (children != null) for (File child : children) removeFixture(child);
        if (!base.delete()) throw new IOException();
    }

    static int run(Context context) throws Exception {
        File dir = new File(context.getCacheDir(),"android-transfer-" + UUID.randomUUID());
        if (!dir.mkdir()) throw new IOException();
        try { return new FileApiChecks().exercise(dir); }
        finally { removeFixture(dir); }
    }

    static void reset(String base, String session) throws IOException {
        if (!SERVER.equals(base) && !"http://127.0.0.1:39147/".equals(base)) throw new AssertionError("loopback");
        HttpURLConnection begin = (HttpURLConnection) new URL(base+"reset").openConnection();
        begin.setRequestMethod("POST");
        begin.setRequestProperty("Authorization",session);
        begin.setInstanceFollowRedirects(false);
        begin.setConnectTimeout(5000);
        begin.setReadTimeout(10000);
        try { if (begin.getResponseCode() != 200) throw new AssertionError("fixture"); }
        finally { begin.disconnect(); }
    }

    private int exercise(File dir) throws Exception {
        String session = UUID.randomUUID().toString();
        reset(SERVER,session);

        NasDisk remote = new NasDisk(SERVER,session,true);
        DeviceDisk local = new DeviceDisk("phone",dir);
        byte[] binary = new byte[2*1024*1024+6017];
        new Random(1234L).nextBytes(binary);
        byte[] text = "Grüße aus ReCasaOS".getBytes(StandardCharsets.UTF_8);
        local.folder("/Fotos");
        local.folder("/Fotos/Dezember");
        local.folder("/Fotos/Leer");
        local.put("/Fotos/Dezember/Ü ä #1.txt",new ByteArrayInputStream(text),text.length);
        local.put("/Fotos/Video.bin",new ByteArrayInputStream(binary),binary.length);
        local.put("/Fotos/Null",new ByteArrayInputStream(new byte[0]),0);
        Transfer.Result up = send(local,remote,"/Fotos","/DATA",false);
        check(up.files()==3 && up.folders()==3 && up.bytes()==text.length+binary.length,"upload and empty folder");
        check(local.children("/Fotos").size()==4,"originals kept");
        check(remote.children("/DATA/Fotos").size()==4,"all in destination");
        check(remote.children("/DATA/Fotos/Leer").isEmpty(),"empty directory");
        check(remote.children("/DATA/Fotos/Dezember").get(0).name().equals("Ü ä #1.txt"),"encoding");
        Transfer.Result duplicate = send(local,remote,"/Fotos/Null","/DATA/Fotos",true);
        check(duplicate.renamed()==1,"conflict");
        check(local.children("/Fotos").size()==3,"confirmed local deletion");
        check(remote.children("/DATA/Fotos").size()==5,"remote conflict both kept");
        Transfer.Result down = send(remote,local,"/DATA/Fotos","/",true);
        check(down.files()==4 && down.folders()==3 && down.renamed()==1 && down.bytes()==up.bytes(),"download");
        check(Arrays.equals(binary,java.nio.file.Files.readAllBytes(new File(dir,"Fotos (2)/Video.bin").toPath())),"binary");
        check(Arrays.equals(text,java.nio.file.Files.readAllBytes(new File(dir,"Fotos (2)/Dezember/Ü ä #1.txt").toPath())),"UTF-8");
        check(new File(dir,"Fotos (2)/Null (2)").isFile(),"zero length");
        check(remote.children("/DATA").size()==2,"confirmed remote deletion");
        try {
            send(remote,local,"/DATA/Fehler.txt","/",true);
            throw new AssertionError("corruption accepted");
        } catch (IOException expected) {
            check(Transfer.index(remote.children("/DATA")).containsKey("/DATA/Fehler.txt"),"failed verification kept source");
            check(!new File(dir,"Fehler.txt").exists(),"corrupt download not committed");
        }
        try {
            send(local,remote,"/Fotos/Video.bin","/DATA/KeinZugriff",true);
            throw new AssertionError("no permissions");
        } catch (IOException expected) {
            check(new File(dir,"Fotos/Video.bin").length()==binary.length,"access denied kept source");
        }
        try {
            send(remote,local,"/DATA/Fehler.txt","/",false);
            throw new AssertionError("corrupt copy accepted");
        } catch (Transfer.Failure expected) {
            check(Transfer.index(remote.children("/DATA")).containsKey("/DATA/Fehler.txt"),"bad copy reported");
        }
        local.put("/Rennen.txt",new ByteArrayInputStream(text),text.length);
        try {
            send(local,remote,"/Rennen.txt","/DATA",true);
            throw new AssertionError("conflict replaced a new target");
        } catch (Transfer.Failure expected) {
            check(remote.children("/DATA").size()==3,"temporary name cleaned");
            check(Transfer.index(remote.children("/DATA")).get("/DATA/Rennen.txt").bytes()==9,"other version kept");
            check(new File(dir,"Rennen.txt").length()==text.length,"conflict kept original");
        }
        return count;
    }
}
