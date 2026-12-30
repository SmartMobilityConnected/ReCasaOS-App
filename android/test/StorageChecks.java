package local.recasaos.mobile;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/** Fixtures are created under the build's test output. No user files. */
public final class StorageChecks {
    private static int count;
    private static void test(boolean ok) {
        if (!ok) throw new AssertionError("Storage assertion " + (count + 1));
        count++;
    }

    interface Action { void run() throws IOException; }
    private static void rejects(Action operation) {
        try { operation.run(); throw new AssertionError("Expected failure " + (count + 1)); }
        catch (IOException expected) { count++; }
    }

    private static Transfer task(Transfer.Volume from, Transfer.Volume to) {
        return new Transfer(from,to,(phase,files,bytes,total)->{});
    }

    public static void main(String[] args) throws Exception {
        Path sandbox = Path.of("_work/checks").toRealPath();
        Path trial = Files.createTempDirectory(sandbox,"storage-").toRealPath();
        if (!sandbox.equals(trial.getParent())) throw new AssertionError();
        try {
            Path root = Files.createDirectory(trial.resolve("phone"));
            Path card = Files.createDirectory(trial.resolve("sd"));
            DeviceDisk phone = new DeviceDisk("phone", root.toFile());
            DeviceDisk sd = new DeviceDisk("sd", card.toFile());
            phone.folder("/Test");
            phone.folder("/Test/Target");
            phone.put("/Test/.notes",new ByteArrayInputStream(new byte[0]),0);
            Transfer.Item hidden = Transfer.index(phone.children("/Test")).get("/Test/.notes");
            rejects(() -> phone.rename(hidden,"Target"));
            rejects(() -> phone.rename(hidden,"../escape"));
            phone.rename(hidden,"Visible.txt");
            test(Transfer.index(phone.children("/Test")).containsKey("/Test/Visible.txt"));
            rejects(() -> phone.rename(hidden,"new"));
            phone.rename(Transfer.index(phone.children("/")).get("/Test"),"Renamed");
            test(Files.isRegularFile(root.resolve("Renamed/Visible.txt")));
            for (Transfer.Item entry : phone.children("/Renamed")) phone.remove(entry);
            phone.remove(Transfer.index(phone.children("/")).get("/Renamed"));
            byte[] binary = new byte[2_500_035];
            new java.util.Random(1).nextBytes(binary);
            phone.folder("/Fotos");
            phone.folder("/Fotos/Dezember");
            phone.folder("/Fotos/Leer");
            String name = "/Fotos/Dezember/Bild #1 ü.png";
            phone.put(name, new ByteArrayInputStream(binary),binary.length);
            phone.put("/Fotos/null.txt",new ByteArrayInputStream(new byte[0]),0);
            AtomicBoolean scan = new AtomicBoolean();
            test(phone.folderSize("/Fotos/Leer",scan)==0);
            test(phone.folderSize("/Fotos",scan)==binary.length);
            phone.put("/Fotos/.hidden",new ByteArrayInputStream(new byte[3]),3);
            test(phone.folderSize("/Fotos",scan)==binary.length+3L);
            phone.remove(Transfer.index(phone.children("/Fotos")).get("/Fotos/.hidden"));
            rejects(()->phone.folderSize("/Fotos/fehlt",scan));
            rejects(()->phone.folderSize("/Fotos",new AtomicBoolean(true)));
            rejects(()->Transfer.folderSize("/Test",scan,p->List.of(new Transfer.Item(p+"/unknown",false,-1,""))));
            rejects(()->Transfer.folderSize("/Test",scan,p->List.of(new Transfer.Item(p+"/a",false,Long.MAX_VALUE,""),
                    new Transfer.Item(p+"/b",false,1,""))));
            test(Transfer.folderSize("/Test",scan,p->List.of(new Transfer.Item(p+"/a",false,5_000_000_000L,"")))==5_000_000_000L);
            Transfer.Result result = task(phone,sd).run(List.of("/Fotos"),"/",false);
            test(result.files()==2 && result.folders()==3 && result.bytes()==binary.length);
            test(Arrays.equals(Files.readAllBytes(card.resolve(name.substring(1))),binary));
            test(Files.isDirectory(card.resolve("Fotos/Leer")));
            test(Files.size(card.resolve("Fotos/null.txt"))==0);
            test(Files.exists(root.resolve("Fotos/null.txt")));
            result = task(phone,sd).run(List.of("/Fotos"),"/",true);
            test(result.renamed()==1 && !Files.exists(root.resolve("Fotos")));
            test(Files.isDirectory(card.resolve("Fotos (2)/Leer")));
            test(Files.size(card.resolve("Fotos (2)/Dezember/Bild #1 ü.png"))==binary.length);
            test(Files.size(card.resolve("Fotos/Dezember/Bild #1 ü.png"))==binary.length);
            rejects(()->task(sd,sd).run(List.of("/Fotos"),"/Fotos/Leer",false));
            rejects(()->task(sd,sd).run(List.of("/Fotos"),"/",true));
            rejects(()->task(sd,sd).run(List.of("/Fotos","/Fotos/Leer"),"/",false));
            rejects(()->task(sd,sd).run(List.of("/"),"/",false));
            rejects(()->task(sd,sd).run(List.of("/unbekannt"),"/",false));
            for (String invalid : List.of("noslash","/../file","/./file","//a","/a/","/dir\\name"))
                rejects(()->phone.read(invalid));
            rejects(()->phone.put("/short",new ByteArrayInputStream(new byte[1]),2));
            test(!Files.exists(root.resolve("short")));
            try (var files = Files.list(root)) { test(files.findAny().isEmpty()); }

            Files.writeString(root.resolve("a.txt"),"Alt");
            Files.writeString(card.resolve("a.txt"),"Neu");
            result = task(sd,phone).run(List.of("/a.txt"),"/",false);
            test(result.renamed()==1 && Files.readString(root.resolve("a (2).txt")).equals("Neu"));
            test(Files.readString(root.resolve("a.txt")).equals("Alt"));
            rejects(()->phone.put("/a.txt",new ByteArrayInputStream(binary),binary.length));
            Files.writeString(root.resolve("noch.txt"),"sicher");
            Transfer.Volume damaged = new Transfer.Volume() {
                public String id() { return "corrupt"; }
                public List<Transfer.Item> children(String path) { return List.of(); }
                public InputStream read(String path) { return new ByteArrayInputStream(new byte[6]); }
                public void put(String p,InputStream in,long count) throws IOException { in.readAllBytes(); }
                public void remove(Transfer.Item item) { throw new AssertionError(); }
                public void folder(String p) {}
            };
            rejects(()->task(phone,damaged).run(List.of("/noch.txt"),"/",true));
            test(Files.readString(root.resolve("noch.txt")).equals("sicher"));
            AtomicBoolean changed = new AtomicBoolean();
            Transfer changing = new Transfer(sd,phone,(phase,files,bytes,total)->{
                if (phase.equals("Originale prüfen") && changed.compareAndSet(false,true)) {
                    try { Files.writeString(card.resolve("Fotos/neu.txt"),"geschützt"); }
                    catch (IOException e) { throw new AssertionError(e); }
                }
            });
            rejects(()->changing.run(List.of("/Fotos"),"/",true));
            test(Files.exists(card.resolve("Fotos/neu.txt")) && Files.exists(card.resolve("Fotos/null.txt")));
            task(phone,sd).run(List.of("/noch.txt","/a.txt"),"/Fotos/Leer",true);
            test(Files.readString(card.resolve("Fotos/Leer/noch.txt")).equals("sicher"));
            test(!Files.exists(root.resolve("noch.txt")) && !Files.exists(root.resolve("a.txt")));
            for(boolean cancel : new boolean[]{true,false}) {
                Transfer paused=task(sd,phone);
                paused.pause(true);
                var worker=new java.util.concurrent.FutureTask<Boolean>(()->{
                    try {paused.run(List.of("/Fotos/Leer/noch.txt"),"/",false);return true;}
                    catch(java.io.InterruptedIOException stopped){return false;}
                });
                Thread thread=new Thread(worker);
                thread.setDaemon(true);
                thread.start();
                for(int i=0;i<100 && thread.getState()!=Thread.State.WAITING;i++)Thread.sleep(10);
                test(paused.paused() && thread.getState()==Thread.State.WAITING && !Files.exists(root.resolve("noch.txt")));
                if(cancel)paused.cancel();else paused.pause(false);
                test(worker.get(3,java.util.concurrent.TimeUnit.SECONDS)!=cancel);
                test(!paused.paused() && Files.exists(root.resolve("noch.txt"))!=cancel);
            }
            final Transfer[] interrupt = new Transfer[1];
            interrupt[0] = new Transfer(sd,phone,(step,files,bytes,total)->{
                if (bytes>0) interrupt[0].cancel();
            });
            rejects(()->interrupt[0].run(List.of(name),"/",true));
            test(!Files.exists(root.resolve("Bild #1 ü.png")) && Files.exists(card.resolve(name.substring(1))));
            test(interrupt[0].stopped());
            Files.writeString(root.resolve("quelle.txt"),"Test");
            Files.createDirectory(root.resolve("leer"));
            Transfer replaced = new Transfer(phone,sd,(phase,files,bytes,total)->{
                if (phase.equals("Verschieben")) {
                    try { Files.writeString(card.resolve("quelle.txt"),"Ziel"); }
                    catch (IOException e) { throw new AssertionError(e); }
                }
            });
            rejects(()->replaced.run(List.of("/quelle.txt"),"/",true));
            test(Files.readString(root.resolve("quelle.txt")).equals("Test"));
            Transfer removed = new Transfer(phone,sd,(phase,files,bytes,total)->{
                if (phase.equals("Verschieben")) {
                    try { Files.delete(card.resolve("leer")); }
                    catch (IOException e) { throw new AssertionError(e); }
                }
            });
            rejects(()->removed.run(List.of("/leer"),"/",true));
            test(Files.isDirectory(root.resolve("leer")));
            Transfer.Volume filtered = new Transfer.Volume() {
                public String id() { return "filtered"; }
                public List<Transfer.Item> children(String path) {
                    return List.of(new Transfer.Item("/aktiv",true,0,""));
                }
                public List<Transfer.Item> completeDirectory(String path) throws IOException {
                    throw new Transfer.Failure("Nicht alle Dateien im NAS-Ordner sind lesbar.");
                }
                public InputStream read(String path) { throw new AssertionError(); }
                public void put(String p,InputStream in,long count) { throw new AssertionError(); }
                public void remove(Transfer.Item item) { throw new AssertionError(); }
                public void folder(String p) { throw new AssertionError(); }
            };
            rejects(()->task(filtered,sd).run(List.of("/aktiv"),"/",true));
            rejects(()->filtered.folderSize("/aktiv",scan));
            test(!Files.exists(card.resolve("aktiv")));
            System.out.println(count + " storage checks passed");
        } finally {
            if (!trial.getParent().equals(sandbox) || !trial.getFileName().toString().startsWith("storage-"))
                throw new AssertionError();
            try (var files=Files.walk(trial)) {
                for (Path path : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
            }
        }
    }
}
