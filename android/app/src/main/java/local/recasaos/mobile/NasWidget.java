package local.recasaos.mobile;

import android.app.PendingIntent;
import android.appwidget.*;
import android.content.*;
import android.widget.*;
import org.json.JSONArray;
import java.text.*;
import java.util.Date;

/** Snapshot from the authenticated dashboard. Never save an address or token in the widget. */
public class NasWidget extends AppWidgetProvider {
    private static long last;
    private static SharedPreferences prefs(Context c){return c.getSharedPreferences("widget",0);}
    static void clear(Context c){
        last=0;
        prefs(c).edit().clear().apply();
        refresh(c);
    }
    static void sample(Context c,JSONArray a){
        long now=System.currentTimeMillis();
        if(a==null || a.length()!=7 || (now>=last && now-last<3000))return;
        if(!Double.isFinite(a.optDouble(0)) || !Double.isFinite(a.optDouble(1)))return;
        last=now;
        double total=a.optDouble(3);
        String space=total>0?percent(a.optDouble(2)*100/total):"–";
        double temp=a.optDouble(4);
        prefs(c).edit().putLong("time",now)
            .putString("system","CPU "+percent(a.optDouble(0))+"   RAM "+percent(a.optDouble(1)))
            .putString("info","Speicher "+space+(temp>0?"   ·   "+Math.round(temp)+" °C":""))
            .putString("rx","↓  "+speed(a.optDouble(5))).putString("tx","↑  "+speed(a.optDouble(6))).apply();
        refresh(c);
    }
    private static String percent(double v){return Double.isFinite(v)?Math.round(v)+" %":"–";}
    private static String speed(double n){
        if(!Double.isFinite(n)||n<0)return "–";
        String[] units={"B/s","KB/s","MB/s","GB/s"};
        int i=0;
        while(i<3 && n>=1024){n/=1024;i++;}
        return new DecimalFormat("0.##").format(n)+" "+units[i];
    }
    static void refresh(Context c){
        AppWidgetManager manager=AppWidgetManager.getInstance(c);
        if(manager==null)return;
        for(NasWidget w:new NasWidget[]{new NasWidget(),new NetworkWidget()}){
            int[] ids=manager.getAppWidgetIds(new ComponentName(c,w.getClass()));
            if(ids.length!=0)w.onUpdate(c,manager,ids);
        }
    }
    @Override public void onUpdate(Context c,AppWidgetManager manager,int[] ids){
        boolean network=this instanceof NetworkWidget;
        SharedPreferences p=prefs(c);
        RemoteViews view=new RemoteViews(c.getPackageName(),R.layout.nas_status);
        long time=p.getLong("time",0);
        view.setTextViewText(R.id.stamp,(network?"Netzwerk":"ReCasaOS")+
            (time==0?"":" · "+DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT).format(new Date(time))));
        view.setTextViewText(R.id.primary,p.getString(network?"rx":"system","Dashboard öffnen"));
        view.setTextViewText(R.id.secondary,p.getString(network?"tx":"info","Zum Aktualisieren antippen"));
        view.setOnClickPendingIntent(R.id.panel,PendingIntent.getActivity(c,32,
                new Intent(c,DashboardActivity.class).setAction("recasa.widget"),PendingIntent.FLAG_IMMUTABLE));
        manager.updateAppWidget(ids,view);
    }
}
