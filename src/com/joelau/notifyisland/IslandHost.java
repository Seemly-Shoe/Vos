package com.joelau.notifyisland;
import android.app.*;
import android.content.*;
import android.os.*;
import java.util.*;

final class IslandHost {
    final ModuleMain module; final SharedPreferences prefs;
    final CallWatcher calls=new CallWatcher(this);
    final Handler main=new Handler(Looper.getMainLooper());
    final EntryStore<Intent> store=new EntryStore<>();
    private final ClassLoader loader;
    private Context context; private NativeIsland nativeIsland;
    /** SystemUI's remote settings are read-only; pickup state lives in a writable local file. */
    private SharedPreferences pickupPrefs;
    private String visibleKey; private boolean failed; private long alarmVersion;
    private boolean launchingSmall;
    private String pickupKey; private EntryStore.Entry<Intent> pickupEntry;
    private long pickupExpireAt; private long pickupSeq; private PendingIntent pickupClick;
    /** Notification-keyed downloads from selected apps; the newest visible one replaces messages. */
    private static final class DownloadTask {
        final String key,pkg,title,label,targetPkg;
        final int progress,max,user; final boolean indeterminate;
        final android.app.PendingIntent click; final long postTime;
        DownloadTask(String key,String pkg,String title,String label,String targetPkg,int progress,int max,
                boolean indeterminate,android.app.PendingIntent click,int user,long postTime){
            this.key=key;this.pkg=pkg;this.title=title;this.label=label;this.targetPkg=targetPkg;this.progress=progress;this.max=max;
            this.indeterminate=indeterminate;this.click=click;this.user=user;this.postTime=postTime;
        }
        int percent(){return DownloadStatus.percent(progress,max,indeterminate);}
        String percentText(){return indeterminate?"下载中":percent()+"%";}
    }
    private final LinkedHashMap<String,DownloadTask> downloads=new LinkedHashMap<>();
    // A downloading notification can briefly drop out of the active list between progress
    // updates. Removing the island on that single miss makes the native window tear down and
    // recreate mid-expansion, leaving it stuck at cutout size until another window transition.
    // Keep the island for a short grace period and cancel the removal if the same key returns.
    private static final long DOWNLOAD_REMOVE_GRACE_MS=2500L;
    private final java.util.Map<String,Runnable> pendingDownloadRemovals=new java.util.HashMap<>();
    // The native island controller needs a quiet gap after deleting an island before it can
    // build content for the next one; a notify sent in the same burst leaves the new pill with
    // 0-wide content views (cutout-sized) until a window transition. Never show a download
    // island until the previous native removal has had time to settle.
    private static final long NATIVE_SHOW_SETTLE_MS=500L;
    private Runnable pendingDownloadShow;
    private String downloadVisibleKey,downloadDismissedKey;
    private EntryStore.Entry<Intent> downloadEntry;
    private long downloadSeq;
    private String downloadStyleApplied="ring";
    private final SharedPreferences.OnSharedPreferenceChangeListener settings=(p,k)->main.post(this::settingsChanged);
    IslandHost(ModuleMain m,SharedPreferences p,ClassLoader cl){module=m;prefs=p;loader=cl;}
    boolean available(){return nativeIsland!=null&&!failed;}
    void attach(Service service){
        if(context!=null)return;context=service.getApplicationContext();
        pickupPrefs=context.getSharedPreferences("pickup_state",Context.MODE_PRIVATE);
        try{nativeIsland=new NativeIsland(this,loader,context);nativeIsland.install();}
        catch(Throwable t){failed=true;module.error("Native island capability mismatch",t);}
        Wire.register(context,new BroadcastReceiver(){public void onReceive(Context c,Intent i){
            Wire.pong(c,i,prefs,"island",failed?"当前系统接口不匹配，已安全停用":"原子岛显示服务已连接 · "+OriginProfile.current());
        }},Wire.PING,null);
        if(failed)return;
        Wire.register(context,new BroadcastReceiver(){public void onReceive(Context c,Intent i){
            String pkg=i.getStringExtra("package");
            if(pkg==null)return;
            calls.peer(pkg,i.getStringExtra("name"),i.getByteArrayExtra("avatar"));
        }},Wire.PEER_REPLY,null);
        Wire.register(context,new BroadcastReceiver(){public void onReceive(Context c,Intent i){
            String op=i.getStringExtra("op");
            if(!"reload".equals(op)&&!"apply".equals(op))return;
            try{
                String left=i.getStringExtra("left"),right=i.getStringExtra("right");
                android.content.SharedPreferences.Editor editor=prefs.edit();
                if(i.hasExtra("custom_bg"))editor.putBoolean("custom_bg",i.getBooleanExtra("custom_bg",false));
                if(i.hasExtra("wide_width"))editor.putInt("wide_width",MessageViews.clampFixedWidth(i.getIntExtra("wide_width",MessageViews.DEFAULT_FIXED_WIDTH)));
                if(left!=null||right!=null){
                    if(left!=null)editor.putString(MessageDisplay.LEFT_PREF,left);
                    if(right!=null)editor.putString(MessageDisplay.RIGHT_PREF,right);
                }
                editor.apply();
                module.info("Settings "+op+" requested");
                if(nativeIsland!=null)nativeIsland.refreshAppearance();
                EntryStore.Entry<Intent> current=store.active();
                if(current==null){hide();return;}
                if("apply".equals(op)){
                    // 岛正显示时才重建；否则新样式随下一封通知自然生效，不主动弹岛。
                    if(visibleKey==null)return;
                    hide();
                }
                show(current);
            }
            catch(Throwable t){module.error("Reload island",t);}
        }},Wire.RELOAD,null);
        Wire.register(context,new BroadcastReceiver(){public void onReceive(Context c,Intent i){
            if(!prefs.getString("bridge_token","").equals(i.getStringExtra("token")))return;
            pickup(i);
        }},Wire.PICKUP,null);
        Wire.register(context,new BroadcastReceiver(){public void onReceive(Context c,Intent i){
            String pickupOp=i.getStringExtra("op");
            if("pickup".equals(pickupOp)||"pickup_remove".equals(pickupOp)){pickup(i);return;}
            if("diagnose_icon".equals(i.getStringExtra("op"))){nativeIsland.dumpIconDiagnostics();return;}
            if("dump_tree".equals(i.getStringExtra("op"))){nativeIsland.dumpTree();return;}
            if("dump_prefs".equals(i.getStringExtra("op"))){
                StringBuilder sb=new StringBuilder("Prefs: ");
                for(java.util.Map.Entry<String,?> e:prefs.getAll().entrySet())sb.append(e.getKey()).append("=").append(e.getValue()).append("; ");
                module.info(sb.toString());return;
            }
            if("probe".equals(i.getStringExtra("op"))){
                c.sendBroadcast(new Intent(Wire.ACK).setPackage(Wire.SYSUI).putExtra("ready",available()));return;
            }
            try{receive(i);}catch(Throwable t){fail(t);}
            if(i.hasExtra("delivery"))c.sendBroadcast(new Intent(Wire.ACK).setPackage(Wire.SYSUI).addFlags(Intent.FLAG_RECEIVER_FOREGROUND).putExtra("ready",available()).putExtra("key",i.getStringExtra("key")).putExtra("delivery",i.getLongExtra("delivery",-1)));
        }},Wire.EVENT,Wire.PRIVILEGED_SENDER);
        prefs.registerOnSharedPreferenceChangeListener(settings);
        module.info("Native island adapter ready");
        calls.start();
        restorePickup();
    }
    /** A pickup code came from any app or SMS notification, outside the message scope. */
    private void pickup(Intent i){
        String code=i.getStringExtra("pickup_code");
        if(code==null||code.isBlank())return;
        code=code.trim().toUpperCase(java.util.Locale.ROOT);
        if("pickup_remove".equals(i.getStringExtra("op"))){
            if(code.equals(pickupPrefs.getString("code","")))clearPickup();
            return;
        }
        if(!prefs.getBoolean("enabled",true)||!prefs.getBoolean("pickup_code",true))return;
        long post=i.getLongExtra("pickup_time",0L);
        if(post>0&&System.currentTimeMillis()-post>PickupCodes.TTL_MS)return;
        String station=i.getStringExtra("pickup_station");
        String label=i.getStringExtra("label");
        String courier=i.getStringExtra("pickup_courier");
        String pkg=i.getStringExtra("package");
        if(pkg==null||pkg.isBlank())return;
        PendingIntent click=i.getParcelableExtra("click");
        String key=PickupCodes.keyFor(code,station);
        if(pickupKey!=null&&!pickupKey.equals(key)){try{nativeIsland.remove(pickupKey);}catch(Throwable t){module.error("Remove old pickup",t);}}
        Intent payload=new Intent();
        payload.putExtra("title",station==null||station.isBlank()
                ?(PickupCodes.WAITING.equals(code)?"待取件":"取件码"):station);
        payload.putExtra("body",code);
        payload.putExtra("pickup_code",code);
        payload.putExtra("pickup_station",station);
        payload.putExtra("pickup_courier",courier);
        payload.putExtra("label",label);
        payload.putExtra("click",click);
        pickupEntry=new EntryStore.Entry<>(key,pkg,"pickup:"+code,code,0,payload,++pickupSeq,SystemClock.elapsedRealtime(),false);
        pickupKey=key;pickupClick=click;
        pickupExpireAt=System.currentTimeMillis()+PickupCodes.TTL_MS;
        pickupPrefs.edit().putString("code",code).putString("station",station==null?"":station)
                .putString("label",label==null?"":label).putString("pkg",pkg)
                .putString("courier",courier==null?"":courier).putLong("expire_at",pickupExpireAt).apply();
        try{nativeIsland.show(pickupEntry,0);}catch(Throwable t){module.error("Show pickup island",t);}
        module.info("Pickup island code="+code+" station="+station+" pkg="+pkg);
        schedulePickup();
    }
    private void schedulePickup(){
        long code=pickupSeq;
        long delay=Math.max(1000L,pickupExpireAt-System.currentTimeMillis());
        main.postDelayed(()->{if(code==pickupSeq&&pickupExpireAt>0&&System.currentTimeMillis()>=pickupExpireAt)clearPickup();},delay);
    }
    boolean hasPickup(){return pickupEntry!=null&&pickupKey!=null;}
    void clearPickup(){
        if(pickupKey!=null){try{nativeIsland.remove(pickupKey);}catch(Throwable t){module.error("Remove pickup",t);}}
        pickupKey=null;pickupEntry=null;pickupExpireAt=0;pickupClick=null;pickupSeq++;
        pickupPrefs.edit().remove("code").remove("station").remove("label")
                .remove("pkg").remove("courier").remove("expire_at").apply();
        module.info("Pickup island cleared");
        restoreLowPriorityIsland();
    }
    EntryStore.Entry<Intent> entryForId(String id){
        if(id==null)return null;
        String key=id.startsWith(Wire.PREFIX)?id.substring(Wire.PREFIX.length()):id;
        if(downloadVisibleKey!=null&&downloadEntry!=null&&key.equals(downloadVisibleKey))return downloadEntry;
        if(pickupEntry!=null&&key.equals(pickupKey))return pickupEntry;
        return store.get(key);
    }
    private void restorePickup(){
        try{
            String code=pickupPrefs.getString("code","");
            if(code.isEmpty())return;
            long expire=pickupPrefs.getLong("expire_at",0L);
            if(expire<=System.currentTimeMillis()){clearPickup();return;}
            String station=pickupPrefs.getString("station","");
            String label=pickupPrefs.getString("label","");
            String pkg=pickupPrefs.getString("pkg","");
            String courier=pickupPrefs.getString("courier","");
            if(pkg.isEmpty())return;
            Intent payload=new Intent().putExtra("title",station.isEmpty()?"取件码":station)
                    .putExtra("body",code).putExtra("pickup_code",code).putExtra("pickup_station",station)
                    .putExtra("pickup_courier",courier).putExtra("label",label);
            PendingIntent click=null;
            try{
                Intent launch=context.getPackageManager().getLaunchIntentForPackage(pkg);
                if(launch!=null){launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);click=PendingIntent.getActivity(context,0,launch,PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);}
            }catch(Throwable ignored){}
            payload.putExtra("click",click);
            String key=PickupCodes.keyFor(code,station);
            pickupEntry=new EntryStore.Entry<>(key,pkg,"pickup:"+code,code,0,payload,++pickupSeq,SystemClock.elapsedRealtime(),false);
            pickupKey=key;pickupExpireAt=expire;pickupClick=click;
            nativeIsland.show(pickupEntry,0);
            schedulePickup();
            module.info("Pickup island restored code="+code);
        }catch(Throwable t){module.error("Restore pickup island",t);}
    }
    private void receive(Intent i)throws Exception{
        if(failed)return;
        String key=i.getStringExtra("key");if(key==null||key.length()>1024)return;
        if("remove".equals(i.getStringExtra("op"))){
            if(downloads.containsKey(key)||key.equals(downloadVisibleKey)||key.equals(downloadDismissedKey)){
                Runnable old=pendingDownloadRemovals.remove(key);
                if(old!=null)main.removeCallbacks(old);
                Runnable removal=new Runnable(){public void run(){
                    pendingDownloadRemovals.remove(key);
                    removeDownloadNow(key);
                }};
                pendingDownloadRemovals.put(key,removal);
                main.postDelayed(removal,DOWNLOAD_REMOVE_GRACE_MS);
                return;
            }
            EntryStore.Entry<Intent> gone=store.get(key);
            if(store.remove(key))hide();
            // The call notification went away: a ringing call that never reached the audio path
            // has to disappear with it instead of lingering on the island.
            if(gone!=null&&gone.call)calls.onCallNoticeRemoved(gone.pkg);
            return;
        }
        String pkg=i.getStringExtra("package");
        if(!prefs.getBoolean("enabled",true))return;
        boolean call=i.getIntExtra("call",0)!=0;
        // A call notification may come from a package outside the message scope: it only feeds the
        // call island, which filters by the same 「选择应用」 list inside CallWatcher.accepted().
        if(!call&&!prefs.getStringSet("scope_packages",Wire.DEFAULTS).contains(pkg))return;
        if(i.getIntExtra("download",0)!=0){
            if(prefs.getBoolean("download_island",true))onDownloadPosted(i);
            return;
        }
        // The same notification stopped being an active download (finished, paused or replaced):
        // drop its progress island before the ordinary completed message is handled.
        boolean downloadVisible=key.equals(downloadVisibleKey);
        if(downloads.remove(key)!=null||key.equals(downloadDismissedKey)){
            if(key.equals(downloadDismissedKey))downloadDismissedKey=null;
            if(downloadVisible){
                try{nativeIsland.remove(key);}catch(Throwable t){module.error("Remove finished download island",t);}
                downloadVisibleKey=null;downloadEntry=null;
            }
        }
        EntryStore.Entry<Intent> old=store.get(key);
        EntryStore.Entry<Intent> e=store.post(key,pkg,i.getStringExtra("conversation"),i.getStringExtra("fingerprint"),
                i.getIntExtra("number",1),i,SystemClock.elapsedRealtime(),call);
        if(e==null&&old!=null&&!Arrays.equals(old.payload.getByteArrayExtra(SenderAvatar.EXTRA),i.getByteArrayExtra(SenderAvatar.EXTRA))){
            EntryStore.Entry<Intent> refreshed=store.refresh(key,i);
            if(!call&&store.active()==refreshed)e=refreshed;
        }
        // Keep the latest contact face in memory even after the chat notification is cleared
        // (for example when WeChat is opened before an incoming call).
        if(!call){
            byte[] portrait=i.getByteArrayExtra(SenderAvatar.EXTRA);
            if(portrait!=null)calls.rememberAvatar(pkg,i.getStringExtra("title"),i.getStringExtra("body"),
                    i.getStringExtra("alt"),portrait);
        }
        // A VoIP call notification is captured only so the call island can read its peer name,
        // portrait and phase; it must not appear as a second message pill or a badge.
        if(call){
            calls.onCallNotice(pkg,i.getStringExtra("title"),i.getStringExtra("body"),
                    i.getStringExtra("alt"),i.getByteArrayExtra(SenderAvatar.EXTRA),
                    i.getIntExtra("call_fullscreen",0)!=0);
            return;
        }
        if(e==null){
            if(downloadVisible)restoreAfterDownload();
            return;
        }
        show(e);
    }
    private void removeDownloadNow(String key){
        DownloadTask goneDownload=downloads.remove(key);
        boolean downloadKey=key.equals(downloadDismissedKey);
        if(downloadKey)downloadDismissedKey=null;
        if(key.equals(downloadVisibleKey)){
            try{nativeIsland.remove(key);}catch(Throwable t){module.error("Remove download island",t);}
            downloadVisibleKey=null;downloadEntry=null;
            restoreAfterDownload();
        }
    }
    private void onDownloadPosted(Intent i){
        String key=i.getStringExtra("key"),pkg=i.getStringExtra("package");
        if(key==null||key.length()>1024||pkg==null)return;
        Runnable pendingRemoval=pendingDownloadRemovals.remove(key);
        if(pendingRemoval!=null)main.removeCallbacks(pendingRemoval);
        String title=i.getStringExtra("title");if(title==null||title.isEmpty())title=i.getStringExtra("label");
        if(title==null)title="";
        String label=i.getStringExtra("label");if(label==null||label.isEmpty())label=pkg;
        String targetLabel=i.getStringExtra("download_label");if(targetLabel!=null&&!targetLabel.isEmpty())label=targetLabel;
        String targetPkg=i.getStringExtra("download_pkg");
        boolean fresh=!downloads.containsKey(key);
        DownloadTask old=downloads.get(key);
        DownloadTask task=new DownloadTask(key,pkg,title,label,targetPkg,i.getIntExtra("progress",0),i.getIntExtra("progress_max",0),
                i.getBooleanExtra("progress_indeterminate",false),i.getParcelableExtra("click"),i.getIntExtra("user",0),i.getLongExtra("postTime",0L));
        downloads.put(key,task);
                if(key.equals(downloadDismissedKey))return;
        if(downloadVisibleKey==null){showDownload(task);return;}
        if(downloadVisibleKey.equals(key)){
            // A later progress tick may bring the real filename/target app; rebuild then.
            if(old==null||!java.util.Objects.equals(old.label,task.label)||!java.util.Objects.equals(old.targetPkg,task.targetPkg))showDownload(task);
            else nativeIsland.updateDownloadProgress(task.percent(),task.indeterminate);
            return;
        }
        // A second download starting takes over; mere progress ticks of a background download
        // must not make two simultaneous transfers fight over the island.
        if(fresh)showDownload(task);
    }
    private void showDownload(DownloadTask task){
                try{
            if(visibleKey!=null){try{nativeIsland.remove(visibleKey);}catch(Throwable t){module.error("Remove message for download",t);}visibleKey=null;}
            ++alarmVersion;
            Intent payload=new Intent();
            payload.putExtra("title",task.title).putExtra("body",task.title).putExtra("label",task.label)
                    .putExtra("download",1).putExtra("progress",task.progress).putExtra("progress_max",task.max)
                    .putExtra("progress_indeterminate",task.indeterminate).putExtra("postTime",task.postTime)
                    .putExtra("user",task.user);
            if(task.targetPkg!=null&&!task.targetPkg.isEmpty())payload.putExtra("download_pkg",task.targetPkg);
            if(task.click!=null)payload.putExtra("click",task.click);
            long generation=++downloadSeq;
            EntryStore.Entry<Intent> entry=new EntryStore.Entry<>(task.key,task.pkg,"download:"+task.key,
                    "download:"+generation,0,payload,generation,SystemClock.elapsedRealtime(),false);
            downloadVisibleKey=task.key;downloadEntry=entry;
            downloadStyleApplied=prefs.getString("download_style","ring");
            if(pendingDownloadShow!=null){main.removeCallbacks(pendingDownloadShow);pendingDownloadShow=null;}
            long wait=nativeIsland==null?0L:Math.max(0L,NATIVE_SHOW_SETTLE_MS-nativeIsland.quietSinceRemove());
            Runnable show=()->{
                pendingDownloadShow=null;
                if(downloadEntry!=entry||!task.key.equals(downloadVisibleKey))return;
                try{
                    DownloadTask latest=downloads.get(task.key);
                    if(latest!=null){
                        entry.payload.putExtra("progress",latest.progress).putExtra("progress_max",latest.max)
                                .putExtra("progress_indeterminate",latest.indeterminate);
                    }
                    nativeIsland.show(entry,0);
                }catch(Throwable t){module.error("Show download island",t);}
            };
            if(wait>0L){pendingDownloadShow=show;main.postDelayed(show,wait);}
            else show.run();
            module.info("Download island pkg="+task.pkg+" progress="+task.percentText()+" title=\""+task.title+"\" wait="+wait);
        }catch(Throwable t){module.error("Show download island",t);}
    }
    /** Download ended/removed: show the next active download, else return to the paused message. */
    private void restoreAfterDownload(){
        downloadVisibleKey=null;downloadEntry=null;
        if(!downloads.isEmpty()){
            DownloadTask next=null;
            for(DownloadTask task:downloads.values())next=task;
            if(next!=null&&!next.key.equals(downloadDismissedKey)){showDownload(next);return;}
        }
        EntryStore.Entry<Intent> active=store.active();
        if(active!=null){try{show(active);}catch(Throwable t){fail(t);}return;}
        // No transient message is waiting: bring the persistent call/pickup island back from
        // the side ball into the main capsule (charging restores itself through its own hook).
        restoreLowPriorityIsland();
    }
    /** Called after a persistent low-priority island (call/pickup) is removed. */
    void onLowPriorityIslandRemoved(String key){restoreLowPriorityIsland();}
    /**
     * Transient download/message islands always outrank persistent call, pickup and charging
     * islands. Once no transient island owns the main slot, put the remaining persistent module
     * island back where it was: keep a low island that is already main untouched, otherwise
     * re-assert call first and pickup second (the native rank is call/pickup 3, charging 9).
     */
    private void restoreLowPriorityIsland(){
        if(failed||nativeIsland==null||!prefs.getBoolean("enabled",true))return;
        if(downloadVisibleKey!=null||visibleKey!=null)return;
        try{
            String main=nativeIsland.mainIslandKey();
            if(("call".equals(main)&&nativeIsland.callIslandActive())
                    ||(pickupKey!=null&&pickupKey.equals(main)))return;
            if(nativeIsland.callIslandActive()){nativeIsland.restoreCallIsland();return;}
            if(pickupEntry!=null&&pickupKey!=null)nativeIsland.show(pickupEntry,0);
        }catch(Throwable t){module.error("Restore lower-priority island",t);}
    }
    void launchDownload(EntryStore.Entry<Intent> e){
        android.app.PendingIntent pi=e.payload.getParcelableExtra("click");
        if(pi==null){android.widget.Toast.makeText(context,"此下载通知没有可打开的入口",android.widget.Toast.LENGTH_SHORT).show();return;}
        try{nativeIsland.launch(pi,false);}
        catch(Throwable t){module.error("Open download notification",t);}
    }
    private void show(EntryStore.Entry<Intent> e)throws Exception{
        // A live download owns the island; arriving messages wait in the store and appear after it.
        if(downloadVisibleKey!=null){++alarmVersion;return;}
        if(visibleKey!=null&&!visibleKey.equals(e.key))nativeIsland.remove(visibleKey);
        nativeIsland.show(e,store.unread(e.pkg));visibleKey=e.key;schedule(e);
    }
    /** Pickup stays pinned; an ordinary message yields to it and keeps its normal timeout. */
    private boolean keepPermanent(EntryStore.Entry<Intent> e){
        if(!prefs.getBoolean("permanent",false))return false;
        return !hasPickup()||PickupCodes.isPickupKey(e.key);
    }
    private void schedule(EntryStore.Entry<Intent> e){
        long alarm=++alarmVersion;
        // While a pickup is pinned, ordinary messages keep their normal timeout even if the
        // global "messages stay" switch is on: the pickup must return to the main slot.
        if(keepPermanent(e))return;
        long delay=Math.max(0,e.receivedAt+Math.max(3,Math.min(30,prefs.getInt("show_seconds",8)))*1000L-SystemClock.elapsedRealtime());
        main.postDelayed(()->{
            if(alarm==alarmVersion&&!keepPermanent(e)&&store.expire(e.key,e.generation))hide();
        },delay);
    }
    void hold(EntryStore.Entry<Intent> e){
        long alarm=++alarmVersion;
        if(keepPermanent(e))return;
        main.postDelayed(()->{if(alarm==alarmVersion&&!keepPermanent(e)&&store.expire(e.key,e.generation))hide();},120000L);
    }
    /**
     * Re-arm the ordinary auto-hide with a fresh full window. Used when the expanded card folds
     * back into the small pill: the long hold that kept the card open must not outlive it, which
     * used to leave the small island sitting on screen for two minutes.
     */
    void rearm(EntryStore.Entry<Intent> e){
        if(e!=null&&PickupCodes.isPickupKey(e.key))return;
        long alarm=++alarmVersion;
        if(keepPermanent(e))return;
        long delay=Math.max(3,Math.min(30,prefs.getInt("show_seconds",8)))*1000L;
        main.postDelayed(()->{
            if(alarm==alarmVersion&&!keepPermanent(e)&&store.expire(e.key,e.generation))hide();
        },delay);
    }
    private void settingsChanged(){
        if(failed)return;
        if(nativeIsland!=null)nativeIsland.refreshAppearance();
        if(!prefs.getBoolean("enabled",true)){downloads.clear();downloadVisibleKey=null;downloadDismissedKey=null;store.clear();hide();clearPickup();return;}
        if(!prefs.getBoolean("pickup_code",true))clearPickup();
        Set<String> scope=prefs.getStringSet("scope_packages",Wire.DEFAULTS);
        boolean downloadOff=!prefs.getBoolean("download_island",true);
        boolean removedDownload=downloadOff;
        if(downloadOff){downloads.clear();downloadDismissedKey=null;}
        else{
            Iterator<Map.Entry<String,DownloadTask>> iterator=downloads.entrySet().iterator();
            while(iterator.hasNext()){
                DownloadTask task=iterator.next().getValue();
                if(scope.contains(task.pkg))continue;
                iterator.remove();
                if(task.key.equals(downloadDismissedKey))downloadDismissedKey=null;
                if(task.key.equals(downloadVisibleKey))removedDownload=true;
            }
        }
        if(removedDownload&&downloadVisibleKey!=null){
            try{nativeIsland.remove(downloadVisibleKey);}catch(Throwable t){module.error("Remove download after settings change",t);}
            downloadVisibleKey=null;downloadEntry=null;
        }
        store.filter(scope);
        String styleNow=prefs.getString("download_style","ring");
        if(downloadVisibleKey!=null&&!styleNow.equals(downloadStyleApplied)){
            DownloadTask current=downloads.get(downloadVisibleKey);
            if(current!=null){
                try{nativeIsland.remove(downloadVisibleKey);}catch(Throwable t){module.error("Refresh download island",t);}
                downloadVisibleKey=null;downloadEntry=null;
                showDownload(current);return;
            }
        }
        if(downloadVisibleKey==null&&!downloads.isEmpty()){
            DownloadTask next=null;for(DownloadTask task:downloads.values())next=task;
            if(next!=null&&!next.key.equals(downloadDismissedKey)){showDownload(next);return;}
        }
        EntryStore.Entry<Intent> e=store.active();
        if(e==null)hide();else try{show(e);}catch(Throwable t){fail(t);}
    }
    void hide(){
        ++alarmVersion;
        if(downloadVisibleKey!=null){
            try{nativeIsland.remove(downloadVisibleKey);}catch(Throwable t){module.error("Remove download island",t);}
            downloadVisibleKey=null;downloadEntry=null;
        }
        if(nativeIsland!=null){
            try{nativeIsland.resetCardMotion();}catch(Throwable t){module.error("Reset card motion",t);}
            try{nativeIsland.clearCapsuleBackgrounds();}catch(Throwable t){module.error("Clear capsule",t);}
        }
        if(visibleKey!=null){try{nativeIsland.remove(visibleKey);}catch(Throwable t){module.error("Remove island",t);}visibleKey=null;}
        // The transient island that owned the main slot is gone: return call/pickup to the
        // main capsule (or leave whichever low-priority island is already there untouched).
        restoreLowPriorityIsland();
    }
    /**
     * A tap on the call pill should land on the app's live call page, including when the call
     * runs in a floating window. The call notification's own intent is the most faithful route;
     * when the app has withdrawn it, raising the task that holds the call is the next best thing.
     */
    void openCall(String pkg){
        PendingIntent pi=null;
        try{
            EntryStore.Entry<Intent> e=store.latestCall(pkg);
            if(e!=null)pi=e.payload.getParcelableExtra("click");
        }catch(Throwable t){module.error("Read call intent",t);}
        module.info("Call tap pkg="+pkg+" noticeIntent="+(pi!=null));
        if(pi!=null)try{
            nativeIsland.launch(pi,false);
            module.info("Call tap through the call notification");
            return;
        }catch(Throwable t){module.error("Call tap intent",t);}
        if(bringCallTaskToFront(pkg))return;
        try{
            Intent launch=context.getPackageManager().getLaunchIntentForPackage(pkg);
            if(launch!=null){
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(launch);
                module.info("Call tap opened the app");
            }
        }catch(Throwable t){module.error("Call tap launch",t);}
    }

    /** REAL_GET_TASKS and REORDER_TASKS are granted to the island service, so this works. */
    private boolean bringCallTaskToFront(String pkg){
        try{
            ActivityManager am=(ActivityManager)context.getSystemService(Context.ACTIVITY_SERVICE);
            if(am==null)return false;
            java.util.List<ActivityManager.RunningTaskInfo> tasks=am.getRunningTasks(20);
            if(tasks==null)return false;
            for(ActivityManager.RunningTaskInfo task:tasks){
                android.content.ComponentName top=task.topActivity;
                if(top==null||!pkg.equals(top.getPackageName()))continue;
                java.lang.reflect.Method move=ActivityManager.class.getMethod("moveTaskToFront",int.class,int.class);
                move.invoke(am,task.id,0);
                module.info("Call tap raised task "+task.id+" top="+top.flattenToShortString());
                return true;
            }
            module.info("Call tap found no task for "+pkg+" among "+tasks.size());
        }catch(Throwable t){module.error("Raise call task",t);}
        return false;
    }

    void launch(EntryStore.Entry<Intent> e,boolean small){
        if(small){launchSmall(e);return;}
        PendingIntent pi=e.payload.getParcelableExtra("click");
        if(pi==null){android.widget.Toast.makeText(context,"此通知没有可打开的入口",android.widget.Toast.LENGTH_SHORT).show();return;}
        try{
            nativeIsland.launch(pi,small); // native SystemUI route handles keyguard and background launch privileges
            dismiss(e.key);
        }catch(Throwable t){module.error("Open notification",t);android.widget.Toast.makeText(context,small?"当前应用不支持小窗":"打开失败",android.widget.Toast.LENGTH_SHORT).show();}
    }
    private boolean current(EntryStore.Entry<Intent> e){
        EntryStore.Entry<Intent> active=store.active();
        return available()&&prefs.getBoolean("enabled",true)&&active!=null&&active.generation==e.generation&&active.key.equals(e.key);
    }
    private void launchSmall(EntryStore.Entry<Intent> e){
        final boolean direct=nativeIsland.consumeDirectSmall();
        if(launchingSmall||!current(e))return;
        final Intent request;
        try{request=nativeIsland.smallWindowRequest(e);}
        catch(Throwable t){nativeIsland.returnCardMotion();smallFailure(t);return;}
        launchingSmall=true;
        // Own this exact visual transaction: a late watchdog must never reset a replacement card.
        CardMotion baseMotion=direct?null:nativeIsland.currentCardMotion();
        final CardMotion motion=baseMotion!=null?baseMotion:nativeIsland.currentRowMotion();
        final boolean[] waiting={true};
        final boolean[] accepted={false},error={false};
        try{nativeIsland.animateSmallWindow(motion,()->{
                if(!waiting[0]||!current(e)||error[0])return;
                try{
                    nativeIsland.beginCardHandoff(motion,e.key);
                    nativeIsland.startSmallWindow(request);accepted[0]=true;
                    module.info("Native multiwindow handoff overlaps card transition");
                }catch(Throwable t){nativeIsland.abortCardHandoff(motion,e.key);error[0]=true;smallFailure(t);}
            },()->{
                if(!waiting[0])return;waiting[0]=false;launchingSmall=false;
                if(accepted[0]){
                    // The original UP has finished and the native task has already been requested.
                    // Remove the island even if the application changed focus during its transition.
                    if(current(e)){
                        try{nativeIsland.finishCardHandoff(motion,e.key,()->dismiss(e.key));}catch(Throwable t){nativeIsland.abortCardHandoff(motion,e.key);if(motion!=null)motion.reset();module.error("Finish card handoff",t);}
                    }else if(motion!=null)motion.reset();
                }else{
                    if(motion!=null)motion.reset();
                    if(current(e))try{show(e);hold(e);}catch(Throwable t){fail(t);}
                }
            });
        }catch(Throwable t){waiting[0]=false;if(motion!=null)motion.reset();launchingSmall=false;smallFailure(t);return;}
        // Notification replacement or native view detachment may cancel the visual transition.
        main.postDelayed(()->{
            if(!waiting[0])return;waiting[0]=false;
            if(accepted[0]&&current(e)){
                try{nativeIsland.finishCardHandoff(motion,e.key,()->dismiss(e.key));}catch(Throwable t){nativeIsland.abortCardHandoff(motion,e.key);if(motion!=null)motion.reset();module.error("Handoff cleanup",t);}
            }else if(motion!=null)motion.reset();
            launchingSmall=false;
        },2200);
    }
    private void smallFailure(Throwable t){
        module.error("Native multiwindow handoff failed",t);
        android.widget.Toast.makeText(context,"暂时无法打开小窗，请点击卡片进入应用",android.widget.Toast.LENGTH_SHORT).show();
    }
    Context context(){return context;}
    NativeIsland island(){return nativeIsland;}
    void callSwipeAway(){calls.dismissed();}
    void dismiss(String key){store.dismissConversation(key);hide();}
    void swipedAway(EntryStore.Entry<Intent> entry){
        if(entry!=null&&PickupCodes.isPickupKey(entry.key)){clearPickup();return;}
        if(entry!=null&&downloadVisibleKey!=null&&downloadVisibleKey.equals(entry.key)){
            // Swiping the progress pill away hides it until the notification changes/disappears.
            downloadDismissedKey=entry.key;downloadVisibleKey=null;downloadEntry=null;
            restoreAfterDownload();
            module.info("Download island dismissed by native swipe");
            return;
        }
        // Native controller owns the dismissal animation. Only expire this generation;
        // keep fingerprints and unread counts, and never cancel the notification.
        if(entry!=null&&Objects.equals(visibleKey,entry.key)&&store.expire(entry.key,entry.generation)){
            ++alarmVersion;visibleKey=null;
            restoreLowPriorityIsland();
            module.info("Island dismissed by native swipe");
        }
    }
    void close(EntryStore.Entry<Intent> e){
        context.sendBroadcast(new Intent(Wire.COMMAND).setPackage(Wire.SYSUI).putExtra("op","cancel").putExtra("key",e.key));
        store.remove(e.key);hide();
    }
    private void fail(Throwable t){failed=true;hide();store.clear();module.error("Adapter disabled after failure",t);}
    void renderFailed(Throwable t){main.post(()->fail(t));}
}

