package local.recasaos.mobile;

import android.app.KeyguardManager;
import android.content.Context;
import android.database.*;
import android.net.Uri;
import android.os.*;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import android.provider.DocumentsProvider;
import android.webkit.MimeTypeMap;
import android.widget.Toast;

import java.io.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** Grants refer to a single live, explicitly enabled session. A stale Android
 * URI must never resolve to the same path on another NAS or account. */
public final class NasDocuments extends DocumentsProvider {
    private record Session(String nonce,String origin,String token,boolean owner,String label) {
        NasDisk disk() throws IOException {return new NasDisk(origin,token,owner);}
        String id(String path){return nonce+path;}
        String path(String id) throws IOException {
            if(id==null || !id.startsWith(nonce))throw new IOException();
            String path=Transfer.path(id.substring(nonce.length()));
            if(!path.equals("/DATA")&&!path.startsWith("/DATA/"))throw new IOException();
            return path;
        }
    }
    private static volatile Session active;
    private static final Map<String,Long> pending=new ConcurrentHashMap<>();
    private static final String[] ROOT={Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID,Root.COLUMN_TITLE,Root.COLUMN_FLAGS,Root.COLUMN_ICON};
    private static final String[] DOC={Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,Document.COLUMN_SIZE,Document.COLUMN_MIME_TYPE,Document.COLUMN_FLAGS};
    static String authority(Context c){return c.getPackageName()+".nas";}
    static synchronized void bind(Context c,String origin,String token,boolean owner,String label) {
        Session old=active;
        if(token==null || token.isEmpty()) {
            if(old==null)return;
            active=null;
        } else {
            if(old!=null && old.origin.equals(origin) && old.token.equals(token) && old.owner==owner && old.label.equals(label))return;
            active=new Session(UUID.randomUUID().toString(),origin,token,owner,label);
        }
        pending.clear();
        c.getContentResolver().notifyChange(DocumentsContract.buildRootsUri(authority(c)),null);
    }
    @Override public boolean onCreate(){return true;}
    private Session session() throws FileNotFoundException {
        Session s=active;
        if(s==null || getContext().getSystemService(KeyguardManager.class).isDeviceLocked())throw unavailable();
        return s;
    }
    static FileNotFoundException unavailable(){return new FileNotFoundException("NAS nicht verfügbar. ReCasaOS öffnen und Anmeldung prüfen.");}
    @Override public Cursor queryRoots(String[] projection) {
        MatrixCursor c=new MatrixCursor(projection==null?ROOT:projection);
        try {
            Session s=session();
            c.newRow().add(Root.COLUMN_ROOT_ID,s.nonce).add(Root.COLUMN_DOCUMENT_ID,s.id("/DATA"))
                .add(Root.COLUMN_TITLE,"ReCasaOS · "+s.label).add(Root.COLUMN_ICON,R.mipmap.ic_launcher)
                .add(Root.COLUMN_FLAGS,Root.FLAG_SUPPORTS_CREATE|Root.FLAG_SUPPORTS_IS_CHILD);
        }catch(FileNotFoundException ignored){}
        return c;
    }
    @Override public boolean isChildDocument(String parent,String child){
        try { Session s=session();return s.path(child).startsWith(s.path(parent)+"/"); }
        catch(IOException e){return false;}
    }
    private void row(MatrixCursor c, Session s, Transfer.Item item) throws IOException {
        if(s!=session())throw unavailable();
        String id=s.id(item.path());
        String type=MimeTypeMap.getSingleton().getMimeTypeFromExtension(
            item.name().substring(item.name().lastIndexOf('.')+1).toLowerCase(Locale.ROOT));
        c.newRow().add(Document.COLUMN_DOCUMENT_ID,id).add(Document.COLUMN_DISPLAY_NAME,item.name())
            .add(Document.COLUMN_SIZE,item.folder()?null:item.bytes())
            .add(Document.COLUMN_MIME_TYPE,item.folder()?Document.MIME_TYPE_DIR:type==null?"application/octet-stream":type)
            .add(Document.COLUMN_FLAGS,item.folder()?Document.FLAG_DIR_SUPPORTS_CREATE:pending.containsKey(id)?Document.FLAG_SUPPORTS_WRITE:0);
    }
    @Override public Cursor queryDocument(String id,String[] projection) throws FileNotFoundException {
        MatrixCursor c=new MatrixCursor(projection==null?DOC:projection);
        try {
            Session s=session();
            String path=s.path(id);
            Transfer.Item item=path.equals("/DATA")?new Transfer.Item(path,true,0,null):
                pending.containsKey(id)?new Transfer.Item(path,false,0,null):
                Transfer.index(s.disk().children(Transfer.parent(path))).get(path);
            if(item==null)throw unavailable();
            row(c,s,item);
            return c;
        } catch(IOException|RuntimeException e){throw unavailable();}
    }
    @Override public Cursor queryChildDocuments(String id,String[] projection,String sort) throws FileNotFoundException {
        MatrixCursor c=new MatrixCursor(projection==null?DOC:projection);
        try {
            Session s=session();
            for(Transfer.Item item:s.disk().children(s.path(id)))row(c,s,item);
            c.setNotificationUri(getContext().getContentResolver(),DocumentsContract.buildChildDocumentsUri(authority(getContext()),id));
            return c;
        } catch(IOException|RuntimeException e){throw unavailable();}
    }
    @Override public String createDocument(String parent,String mime,String name) throws FileNotFoundException {
        try {
            Session s=session();
            String dir=s.path(parent);
            String path=Transfer.child(dir,name);
            NasDisk disk=s.disk();
            if(Transfer.index(disk.children(dir)).containsKey(path)||session()!=s)throw unavailable();
            String id=s.id(path);
            if(Document.MIME_TYPE_DIR.equals(mime)){disk.folder(path);notifyFolder(parent);}
            else {
                long time=SystemClock.elapsedRealtime();
                pending.values().removeIf(t->t<time);
                if(pending.putIfAbsent(id,time+600000)!=null)throw unavailable();
            }
            return id;
        } catch(IOException|RuntimeException e){throw unavailable();}
    }
    private void notifyFolder(String parent){
        getContext().getContentResolver().notifyChange(DocumentsContract.buildChildDocumentsUri(authority(getContext()),parent),null);
    }
    private static final class Writer {
        static final Handler handler=createHandler();
        static Handler createHandler(){
            HandlerThread thread=new HandlerThread("NAS documents");
            thread.start();
            return new Handler(thread.getLooper());
        }
    }
    @Override public ParcelFileDescriptor openDocument(String id,String mode,CancellationSignal cancel) throws FileNotFoundException {
        File temp=null;
        try {
            Session s=session();
            String path=s.path(id);
            NasDisk disk=s.disk();
            temp=File.createTempFile("document-", ".tmp",getContext().getCacheDir());
            if("r".equals(mode)){
                if(cancel!=null)cancel.setOnCancelListener(disk::cancel);
                try(InputStream input=disk.read(path);OutputStream out=new FileOutputStream(temp)){
                    Transfer.stream(input,out);
                } finally {if(cancel!=null)cancel.setOnCancelListener(null);}
                if(session()!=s)throw unavailable();
                return ParcelFileDescriptor.open(temp,ParcelFileDescriptor.MODE_READ_ONLY);
            }
            int flags=ParcelFileDescriptor.parseMode(mode);
            Long expiry=pending.remove(id);
            if(expiry==null || expiry<SystemClock.elapsedRealtime())throw unavailable();
            File target=temp;
            ParcelFileDescriptor result=ParcelFileDescriptor.open(target,flags,Writer.handler,error->{
                try(InputStream input=new FileInputStream(target)){
                    if(error!=null || session()!=s)throw unavailable();
                    disk.put(path,input,target.length());
                    notifyFolder(s.id(Transfer.parent(path)));
                }catch(IOException|RuntimeException e){
                    new Handler(Looper.getMainLooper()).post(()->Toast.makeText(getContext(),
                        "Datei nicht auf dem NAS gespeichert. Bitte erneut versuchen.",Toast.LENGTH_LONG).show());
                }finally{target.delete();}
            });
            temp=null;
            return result;
        } catch(IOException|RuntimeException e){throw unavailable();}
        finally{if(temp!=null)temp.delete();}
    }
}
