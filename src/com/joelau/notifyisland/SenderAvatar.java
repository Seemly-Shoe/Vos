package com.joelau.notifyisland;

import android.app.Notification;
import android.app.Person;
import android.content.Context;
import android.graphics.*;
import android.graphics.drawable.*;
import android.os.Bundle;
import android.os.Parcelable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.RemoteViews;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;

/** Resolve images in SystemUI, where notification URI grants exist. Send bounded pixels,
 * never an app-owned URI or resource id, to the separately running island plugin. */
final class SenderAvatar {
    static final String EXTRA="sender_avatar";
    static final int SIDE=96,MAX_BYTES=64*1024;
    static byte[] extract(Context systemContext,String pkg,Notification notification,OriginProfile profile){
        Bundle extras=notification.extras==null?Bundle.EMPTY:notification.extras;
        Context appContext=systemContext;
        try{appContext=systemContext.createPackageContext(pkg,Context.CONTEXT_RESTRICTED);}catch(Exception ignored){}
        // All three releases can publish MessagingStyle. Only the newest message owns
        // the displayed sender; never borrow an earlier group participant's portrait.
        byte[] portrait=personAvatar(systemContext,appContext,newestPerson(extras));
        if(portrait!=null)return portrait;
        // WeChat's new voice/video call card puts the contact in CallStyle's Person
        // list while the notification title is the app label ("微信"), so the
        // title-matched lookup above skips it. Call cards can also carry the real
        // portrait only inside their custom RemoteViews. Try both before the
        // generic large-icon path, which often resolves to the app logo here.
        if(callNotification(notification,extras)){
            portrait=personAvatar(systemContext,appContext,callPerson(extras));
            if(portrait!=null)return portrait;
            portrait=remoteAvatar(systemContext,notification);
            if(portrait!=null)return portrait;
            portrait=extraPicture(systemContext,appContext,extras);
            if(portrait!=null)return portrait;
        }
        // Legacy QQ/WeChat notifications often expose a large icon instead of a Person.
        // OS5 retains the extras Bitmap path; OS6/7 prefer the public Icon accessor.
        switch(profile){
            case OS5 -> {
                portrait=legacyAvatar(systemContext,appContext,extras);
                if(portrait==null)portrait=iconAvatar(systemContext,appContext,largeIcon(notification));
            }
            case OS6 -> {
                portrait=iconAvatar(systemContext,appContext,largeIcon(notification));
                if(portrait==null)portrait=legacyAvatar(systemContext,appContext,extras);
            }
            case OS7 -> {
                // OS7 still uses Android's Person/Icon contract; no private avatar view ids.
                portrait=iconAvatar(systemContext,appContext,largeIcon(notification));
                if(portrait==null)portrait=legacyAvatar(systemContext,appContext,extras);
            }
            default -> {
                portrait=iconAvatar(systemContext,appContext,largeIcon(notification));
                if(portrait==null)portrait=legacyAvatar(systemContext,appContext,extras);
            }
        }
        // Newer OriginOS/WeChat cards can paint the contact avatar only inside custom
        // RemoteViews, for messages as well as calls. Use the largest real image as a
        // last resort when no standard Person/large-icon field was populated.
        if(portrait==null)portrait=remoteAvatar(systemContext,notification);
        // Some foreground/system call cards only expose the app logo as largeIcon or as the
        // largest image in their template. That is not the contact avatar; leave it null so
        // the call island can fall back to a cached contact avatar instead of showing WeChat's logo.
        if(portrait!=null&&callNotification(notification,extras)
                &&isPackageIcon(systemContext,pkg,portrait))return null;
        return portrait;
    }
    private static Person newestPerson(Bundle extras){
        try{
            Parcelable[] messages=extras.getParcelableArray(Notification.EXTRA_MESSAGES);
            if(messages!=null&&messages.length>0&&messages[messages.length-1] instanceof Bundle last)
                return last.getParcelable("sender_person",Person.class);
            // Single-sender legacy Person metadata is useful only when its name matches
            // the notification title. EXTRA_MESSAGING_PERSON is the current user, not sender.
            CharSequence title=extras.getCharSequence(Notification.EXTRA_TITLE);
            ArrayList<Person> people=extras.getParcelableArrayList(Notification.EXTRA_PEOPLE_LIST,Person.class);
            if(title!=null&&people!=null)for(Person person:people)
                if(person!=null&&person.getName()!=null&&title.toString().contentEquals(person.getName()))return person;
        }catch(RuntimeException ignored){}
        return null;
    }
    private static Person callPerson(Bundle extras){
        try{
            ArrayList<Person> people=extras.getParcelableArrayList(Notification.EXTRA_PEOPLE_LIST,Person.class);
            if(people==null)return null;
            Person fallback=null;
            CharSequence title=extras.getCharSequence(Notification.EXTRA_TITLE);
            for(Person person:people){
                if(person==null||person.getIcon()==null)continue;
                if(person.getName()!=null&&(title==null||!title.toString().contentEquals(person.getName())))
                    return person;
                if(fallback==null)fallback=person;
            }
            return fallback;
        }catch(RuntimeException ignored){return null;}
    }
    private static boolean callNotification(Notification n,Bundle extras){
        if(Notification.CATEGORY_CALL.equals(n.category)||n.fullScreenIntent!=null)return true;
        if(n.actions!=null)for(Notification.Action action:n.actions){
            CharSequence title=action.title;
            if(title!=null&&(title.toString().contains("接听")||title.toString().contains("拒绝")
                    ||title.toString().contains("挂断")))return true;
        }
        for(String key:new String[]{Notification.EXTRA_TITLE,Notification.EXTRA_TEXT,
                Notification.EXTRA_BIG_TEXT,Notification.EXTRA_SUB_TEXT,Notification.EXTRA_INFO_TEXT}){
            CharSequence value=extras.getCharSequence(key);
            if(value==null)continue;
            String text=value.toString();
            if(text.contains("语音通话")||text.contains("视频通话")||text.contains("邀请你")
                    ||text.contains("来电")||text.contains("正在呼叫")||text.contains("通话邀请"))return true;
        }
        return false;
    }
    private static byte[] extraPicture(Context system,Context app,Bundle extras){
        for(String key:new String[]{Notification.EXTRA_PICTURE,Notification.EXTRA_LARGE_ICON_BIG,
                Notification.EXTRA_LARGE_ICON}){
            try{
                Parcelable value=extras.getParcelable(key);
                if(value instanceof Bitmap bitmap)
                    return encode(new BitmapDrawable(system.getResources(),bitmap));
                if(value instanceof Icon icon){
                    byte[] bytes=iconAvatar(system,app,icon);
                    if(bytes!=null)return bytes;
                }
            }catch(RuntimeException ignored){}
        }
        return null;
    }
    /** WeChat's redesigned call card draws the contact photo inside its own RemoteViews. */
    private static byte[] remoteAvatar(Context system,Notification n){
        RemoteViews[] views={n.bigContentView,n.headsUpContentView,n.contentView};
        Bitmap best=null;long bestArea=0;
        for(RemoteViews remote:views){
            if(remote==null)continue;
            try{
                FrameLayout host=new FrameLayout(system);
                View root=remote.apply(system,host);
                Bitmap candidate=largestImage(root);
                if(candidate!=null){
                    long area=(long)candidate.getWidth()*candidate.getHeight();
                    if(area>bestArea){best=candidate;bestArea=area;}
                }
            }catch(Throwable ignored){}
        }
        if(best==null||bestArea<48*48)return null;
        return encode(new BitmapDrawable(system.getResources(),best));
    }
    private static Bitmap largestImage(View view){
        if(view==null)return null;
        Bitmap best=null;long bestArea=0;
        if(view instanceof ImageView image){
            Drawable drawable=image.getDrawable();
            if(drawable instanceof BitmapDrawable bitmapDrawable){
                Bitmap bitmap=bitmapDrawable.getBitmap();
                if(bitmap!=null&&!bitmap.isRecycled()){
                    best=bitmap;bestArea=(long)bitmap.getWidth()*bitmap.getHeight();
                }
            }
        }
        if(view instanceof ViewGroup group){
            for(int i=0;i<group.getChildCount();i++){
                Bitmap child=largestImage(group.getChildAt(i));
                if(child!=null){
                    long area=(long)child.getWidth()*child.getHeight();
                    if(area>bestArea){best=child;bestArea=area;}
                }
            }
        }
        return best;
    }
    private static Icon largeIcon(Notification n){try{return n.getLargeIcon();}catch(RuntimeException ignored){return null;}}
    /** True when the extracted bitmap is effectively the package's own launcher icon. */
    static boolean isPackageIcon(Context system,String pkg,byte[] encoded){
        if(system==null||pkg==null||encoded==null||encoded.length==0)return false;
        Bitmap candidate=null,appBitmap=null;
        try{
            candidate=BitmapFactory.decodeByteArray(encoded,0,encoded.length);
            if(candidate==null)return false;
            Drawable app=system.getPackageManager().getApplicationIcon(pkg);
            if(app==null)return false;
            Drawable copy=app.getConstantState()!=null?app.getConstantState().newDrawable():app;
            byte[] appBytes=encode(copy);
            if(appBytes==null)return false;
            appBitmap=BitmapFactory.decodeByteArray(appBytes,0,appBytes.length);
            if(appBitmap==null)return false;
            int step=6;long diff=0;int samples=0;
            for(int y=0;y<SIDE;y+=step)for(int x=0;x<SIDE;x+=step){
                int a=candidate.getPixel(x,y),b=appBitmap.getPixel(x,y);
                diff+=Math.abs(Color.red(a)-Color.red(b))+Math.abs(Color.green(a)-Color.green(b))
                        +Math.abs(Color.blue(a)-Color.blue(b))+Math.abs(Color.alpha(a)-Color.alpha(b));
                samples+=4;
            }
            return samples>0&&diff/(float)samples<24f;
        }catch(Throwable ignored){return false;}
        finally{
            if(candidate!=null)candidate.recycle();
            if(appBitmap!=null)appBitmap.recycle();
        }
    }
    private static byte[] personAvatar(Context system,Context app,Person person){
        return person==null?null:iconAvatar(system,app,person.getIcon());
    }
    private static byte[] legacyAvatar(Context system,Context app,Bundle extras){
        try{
            Parcelable value=extras.getParcelable(Notification.EXTRA_LARGE_ICON);
            if(value instanceof Bitmap bitmap)return encode(new BitmapDrawable(system.getResources(),bitmap));
            if(value instanceof Icon icon)return iconAvatar(system,app,icon);
        }catch(RuntimeException ignored){}
        return null;
    }
    private static byte[] iconAvatar(Context system,Context app,Icon icon){
        if(icon==null)return null;
        // Resolve resource icons against the source application and URI icons with the
        // listener's identity. Either failure must leave notification delivery working.
        for(Context context:new Context[]{icon.getType()==Icon.TYPE_RESOURCE?app:system,app}){
            try{byte[] bytes=encode(icon.loadDrawable(context));if(bytes!=null)return bytes;}
            catch(RuntimeException ignored){}
        }
        return null;
    }
    private static byte[] encode(Drawable drawable){
        if(drawable==null)return null;
        int width=drawable.getIntrinsicWidth(),height=drawable.getIntrinsicHeight();
        if(width<=0||height<=0)return null;
        Bitmap tile=Bitmap.createBitmap(SIDE,SIDE,Bitmap.Config.ARGB_8888);
        Rect previous=new Rect(drawable.getBounds());
        try{
            float scale=Math.max((float)SIDE/width,(float)SIDE/height);
            int w=Math.round(width*scale),h=Math.round(height*scale);
            drawable.setBounds((SIDE-w)/2,(SIDE-h)/2,(SIDE+w)/2,(SIDE+h)/2);
            drawable.draw(new Canvas(tile));
            ByteArrayOutputStream out=new ByteArrayOutputStream();
            if(!tile.compress(Bitmap.CompressFormat.PNG,100,out)||out.size()>MAX_BYTES)return null;
            return out.toByteArray();
        }finally{drawable.setBounds(previous);tile.recycle();}
    }
    static Bitmap decode(byte[] bytes){
        if(bytes==null||bytes.length==0||bytes.length>MAX_BYTES)return null;
        try{
            BitmapFactory.Options bounds=new BitmapFactory.Options();bounds.inJustDecodeBounds=true;
            BitmapFactory.decodeByteArray(bytes,0,bytes.length,bounds);
            if(bounds.outWidth<=0||bounds.outHeight<=0||bounds.outWidth>SIDE||bounds.outHeight>SIDE)return null;
            return BitmapFactory.decodeByteArray(bytes,0,bytes.length);
        }catch(RuntimeException ignored){return null;}
    }
}
