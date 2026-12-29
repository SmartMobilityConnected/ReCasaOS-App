package local.recasaos.mobile;

import android.app.*;
import android.content.*;
import android.widget.*;
import org.json.*;
import java.util.*;

final class Servers {
    private final DashboardActivity host;
    private final SharedPreferences prefs;
    private final JSONArray servers;
    private final Runnable changed;
    private final int active;
    Servers(DashboardActivity host,Runnable changed) {
        this.host=host;
        this.changed=changed;
        prefs=host.getSharedPreferences("phone",0);
        JSONArray list;
        try { list=new JSONArray(prefs.getString("servers","[]")); }
        catch(JSONException ignored){list=new JSONArray();}
        servers=list;
        active=Math.min(servers.length(),Math.max(0,prefs.getInt("activeServer",0)));
        JSONObject item=servers.optJSONObject(active);
        try {
            if(item==null)item=new JSONObject();
            item.put("wifi",prefs.getString("wifi",BuildConfig.WIFI)).put("mobile",prefs.getString("mobile",BuildConfig.MOBILE))
                .put("fallback",prefs.getBoolean("fallback",false)).put("mode",prefs.getString("mode","auto"));
            servers.put(active,item);
        } catch(JSONException impossible){throw new IllegalStateException(impossible);}
    }
    static String label(JSONObject o){
        String name=o.optString("name","");
        return name.isEmpty()?o.optString("wifi").replaceFirst("^https?://","").replaceFirst("/$",""):name;
    }
    String name(){return label(servers.optJSONObject(active));}
    void show(){
        String[] labels=new String[servers.length()+1];
        for(int i=0;i<servers.length();i++)labels[i]=(i==active?"✓  ":"")+label(servers.optJSONObject(i));
        labels[servers.length()]="+  NAS hinzufügen";
        host.dialog(new AlertDialog.Builder(host).setTitle("NAS verwalten")
            .setItems(labels,(d,i)->{
                if(i==servers.length())edit(i,new JSONObject());
                else {
                    JSONObject item=servers.optJSONObject(i);
                    AlertDialog.Builder offer=new AlertDialog.Builder(host).setTitle(label(item))
                        .setMessage(item.optString("wifi")+"\n"+item.optString("mobile")+"\n\nBeim Wechsel werden offene Ansichten geschlossen.")
                        .setNeutralButton("Bearbeiten",(x,y)->edit(i,item));
                    if(i!=active)offer.setPositiveButton("Wechseln",(x,y)->save(i))
                        .setNegativeButton("Entfernen",(x,y)->host.dialog(new AlertDialog.Builder(host)
                            .setMessage("Profil aus der Liste entfernen? Die Anmeldung an der Serveradresse bleibt gespeichert.")
                            .setPositiveButton("Entfernen",(z,q)->{servers.remove(i);save(i<active?active-1:active);})
                            .setNegativeButton("Abbrechen",null)));
                    host.dialog(offer);
                }
            }).setNegativeButton("Schließen",null));
    }
    EditText field(LinearLayout view, String title,String value){
        TextView text=new TextView(host);
        text.setText(title);
        view.addView(text);
        EditText input=new EditText(host);
        input.setSingleLine();
        input.setText(value);
        view.addView(input);
        return input;
    }
    void edit(int index,JSONObject item){
        ScrollView scroll=new ScrollView(host);
        LinearLayout form=new LinearLayout(host);
        int p=NativeUi.dp(host,22);
        form.setPadding(p,p,p,p);
        form.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(form);
        EditText name=field(form,"Name",item.optString("name"));
        EditText lan=field(form,"WLAN-Adresse",item.optString("wifi"));
        EditText wan=field(form,"Mobile Daten · optional",item.optString("mobile"));
        AlertDialog dialog=host.dialog(new AlertDialog.Builder(host).setTitle("NAS-Profil")
            .setView(scroll).setPositiveButton("Speichern und öffnen",null).setNegativeButton("Abbrechen",null));
        dialog.getButton(-1).setOnClickListener(v->{
            try {
                String wifi=Endpoint.normalize(lan.getText().toString());
                String mobile=wan.getText().toString().trim();
                mobile=mobile.isEmpty()?wifi:Endpoint.normalize(mobile);
                String title=name.getText().toString().trim();
                if(title.length()>48){name.setError("Höchstens 48 Zeichen");return;}
                for(int i=0;i<servers.length();i++)if(i!=index){
                    JSONObject other=servers.getJSONObject(i);
                    if(label(other).equalsIgnoreCase(title) || wifi.equals(other.optString("wifi"))){
                        name.setError("Name oder WLAN-Adresse bereits vergeben");return;
                    }
                }
                servers.put(index,item.put("wifi",wifi).put("mobile",mobile).put("name",title));
                dialog.dismiss();
                save(index);
            }catch(IllegalArgumentException|JSONException e){lan.setError("Bitte beide Serveradressen prüfen.");}
        });
    }
    void save(int index) {
        JSONObject item=servers.optJSONObject(index);
        prefs.edit().putString("servers",servers.toString()).putInt("activeServer",index)
             .putString("wifi",item.optString("wifi")).putString("mobile",item.optString("mobile"))
             .putString("mode",item.optString("mode","auto")).putBoolean("fallback",item.optBoolean("fallback"))
             .remove("lastServer").apply();
        changed.run();
    }
}
