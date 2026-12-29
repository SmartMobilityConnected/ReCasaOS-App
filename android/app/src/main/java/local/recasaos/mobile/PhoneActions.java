package local.recasaos.mobile;

import android.app.*;
import android.appwidget.AppWidgetManager;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.webkit.*;
import android.widget.Toast;
import org.json.*;
import java.util.ArrayList;
import java.util.function.Consumer;

/** Device-side consent. Only the current dashboard can receive a one-use answer. */
final class PhoneActions {
    private static final String KEY="phone.confirm.v1";
    final DashboardActivity host;
    final SharedPreferences prefs;
    private final Runnable changed;
    private CancellationSignal prompt;
    private String session;
    private boolean owner, files, manager;
    private Intent share;
    AlertDialog current;

    PhoneActions(DashboardActivity host,Runnable changed) {
        this.host=host;
        this.changed=changed;
        prefs=host.getSharedPreferences("phone",0);
    }
    void publish(JSONObject p) throws JSONException {
        p.put("guard",prefs.getBoolean("guard",false))
         .put("documents",prefs.getBoolean("documents",false))
         .put("serverName",new Servers(host,changed).name());
    }
    AlertDialog dialog(AlertDialog.Builder builder) {
        if(current!=null) current.dismiss();
        current=builder.show();
        return current;
    }
    void toast(String text){Toast.makeText(host,text,Toast.LENGTH_LONG).show();}
    void reset() {
        if(current!=null)current.dismiss();
        if(prompt!=null){prompt.cancel();prompt=null;}
        session=null;
        files=false;
        NasDocuments.bind(host,null,null,false,null);
        NasWidget.clear(host);
    }
    void pause(){
        if(current!=null)current.dismiss();
        if(prompt!=null){prompt.cancel();prompt=null;}
        if(new LockStore(host).enabled())NasDocuments.bind(host,null,null,false,null);
    }
    private void connect(){
        boolean enabled=files && prefs.getBoolean("documents",false) && !host.blocked();
        NasDocuments.bind(host,host.origin(),enabled?session:null,owner,new Servers(host,changed).name());
    }
    @SuppressWarnings("deprecation")
    void intent(Intent data){
        if(data==null)return;
        String action=data.getAction();
        if("recasa.manager".equals(action))manager=true;
        if(!Intent.ACTION_SEND.equals(action)&&!Intent.ACTION_SEND_MULTIPLE.equals(action))return;
        try {
            ClipData raw=data.getClipData();
            ArrayList<Uri> uris=new ArrayList<>();
            if(raw!=null) {
                for(int i=0;i<raw.getItemCount();i++)uris.add(raw.getItemAt(i).getUri());
            } else if(Intent.ACTION_SEND.equals(action))uris.add(data.getParcelableExtra(Intent.EXTRA_STREAM));
            else uris.addAll(data.getParcelableArrayListExtra(Intent.EXTRA_STREAM));
            if(uris.isEmpty())throw new IllegalArgumentException();
            ClipData accepted=null;
            for(Uri uri:uris){
                if(uri==null || !"content".equals(uri.getScheme()) || uri.getAuthority()==null ||
                   uri.getAuthority().startsWith(host.getPackageName()+".") ||
                   host.checkUriPermission(uri,android.os.Process.myPid(),android.os.Process.myUid(),
                     Intent.FLAG_GRANT_READ_URI_PERMISSION)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
                    throw new IllegalArgumentException();
                if(accepted==null)accepted=ClipData.newRawUri("Dateien",uri);
                else accepted.addItem(new ClipData.Item(uri));
            }
            share=new Intent();
            share.setClipData(accepted);
            if(session==null)toast("Teilen · Nach der Anmeldung einen Zielordner wählen.");
        }catch(RuntimeException invalid){toast("Bitte Dateien mit Lesefreigabe teilen.");}
    }
    boolean sameSession(String token) {
        return files && token!=null && token.equals(session) && !host.blocked();
    }
    void resume(){
        if(host.blocked())return;
        connect();
        if(manager){manager=false;TransferService.show(host);}
        if(share!=null && session!=null && files && host.origin()!=null){
            Intent queued=share;
            share=null;
            host.receiveShare(queued,session,owner);
        }
    }
    void authorize(String action,Consumer<Boolean> answer){
        if(host.blocked()||prompt!=null){answer.accept(false);return;}
        if(!action.equals("guard")&&!prefs.getBoolean("guard",false)){answer.accept(true);return;}
        if(!Biometrics.available(host)){toast("Keine geeignete Biometrie eingerichtet.");answer.accept(false);return;}
        String title=switch(action){
            case "delete" -> "Löschen bestätigen";
            case "restart" -> "NAS neu starten?";
            case "shutdown" -> "NAS herunterfahren?";
            case "move" -> "Verschieben bestätigen";
            default -> "Aktionsschutz ändern";
        };
        CancellationSignal signal=new CancellationSignal();
        prompt=signal;
        try{
            if(action.equals("guard")&&!prefs.getBoolean("guard",false))Biometrics.prepare(KEY);
            boolean legacy=Build.VERSION.SDK_INT<28;
            if(legacy)dialog(new AlertDialog.Builder(host).setTitle(title)
                .setMessage("Finger auf den Sensor legen").setOnCancelListener(d->signal.cancel())
                .setNegativeButton("Abbrechen",(d,w)->signal.cancel()));
            Biometrics.prompt(host,Biometrics.operation(KEY),signal,ok->{
                if(prompt!=signal)return;
                prompt=null;
                if(legacy&&current!=null)current.dismiss();
                answer.accept(ok&&!host.blocked()&&!signal.isCanceled());
            },title,"Abbrechen");
        }catch(Exception e){
            prompt=null;
            toast("Biometrische Bestätigung nicht möglich.");
            answer.accept(false);
        }
    }
    void handle(String type,JSONObject request,WebMessagePort port,WebView view) throws JSONException {
        switch(type){
            case "servers" -> new Servers(host,()->{reset();host.selectServer();}).show();
            case "manager" -> TransferService.show(host);
            case "widgets" -> dialog(new AlertDialog.Builder(host).setTitle("Widget hinzufügen")
                .setItems(new String[]{"System · CPU, RAM, Speicher, Temperatur","Netzwerk · Empfang und Versand"},(d,i)->{
                    AppWidgetManager manager=AppWidgetManager.getInstance(host);
                    if(manager==null || !manager.isRequestPinAppWidgetSupported() ||
                      !manager.requestPinAppWidget(new ComponentName(host,i==0?NasWidget.class:NetworkWidget.class),null,null))
                        toast("Auf dem Startbildschirm lange drücken und ReCasaOS unter Widgets wählen.");
                }).setNegativeButton("Schließen",null));
            case "session" -> {
                String token=request.optString("token","");
                session=token.isEmpty()?null:token;
                files=request.optBoolean("files");
                owner=request.optBoolean("owner");
                if(session==null)NasWidget.clear(host);
                resume();
            }
            case "sample" -> {if(session!=null)NasWidget.sample(host,request.optJSONArray("values"));}
            case "preview" -> {
                String path=request.getString("path");
                try{
                    Preview.open(host,new NasDisk(host.origin(),request.getString("token"),false),Transfer.path(path));
                }catch(java.io.IOException ex){toast("Datei nicht verfügbar. Anmeldung prüfen.");}
            }
            case "documents","guard" -> {
                boolean security=type.equals("guard");
                boolean enable=!prefs.getBoolean(type,false);
                dialog(new AlertDialog.Builder(host).setTitle(security?"Kritische Aktionen":"Android-Dateizugriff")
                    .setMessage(security?"Herunterfahren, Neustart, Löschen und Verschieben in Dateien mit Biometrie bestätigen. Zum Abschalten wird erneut Biometrie benötigt.":
                        "Der Android-Dateidialog zeigt DATA des aktiven NAS. Andere Apps können ausgewählte Dateien öffnen und neue speichern. Bei aktiver App-Sperre endet der Zugriff im Hintergrund.")
                    .setNegativeButton("Abbrechen",null).setPositiveButton(enable?"Aktivieren":"Deaktivieren",(d,w)->{
                        Consumer<Boolean> apply=ok->{
                            if(ok){prefs.edit().putBoolean(type,enable).apply();connect();changed.run();}
                        };
                        if(security)authorize("guard",apply);else apply.accept(true);
                    }));
            }
            case "approve" -> {
                int id=request.getInt("id");
                String action=request.getString("action");
                if(!action.equals("shutdown")&&!action.equals("restart")&&!action.equals("delete"))return;
                authorize(action,ok->{
                    try {port.postMessage(new WebMessage(new JSONObject().put("type","approval")
                        .put("id",id).put("allowed",ok&&host.active(view)).toString()));}
                    catch(IllegalStateException|JSONException ignored){}
                });
            }
        }
    }
}
