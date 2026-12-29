package local.recasaos.mobile;

import android.app.*;
import android.content.Context;
import android.graphics.*;
import android.graphics.pdf.PdfRenderer;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/** Device-private, transient preview. File bytes and NAS credentials never go to an external player. */
final class Preview {
    private static final ExecutorService io=Executors.newFixedThreadPool(2);
    private final DashboardActivity host;
    private final Transfer.Volume source;
    private final String path;
    private final AlertDialog dialog;
    private final FrameLayout frame;
    private final LinearLayout controls;
    private final TextView label;
    private final VideoView media;
    private volatile boolean closed;
    private int page, pages;
    private int sequence;
    private volatile File cache;
    static boolean supports(String path){
        return path.toLowerCase(Locale.ROOT).matches(".*\\.(jpe?g|png|gif|webp|bmp|heic|mp4|m4v|webm|mkv|mov|mp3|aac|ogg|flac|wav|m4a|opus|pdf)");
    }
    static void open(DashboardActivity host,Transfer.Volume volume,String path){
        if(!host.blocked() && supports(path))new Preview(host,volume,path);
    }
    private Preview(DashboardActivity host,Transfer.Volume volume,String path) {
        this.host=host;
        source=volume;
        this.path=path;
        LinearLayout layout=new LinearLayout(host);
        layout.setOrientation(LinearLayout.VERTICAL);
        frame=new FrameLayout(host);
        int height=(int)(host.getResources().getDisplayMetrics().heightPixels*.58);
        layout.addView(frame,new LinearLayout.LayoutParams(-1,height));
        controls=new LinearLayout(host);
        controls.setGravity(Gravity.CENTER);
        label=new TextView(host);
        label.setGravity(Gravity.CENTER);
        media=new VideoView(host);
        controls.addView(label,new LinearLayout.LayoutParams(0,-2,1));
        layout.addView(controls);
        label.setText(R.string.preview_loading);
        dialog=host.dialog(new AlertDialog.Builder(host).setTitle(Transfer.base(path))
                .setView(layout).setNegativeButton("Schließen",null));
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.setOnDismissListener(d->{
            closed=true;
            media.stopPlayback();
            if(source instanceof NasDisk)source.cancel();
            File f=cache;
            if(f!=null)f.delete();
        });
        io.execute(this::load);
    }
    private void fail(){
        host.runOnUiThread(()->{
            if(!closed)label.setText(R.string.preview_error);
        });
    }
    private void load(){
        try{
            cache=File.createTempFile("preview-",path.substring(path.lastIndexOf('.')),host.getCacheDir());
            try(InputStream input=source.read(path);OutputStream out=new FileOutputStream(cache)){
                byte[] buffer=new byte[131072];
                long bytes=0;
                for(int n;(n=input.read(buffer))!=-1;){
                    if(closed)return;
                    out.write(buffer,0,n);
                    bytes+=n;
                    if(bytes%(4*1024*1024)<n){
                        String status="Laden · "+bytes/1048576+" MB";
                        host.runOnUiThread(()->{if(!closed)label.setText(status);});
                    }
                }
            }
            if(closed)return;
            String name=path.toLowerCase(Locale.ROOT);
            if(name.endsWith(".pdf"))render(0,0);
            else if(name.matches(".*\\.(jpe?g|png|gif|webp|bmp|heic)")){
                BitmapFactory.Options options=new BitmapFactory.Options();
                options.inJustDecodeBounds=true;
                BitmapFactory.decodeFile(cache.getPath(),options);
                options.inSampleSize=1;
                while(Math.max(options.outHeight,options.outWidth)/options.inSampleSize>3000)options.inSampleSize*=2;
                options.inJustDecodeBounds=false;
                Bitmap bitmap=BitmapFactory.decodeFile(cache.getPath(),options);
                if(bitmap==null)throw new IOException();
                host.runOnUiThread(()->picture(bitmap,"",0));
            } else host.runOnUiThread(()->play(name));
        }catch(IOException|RuntimeException e){fail();}
        finally{if(closed && cache!=null)cache.delete();}
    }
    private void render(int index,int ticket){
        try(ParcelFileDescriptor file=ParcelFileDescriptor.open(cache,ParcelFileDescriptor.MODE_READ_ONLY);
            PdfRenderer pdf=new PdfRenderer(file);PdfRenderer.Page sheet=pdf.openPage(index)){
            pages=pdf.getPageCount();
            float scale=Math.min(3f,2400f/Math.max(sheet.getWidth(),sheet.getHeight()));
            Bitmap image=Bitmap.createBitmap(Math.max(1,(int)(sheet.getWidth()*scale)),
                    Math.max(1,(int)(sheet.getHeight()*scale)),Bitmap.Config.ARGB_8888);
            image.eraseColor(Color.WHITE);
            sheet.render(image,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
            host.runOnUiThread(()->picture(image,(index+1)+" / "+pages,ticket));
        }catch(IOException|RuntimeException e){fail();}
    }
    private void picture(Bitmap image,String info,int ticket){
        if(closed||ticket!=sequence){image.recycle();return;}
        frame.removeAllViews();
        ImageView view=new ImageView(host);
        view.setImageBitmap(image);
        view.setAdjustViewBounds(true);
        view.setOnClickListener(v->{
            float scale=v.getScaleX()>1?1:2;
            v.setScaleX(scale);v.setScaleY(scale);
        });
        frame.addView(view,new FrameLayout.LayoutParams(-1,-1));
        label.setText(info);
        if(pages>1&&controls.getChildCount()==1){
            Button prev=new Button(host),next=new Button(host);
            prev.setText(R.string.previous_page); next.setText(R.string.next_page);
            prev.setOnClickListener(v->turn(-1));
            next.setOnClickListener(v->turn(1));
            controls.addView(prev,0);
            controls.addView(next);
        }
    }
    private void turn(int delta){
        if(page+delta<0||page+delta>=pages)return;
        int target=page+=delta;
        int ticket=++sequence;
        io.execute(()->render(target,ticket));
    }
    private void play(String name){
        if(closed)return;
        frame.addView(media,new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER));
        if(name.matches(".*\\.(mp3|aac|ogg|flac|wav|m4a|opus)")){
            ImageView note=new ImageView(host);
            note.setImageResource(android.R.drawable.ic_media_play);
            frame.addView(note,new FrameLayout.LayoutParams(130,130,Gravity.CENTER));
        }
        MediaController player=new MediaController(host);
        media.setMediaController(player);
        player.setAnchorView(frame);
        media.setOnErrorListener((mp,what,extra)->{fail();return true;});
        media.setOnPreparedListener(mp->{if(!closed){label.setText(R.string.preview_play);media.start();player.show();}});
        media.setVideoPath(cache.getPath());
    }
}
