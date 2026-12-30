package com.joelau.notifyisland;
import android.app.Notification;
import android.os.Bundle;

/**
 * Progress bar state read from a notification's standard progress extras.
 * A notification only counts as "downloading" while it reports an active,
 * unfinished progress bar: indeterminate, or 0 <= progress < max.
 */
final class DownloadStatus {
    final int progress,max;
    final boolean indeterminate;
    private DownloadStatus(int progress,int max,boolean indeterminate){
        this.progress=progress;this.max=max;this.indeterminate=indeterminate;
    }
    static DownloadStatus parse(Bundle extras){
        if(extras==null)return null;
        boolean indeterminate=extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE,false);
        int max=extras.getInt(Notification.EXTRA_PROGRESS_MAX,0);
        int progress=extras.getInt(Notification.EXTRA_PROGRESS,0);
        if(indeterminate)return new DownloadStatus(0,0,true);
        if(max>0&&progress>=0&&progress<max)return new DownloadStatus(progress,max,false);
        return null;
    }
    int percent(){return percent(progress,max,indeterminate);}
    String text(){return indeterminate?"下载中":percent()+"%";}
    /** Active downloads cap at 99% so 100% is reserved for a genuinely finished transfer. */
    static int percent(int progress,int max,boolean indeterminate){
        if(indeterminate||max<=0)return 0;
        if(progress>=max)return 100;
        return Math.max(0,Math.min(99,Math.round(progress*100f/max)));
    }
}