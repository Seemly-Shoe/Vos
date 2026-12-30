package com.joelau.notifyisland;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.*;
import android.view.animation.LinearInterpolator;
import android.widget.*;
import java.util.function.IntSupplier;

/** Fixed siblings keep the portrait and unread count outside the scrolling text. */
final class MessageViews {
    /** Last logged capsule half measurement, so the log only grows when the pill resizes. */
    private static final java.util.HashMap<String,String> LAST_HALF_SIZE=new java.util.HashMap<>();
    static LinearLayout half(Context context,int width,int height,boolean left,String pkg,
            String sender,String right,Bitmap portrait,MessageDisplay mode,Integer unread)throws Exception{
        return half(context,()->width,()->height,left,pkg,sender,right,portrait,mode,unread);
    }
    static LinearLayout half(Context context,IntSupplier width,IntSupplier heightSource,boolean left,String pkg,
            String sender,String right,Bitmap portrait,MessageDisplay mode,Integer unread)throws Exception{
        return half(context,width,heightSource,left,pkg,sender,right,portrait,mode,unread,()->0);
    }
    static LinearLayout half(Context context,IntSupplier width,IntSupplier heightSource,boolean left,String pkg,
            String sender,String right,Bitmap portrait,MessageDisplay mode,Integer unread,
            java.util.function.IntSupplier hardCap)throws Exception{
        return half(context,width,heightSource,left,pkg,sender,right,portrait,mode,unread,hardCap,null);
    }
    /** Optional line-art glyph replaces the source-app tile for special islands such as pickup codes. */
    static LinearLayout half(Context context,IntSupplier width,IntSupplier heightSource,boolean left,String pkg,
            String sender,String right,Bitmap portrait,MessageDisplay mode,Integer unread,
            java.util.function.IntSupplier hardCap,Drawable glyph)throws Exception{
        return half(context,width,heightSource,left,pkg,sender,right,portrait,mode,unread,hardCap,glyph,false);
    }
    /**
     * @param fixed when true, keep the half width chosen by the fixed-length slider instead of
     *              shrinking to or growing past the measured children. Longer text scrolls inside.
     */
    static LinearLayout half(Context context,IntSupplier width,IntSupplier heightSource,boolean left,String pkg,
            String sender,String right,Bitmap portrait,MessageDisplay mode,Integer unread,
            java.util.function.IntSupplier hardCap,Drawable glyph,boolean fixed)throws Exception{
        return half(context,width,heightSource,left,pkg,sender,right,portrait,mode,unread,hardCap,glyph,fixed,-1,false);
    }
    /**
     * @param downloadProgress non-negative for a download progress half: the right side renders
     *                         a circular ring plus percentage instead of the message text.
     */
    static LinearLayout half(Context context,IntSupplier width,IntSupplier heightSource,boolean left,String pkg,
            String sender,String right,Bitmap portrait,MessageDisplay mode,Integer unread,
            java.util.function.IntSupplier hardCap,Drawable glyph,boolean fixed,
            int downloadProgress,boolean downloadIndeterminate)throws Exception{
        return half(context,width,heightSource,left,pkg,sender,right,portrait,mode,unread,hardCap,glyph,fixed,
                downloadProgress,downloadIndeterminate,true,true);
    }
    /**
     * @param downloadProgress non-negative for a download half; the right side renders the
     *                         circular ring and/or percentage according to the two toggles.
     */
    static LinearLayout half(Context context,IntSupplier width,IntSupplier heightSource,boolean left,String pkg,
            String sender,String right,Bitmap portrait,MessageDisplay mode,Integer unread,
            java.util.function.IntSupplier hardCap,Drawable glyph,boolean fixed,
            int downloadProgress,boolean downloadIndeterminate,boolean downloadRing,boolean downloadPercent)throws Exception{
        return half(context,width,heightSource,left,pkg,sender,right,portrait,mode,unread,hardCap,glyph,fixed,
                downloadProgress,downloadIndeterminate,downloadRing,downloadPercent,Color.WHITE);
    }
    /** Download glyphs follow the capsule foreground: white on dark, black on a light island. */
    static LinearLayout half(Context context,IntSupplier width,IntSupplier heightSource,boolean left,String pkg,
            String sender,String right,Bitmap portrait,MessageDisplay mode,Integer unread,
            java.util.function.IntSupplier hardCap,Drawable glyph,boolean fixed,
            int downloadProgress,boolean downloadIndeterminate,boolean downloadRing,boolean downloadPercent,
            int downloadForeground)throws Exception{
        return half(context,width,heightSource,left,pkg,sender,right,portrait,mode,unread,hardCap,glyph,fixed,
                downloadProgress,downloadIndeterminate,downloadRing,downloadPercent,downloadForeground,-1,-1);
    }
    /**
     * @param minWidth adaptive half's lower bound (the fixed-length slider's shortest width);
     * @param maxWidth adaptive half's upper bound (the fixed-length slider's longest width).
     *                 Both are ignored in fixed-length mode, where the slider value wins.
     */
    static LinearLayout half(Context context,IntSupplier width,IntSupplier heightSource,boolean left,String pkg,
            String sender,String right,Bitmap portrait,MessageDisplay mode,Integer unread,
            java.util.function.IntSupplier hardCap,Drawable glyph,boolean fixed,
            int downloadProgress,boolean downloadIndeterminate,boolean downloadRing,boolean downloadPercent,
            int downloadForeground,int minWidth,int maxWidth)throws Exception{
        int height=heightSource.getAsInt();
        int edge=Math.round(height*.30f),gap=Math.round(height*.12f);
        final boolean badge=!left&&unread!=null;
        LinearLayout row=new LinearLayout(context){
            @Override protected void onMeasure(int widthSpec,int heightSpec){
                int h=Math.max(1,heightSource.getAsInt());
                // On the very first pass the native capsule can hand us a 0px EXACTLY spec before
                // its own layout exists. Clamping to that 0 collapsed the row to 0x0, which made
                // the island's calculated bounds just the cutout circle until the shade relaid
                // it out. Ignore an empty spec and measure with the real capsule height instead.
                if(MeasureSpec.getMode(heightSpec)!=MeasureSpec.UNSPECIFIED&&MeasureSpec.getSize(heightSpec)>0)
                    h=Math.min(h,MeasureSpec.getSize(heightSpec));
                int w=Math.max(1,width.getAsInt());
                if(MeasureSpec.getMode(widthSpec)!=MeasureSpec.UNSPECIFIED&&MeasureSpec.getSize(widthSpec)>0)
                    w=Math.min(w,MeasureSpec.getSize(widthSpec));
                w=Math.min(w,sideCeiling(context,h));
                if(!fixed&&maxWidth>0)w=Math.min(w,maxWidth);
                int padding=Math.round(h*(badge?.24f:.30f)),spacing=Math.round(h*.12f);
                setPadding(left?padding:0,0,left?0:padding,0);
                for(int i=0;i<getChildCount();i++){
                    View child=getChildAt(i);LinearLayout.LayoutParams p=(LinearLayout.LayoutParams)child.getLayoutParams();
                    p.leftMargin=i==0?0:spacing;
                    if(child instanceof IslandIconView){p.width=Math.round(h*.60f);p.height=p.width;}
                    else if(child instanceof UnreadBadge count){p.height=Math.round(h*.44f);count.resize(h);}
                    else if(child instanceof ProgressRingView ring){int size=ringSize(h);p.width=size;p.height=size;ring.resize(size);}
                    else if(child instanceof DownloadPercent pct){p.width=percentWidth(context,h);}
                    else if(child instanceof TextSlot slot)slot.setTextSize(h);
                }
                super.onMeasure(MeasureSpec.makeMeasureSpec(w,MeasureSpec.EXACTLY),MeasureSpec.makeMeasureSpec(h,MeasureSpec.EXACTLY));
                // Take the room the native capsule still offers rather than clipping a glyph:
                // a too tight parent width used to slice the last character in half.
                int needed=padding;StringBuilder kids=new StringBuilder();
                for(int i=0;i<getChildCount();i++){
                    View child=getChildAt(i);
                    int cw=child instanceof TextSlot slot?slot.requiredWidth()
                            :child instanceof ProgressRingView?ringSize(h)
                            :child instanceof DownloadPercent?percentWidth(context,h)
                            :Math.max(child.getMeasuredWidth(),child instanceof IslandIconView?Math.round(h*.60f):0);
                    needed+=(i==0?0:spacing)+cw;
                    kids.append('[').append(child.getClass().getSimpleName()).append(" mw=").append(child.getMeasuredWidth()).append(" req=").append(cw).append(']');
                }
                if(!fixed&&needed<w){
                    // The supplier estimate can overshoot a short row (e.g. a fixed wide
                    // capsule left on): shrink to what the children actually need, but never
                    // below the fixed-length version's shortest width.
                    int target=Math.max(h,needed);
                    if(minWidth>0)target=Math.max(target,minWidth);
                    w=Math.min(w,target);
                    super.onMeasure(MeasureSpec.makeMeasureSpec(w,MeasureSpec.EXACTLY),MeasureSpec.makeMeasureSpec(h,MeasureSpec.EXACTLY));
                }
                if(!fixed&&needed>w&&MeasureSpec.getMode(widthSpec)!=MeasureSpec.UNSPECIFIED){
                    // The parent only knows the native island max width, which reaches across
                    // the status bar. Never grow past our own ceiling: past it the text scrolls
                    // instead, so the clock and the battery/wifi cluster stay uncovered.
                    int cap=Math.min(MeasureSpec.getSize(widthSpec),sideCeiling(context,h));
                    if(maxWidth>0)cap=Math.min(cap,maxWidth);
                    // With another activity beside it, the right half may grow only to the
                    // native island's official widest half, not the larger container width.
                    int hard=hardCap.getAsInt();
                    if(hard>0)cap=Math.min(cap,hard);
                    if(cap>w){w=Math.min(needed,cap);
                        super.onMeasure(MeasureSpec.makeMeasureSpec(w,MeasureSpec.EXACTLY),MeasureSpec.makeMeasureSpec(h,MeasureSpec.EXACTLY));}
                }
                for(int i=0;i<getChildCount();i++){
                    View child=getChildAt(i);
                    if(child instanceof TextSlot slot)slot.schedule();
                }
                String size="mode="+MeasureSpec.getMode(widthSpec)+" spec="+MeasureSpec.getSize(widthSpec)
                        +" supplier="+width.getAsInt()+" hard="+hardCap.getAsInt()+" needed="+needed+" w="+w+" h="+h+" fixed="+fixed+" measured="+getMeasuredWidth()
                        +" text=\""+right+"\" kids="+kids;
                if(!size.equals(LAST_HALF_SIZE.get(String.valueOf(left)))){
                    LAST_HALF_SIZE.put(String.valueOf(left),size);
                    android.util.Log.i("NotifyIsland","Pill half left="+left+" "+size);
                }
            }
        };
        // Left half grows from the screen edge toward the cutout; right half grows from the
        // cutout toward the screen edge. With a minimum width wider than a short right-side
        // label, CENTER_VERTICAL-only gravity left the text hugging the cutout; pinning the
        // right half's content to the right edge keeps the avatar/name near the left edge and
        // the body/contact/clock near the right edge, matching the fixed-length layout.
        row.setGravity((left?Gravity.START:Gravity.END)|Gravity.CENTER_VERTICAL);
        row.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        row.setPadding(left?edge:0,0,left?0:edge,0);
        // WRAP_CONTENT lets FrameLayout pass the native max width as AT_MOST.
        // A fixed LayoutParams.width becomes EXACTLY even beyond the parent's cap.
        row.setLayoutParams(new FrameLayout.LayoutParams(-2,-1,Gravity.CENTER));
        if(left){
            IslandIconView icon=glyph!=null?new IslandIconView(context,glyph)
                    :(portrait==null?new IslandIconView(context,pkg):new IslandIconView(context,portrait));
            int size=Math.round(height*.60f);row.addView(icon,new LinearLayout.LayoutParams(size,size));
        }
        if(left&&!mode.iconOnlyLeft()){
            TextSlot slot=new TextSlot(context,capText(sender),height);
            if(downloadProgress>=0)slot.setTextColor(downloadForeground);
            LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(0,-1,1);params.leftMargin=gap;row.addView(slot,params);
        }else if(!left){
            if(downloadProgress>=0){
                if(!downloadRing&&!downloadPercent){
                    TextSlot slot=new TextSlot(context,capText("下载中"),height,true);
                    slot.setTextColor(downloadForeground);
                    row.addView(slot,new LinearLayout.LayoutParams(0,-1,1));
                }else{
                    if(downloadRing){
                        ProgressRingView ring=new ProgressRingView(context,height,downloadProgress,downloadIndeterminate,downloadForeground);
                        int ringSize=ringSize(height);
                        row.addView(ring,new LinearLayout.LayoutParams(ringSize,ringSize));
                    }
                    if(downloadPercent){
                        DownloadPercent pct=new DownloadPercent(context,height,downloadForeground);
                        pct.setProgress(downloadProgress,downloadIndeterminate);
                        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(percentWidth(context,height),-1);
                        if(downloadRing)params.leftMargin=gap;
                        row.addView(pct,params);
                    }
                }
            }else{
                TextSlot slot=new TextSlot(context,capText(right),height,true);
                row.addView(slot,new LinearLayout.LayoutParams(0,-1,1));
                if(unread!=null){
                    UnreadBadge count=new UnreadBadge(context,unread,height);
                    LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-2,Math.round(height*.44f));params.leftMargin=gap;row.addView(count,params);
                }
            }
        }
        if(downloadProgress>=0){
            if(downloadRing||downloadPercent){
                String progress=downloadIndeterminate?"下载中":Math.max(0,Math.min(100,downloadProgress))+"%";
                row.setContentDescription("正在下载，"+sender+"，"+progress);
            }else row.setContentDescription("正在下载，"+sender);
        }else row.setContentDescription(sender+"，"+right);
        return row;
    }
    static int ringSize(int height){return Math.max(1,Math.round(height*.46f));}
    static float downloadTextSize(int height){return height*.34f;}
    /** Stable width for both "99%" and the indeterminate fallback, so updates never relayout. */
    static int percentWidth(Context context,int height){
        TextView probe=makeText(context,"100%",height);
        probe.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,downloadTextSize(height));
        probe.setTypeface(android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.NORMAL));
        float value=android.text.Layout.getDesiredWidth("100%",probe.getPaint());
        float waiting=android.text.Layout.getDesiredWidth("下载中",probe.getPaint());
        return (int)Math.ceil(Math.max(value,waiting))+TEXT_SLACK_PX;
    }
    static int downloadHalfWidth(Context context,int screen,int cutout,int height,String title,
            boolean wide,boolean left,int fixedWidth){
        return downloadHalfWidth(context,screen,cutout,height,title,wide,left,fixedWidth,true,true);
    }
    static int downloadHalfWidth(Context context,int screen,int cutout,int height,String title,
            boolean wide,boolean left,int fixedWidth,boolean ring,boolean percent){
        int minimum=fixedIslandWidth(screen,cutout,height,MIN_FIXED_WIDTH);
        int maximum=fixedIslandWidth(screen,cutout,height,MAX_FIXED_WIDTH);
        if(wide)return fixedIslandWidth(screen,cutout,height,fixedWidth);
        int edge=Math.round(height*.30f),gap=Math.round(height*.12f),icon=Math.round(height*.60f);
        int need;
        if(left)need=edge+icon+gap+textWidth(context,capText(title),height);
        else if(ring&&percent)need=edge+ringSize(height)+gap+percentWidth(context,height);
        else if(ring)need=edge+ringSize(height);
        else if(percent)need=edge+percentWidth(context,height);
        else need=edge+textWidth(context,capText("下载中"),height);
        return Math.min(maximum,Math.max(minimum,need));
    }

    // Continuous ticker scroller. The text is laid out twice with the same
    // two-character gap used by the official island ticker, so the next copy is
    // already visibly entering from the right while the first copy's tail is at
    // the middle of the slot. scrollX runs 0..period and wraps modulo period,
    // where the frame is identical: no pause, reverse or visible jump at the seam.
    // Both fading edges stay active while scrolling so the soft clip is stable.
    private static final long MARQUEE_DWELL_MS=1000L;
    private static final float MARQUEE_PX_PER_SEC=90f;
    /** Island text is capped to whole characters; anything longer scrolls within this limit. */
    private static final int MAX_TEXT_CHARS=18;
    /** Rounding allowance so the last glyph is never sliced by a 1px weight rounding. */
    private static final int TEXT_SLACK_PX=4;

    static String capText(String value){
        if(value==null)return "";
        if(value.length()<=MAX_TEXT_CHARS)return value;
        int cut=MAX_TEXT_CHARS;
        // Never split a surrogate pair, which would render as a broken glyph.
        if(Character.isHighSurrogate(value.charAt(cut-1))&&Character.isLowSurrogate(value.charAt(cut)))cut--;
        return value.substring(0,cut);
    }

    /** A single plain scrolling text view; the runner pans scrollX across a repeated text. */
    static final class TextSlot extends TextView {
        /** Two full-width spaces: the official island ticker's spacing between segments. */
        private static final String LOOP_GAP="\u3000\u3000";
        private final String raw;
        private final String loopPrefix;
        private MarqueeRunner runner;
        private boolean bothEdges;
        /** True only when the raw text is actually wider than the slot it is drawn in. */
        private boolean clipped;
        private boolean loopText;
        private final boolean endAligned;
        TextSlot(Context context,String value,int height){this(context,value,height,false);}
        TextSlot(Context context,String value,int height,boolean endAligned){
            super(context);this.endAligned=endAligned;
            raw=value==null?"":value;
            loopPrefix=raw+LOOP_GAP;
            // Short labels show one copy only. The repeated loop copy is swapped in only when
            // the raw text is actually wider than the slot; otherwise a minimum/fixed capsule
            // width wide enough to fit two copies displayed the sender/contact name twice.
            setText(raw);setTextColor(Color.WHITE);
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,height*.40f);
            setIncludeFontPadding(false);setSingleLine(true);
            applyAlignment(false);
            setHorizontallyScrolling(true);setEllipsize(null);setFocusable(false);
            // Match the official OriginOS island text: clipped scrolling text fades out at
            // whichever horizontal edge has hidden content instead of ending in a hard cut.
            setHorizontalFadingEdgeEnabled(true);
            setFadingEdgeLength(Math.max(1,Math.round(getResources().getDisplayMetrics().density*8f)));
        }
        /** Short right-side labels hug the right edge; scrolling text still starts from the left. */
        private void applyAlignment(boolean scrolling){
            setGravity((!scrolling&&endAligned?Gravity.END:Gravity.START)|Gravity.CENTER_VERTICAL);
        }
        void setTextSize(int h){setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,h*.40f);}
        private float rawWidth(){
            return android.text.Layout.getDesiredWidth(raw,getPaint());
        }
        /** Exact room this line needs, including a small rounding allowance. */
        int requiredWidth(){
            return (int)Math.ceil(rawWidth())+TEXT_SLACK_PX;
        }
        void setBothEdges(boolean value){
            if(bothEdges!=value){bothEdges=value;invalidate();}
        }
        /** Switch between the single label and the seamless two-copy ticker text. */
        private void setLoopText(boolean loop){
            if(loopText==loop)return;
            loopText=loop;
            setText(loop?loopPrefix+raw:raw);
        }
        /** Scroll distance of one full copy (text + gap); wrapping modulo this is invisible. */
        int loopPeriod(){
            android.text.Layout layout=getLayout();
            float period=0f;
            if(layout!=null){
                int secondCopy=loopPrefix.length();
                if(layout.getLineStart(0)<=secondCopy&&secondCopy<layout.getLineEnd(0)){
                    period=layout.getPrimaryHorizontal(secondCopy);
                }
            }
            if(period<=0)period=android.text.Layout.getDesiredWidth(loopPrefix,getPaint());
            return Math.max(0,Math.round(period));
        }
        @Override protected float getLeftFadingEdgeStrength(){
            if(bothEdges)return 1f;
            return clipped?super.getLeftFadingEdgeStrength():0f;
        }
        @Override protected float getRightFadingEdgeStrength(){
            if(bothEdges)return 1f;
            return clipped?super.getRightFadingEdgeStrength():0f;
        }
        void schedule(){
            int viewW=getMeasuredWidth();
            float desired=rawWidth();
            // The TextView always holds raw+gap+raw for the seamless loop, so even a short
            // label can exceed its own slot in layout width. Only fade when the raw label is
            // genuinely clipped; otherwise a short name would fade out for no reason.
            clipped=viewW>0&&desired>viewW;
            setLoopText(clipped);
            applyAlignment(clipped);
            if(viewW<=0||desired<=viewW){
                if(runner!=null){runner.stop();runner=null;}
                setBothEdges(false);
                setScrollX(0);return;
            }
            if(runner==null)runner=new MarqueeRunner(this);
            runner.begin(viewW);
        }
    }

    private static TextView makeText(Context context,String value,int height){
        TextView view=new TextView(context);
        view.setText(value);view.setTextColor(Color.WHITE);
        view.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,height*.40f);
        view.setIncludeFontPadding(false);view.setSingleLine(true);
        view.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        view.setHorizontallyScrolling(true);view.setEllipsize(null);view.setFocusable(false);
        return view;
    }

    private static final class MarqueeRunner implements Runnable{
        private final TextSlot slot;
        private ValueAnimator animator;
        private int activeWidth=-1;
        private boolean active;
        MarqueeRunner(TextSlot slot){this.slot=slot;}
        void begin(int width){
            // onMeasure can call schedule() several times at the same width; keep the
            // running cycle instead of cancelling and restarting it from zero.
            if(active&&activeWidth==width)return;
            cancel();
            active=true;activeWidth=width;
            slot.setBothEdges(false);
            slot.setScrollX(0);
            post(MARQUEE_DWELL_MS);
        }
        void stop(){
            active=false;activeWidth=-1;
            cancel();
            slot.setBothEdges(false);
            slot.setScrollX(0);
        }
        private void cancel(){
            ValueAnimator a=animator;animator=null;
            if(a!=null){a.removeAllListeners();a.removeAllUpdateListeners();a.cancel();}
            slot.removeCallbacks(this);
        }
        private void post(long delay){slot.removeCallbacks(this);slot.postDelayed(this,delay);}
        @Override public void run(){
            if(!active)return;
            if(!slot.isAttachedToWindow()){post(100);return;}
            int period=slot.loopPeriod();
            if(period<=0){slot.setScrollX(0);post(100);return;}
            slot.setBothEdges(true);
            long duration=Math.max(1L,Math.round(period*1000L/MARQUEE_PX_PER_SEC));
            ValueAnimator a=ValueAnimator.ofInt(0,period);
            animator=a;
            a.setDuration(duration);
            a.setInterpolator(new LinearInterpolator());
            a.addUpdateListener(an->slot.setScrollX((Integer)an.getAnimatedValue()));
            a.addListener(new android.animation.AnimatorListenerAdapter(){
                @Override public void onAnimationEnd(android.animation.Animator an){
                    if(!active||animator!=an)return;
                    animator=null;
                    // At scrollX=period the second copy sits exactly where the first
                    // started, so resetting to 0 is frame-identical and the next pass
                    // can begin immediately without a pause or visible jump.
                    slot.setScrollX(0);
                    run();
                }
            });
            a.start();
        }
    }

    // Fixed expanded capsule matches the native music island width
    // (music pill measured at ~0.378 of screen width on the 1260px baseline).
    private static final float MUSIC_ISLAND_RATIO=476f;
    /**
     * Longest capsule allowed for long messages, on the same 1260px baseline. The official
     * atomic island stops well short of the status-bar icons; this ratio keeps ~20% of the
     * screen free on each side so the clock and the battery/wifi cluster are never touched.
     */
    private static final float MAX_ISLAND_RATIO=756f;
    /** Fixed-length slider range, in 1260px-baseline units: official music-island width
     *  (38%, also the default) to 60% (longest). */
    static final int DEFAULT_FIXED_WIDTH=476;
    static final int MIN_FIXED_WIDTH=476;
    static final int FIXED_WIDTH_STEP=4;
    static final int MAX_FIXED_WIDTH=756;
    static int clampFixedWidth(int value){
        int clamped=Math.max(MIN_FIXED_WIDTH,Math.min(MAX_FIXED_WIDTH,value));
        return MIN_FIXED_WIDTH+Math.round((clamped-MIN_FIXED_WIDTH)/(float)FIXED_WIDTH_STEP)*FIXED_WIDTH_STEP;
    }
    static int halfWidth(int screen,int cutout,int height,boolean wide){
        return Math.max(height,Math.round(screen*(wide?MAX_ISLAND_RATIO:588f)/1260f-cutout)/2);
    }
    static int fixedIslandWidth(int screen,int cutout,int height){
        return fixedIslandWidth(screen,cutout,height,DEFAULT_FIXED_WIDTH);
    }
    static int fixedIslandWidth(int screen,int cutout,int height,int baseline){
        return Math.max(height,Math.round(screen*clampFixedWidth(baseline)/1260f-cutout)/2);
    }
    /**
     * Hard per-side ceiling for the collapsed capsule: half of MAX_ISLAND_RATIO, i.e. the whole
     * pill may reach 60% of the screen width (756/1260 baseline), which is the native island's
     * longest length that still leaves the status bar clear. The container happily measures past
     * the status bar, so a long message used to stretch the pill until it squeezed the clock.
     * Text longer than this scrolls inside the capped slot instead of widening the island.
     */
    static int sideCeiling(Context context,int height){
        android.util.DisplayMetrics metrics=context.getResources().getDisplayMetrics();
        int screen=Math.min(metrics.widthPixels,metrics.heightPixels);
        return Math.max(height,Math.round(screen*MAX_ISLAND_RATIO/1260f)/2);
    }
    static int adaptiveHalfWidth(Context context,int screen,int cutout,int height,String sender,String right,
            MessageDisplay mode,Integer unread,boolean wide,boolean left){
        return adaptiveHalfWidth(context,screen,cutout,height,sender,right,mode,unread,wide,left,DEFAULT_FIXED_WIDTH);
    }
    static int adaptiveHalfWidth(Context context,int screen,int cutout,int height,String sender,String right,
            MessageDisplay mode,Integer unread,boolean wide,boolean left,int fixedWidth){
        int minimum=fixedIslandWidth(screen,cutout,height,MIN_FIXED_WIDTH);
        int maximum=fixedIslandWidth(screen,cutout,height,MAX_FIXED_WIDTH);
        if(wide)return fixedIslandWidth(screen,cutout,height,fixedWidth);
        int edge=Math.round(height*.30f),gap=Math.round(height*.12f),icon=Math.round(height*.60f);
        // The badge sits closer to the capsule edge than a plain text row does.
        int badgeEdge=Math.round(height*.24f);
        int leftNeed=edge+icon+(mode.iconOnlyLeft()?0:gap+textWidth(context,capText(sender),height));
        int endNeed=(unread!=null?badgeEdge:edge)+textWidth(context,capText(right),height);
        if(unread!=null){UnreadBadge badge=new UnreadBadge(context,unread,height);badge.measure(0,0);endNeed+=gap+badge.getMeasuredWidth();}
        // Each half used to be sized to max(left, end), so the widest half's need was paid
        // twice: a short avatar half carried the body text's width and the pill ended up at
        // roughly double its content (very visible once a side circle joined it).
        int need=left?leftNeed:endNeed;
        return Math.min(maximum,Math.max(minimum,need));
    }
    static String unreadLabel(int count){return count>99?"99+":Integer.toString(count);}
    static final class UnreadBadge extends TextView {
        private final GradientDrawable background=new GradientDrawable();
        UnreadBadge(Context context,int count,int height){
            super(context);setText(unreadLabel(count));setContentDescription("未读消息 "+count+" 条");
            setTextColor(Color.WHITE);setIncludeFontPadding(false);setSingleLine(true);setGravity(Gravity.CENTER);
            setTypeface(android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.NORMAL));
            background.setColor(0xff333333);setBackground(background);resize(height);
        }
        void resize(int height){
            int size=Math.round(height*.44f),padding=Math.round(height*.12f);
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,height*.24f);setMinWidth(size);
            setPadding(padding,0,padding,0);background.setCornerRadius(size/2f);
        }
    }
    /** Circular download progress ring; determinate arc, or a rotating sweep while unknown. */
    static final class ProgressRingView extends View {
        private final Paint track=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint arc=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF box=new RectF();
        private ValueAnimator spin;
        private float rotation;
        private int progress;
        private boolean indeterminate;
        ProgressRingView(Context context,int height,int progress,boolean indeterminate){
            this(context,height,progress,indeterminate,Color.WHITE);
        }
        ProgressRingView(Context context,int height,int progress,boolean indeterminate,int foreground){
            super(context);
            track.setStyle(Paint.Style.STROKE);arc.setStyle(Paint.Style.STROKE);
            track.setColor((foreground&0x00ffffff)|0x40000000);arc.setColor(foreground);
            arc.setStrokeCap(Paint.Cap.ROUND);
            resize(ringSize(height));
            setProgress(progress,indeterminate);
        }
        void resize(int size){
            float stroke=Math.max(2f,size*.11f);
            track.setStrokeWidth(stroke);arc.setStrokeWidth(stroke);
        }
        void setProgress(int progress,boolean indeterminate){
            this.progress=Math.max(0,Math.min(100,progress));
            this.indeterminate=indeterminate;
            if(indeterminate){
                if(spin==null){
                    spin=ValueAnimator.ofFloat(0f,360f);
                    spin.setDuration(900L);spin.setRepeatCount(ValueAnimator.INFINITE);
                    spin.setInterpolator(new LinearInterpolator());
                    spin.addUpdateListener(a->{rotation=(Float)a.getAnimatedValue();invalidate();});
                }
                if(!spin.isStarted())spin.start();
            }else if(spin!=null&&spin.isStarted())spin.cancel();
            invalidate();
        }
        int getProgress(){return progress;}
        boolean isIndeterminate(){return indeterminate;}
        @Override protected void onSizeChanged(int w,int h,int oldW,int oldH){
            super.onSizeChanged(w,h,oldW,oldH);resize(Math.min(w,h));
        }
        @Override protected void onDraw(Canvas canvas){
            float w=getWidth(),h=getHeight();
            if(w<=0||h<=0)return;
            float stroke=Math.max(2f,Math.min(w,h)*.11f);
            float radius=Math.min(w,h)/2f-stroke/2f;
            float cx=w/2f,cy=h/2f;
            canvas.drawCircle(cx,cy,radius,track);
            box.set(cx-radius,cy-radius,cx+radius,cy+radius);
            if(indeterminate)canvas.drawArc(box,rotation,-100f,false,arc);
            else if(progress>0)canvas.drawArc(box,-90f,360f*progress/100f,false,arc);
        }
        @Override protected void onDetachedFromWindow(){
            super.onDetachedFromWindow();
            if(spin!=null)spin.cancel();
        }
    }
    /** Percentage beside the ring; fixed width avoids any capsule resize during updates. */
    static final class DownloadPercent extends TextView {
        DownloadPercent(Context context,int height){
            this(context,height,Color.WHITE);
        }
        DownloadPercent(Context context,int height,int foreground){
            super(context);
            setTextColor(foreground);setIncludeFontPadding(false);setSingleLine(true);
            setGravity(Gravity.CENTER);setTypeface(android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.NORMAL));
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,downloadTextSize(height));
        }
        void setProgress(int percent,boolean indeterminate){
            int value=Math.max(0,Math.min(100,percent));
            setText(indeterminate?"下载中":value+"%");
            setContentDescription(indeterminate?"下载中":"下载进度 "+value+"%");
        }
    }
    /** Actual rendered width of a clock string, used to reflow only when the timer grows. */
    static int clockWidth(Context context,String value,int height){
        return textWidth(context,value,height);
    }
    private static int textWidth(Context context,String value,int height){
        TextView text=makeText(context,value,height);
        return (int)Math.ceil(android.text.Layout.getDesiredWidth(value==null?"":value,text.getPaint()))+TEXT_SLACK_PX;
    }
    static LinearLayout header(Context context,String pkg,String sender,Bitmap portrait,int color){
        return header(context,pkg,sender,portrait,color,null);
    }
    static LinearLayout header(Context context,String pkg,String sender,Bitmap portrait,int color,Drawable glyph){
        int size=dp(context,28);
        LinearLayout header=new LinearLayout(context);header.setGravity(Gravity.CENTER_VERTICAL);header.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        View appIcon;
        if(glyph!=null)appIcon=new IslandIconView(context,glyph);
        else try{appIcon=new IslandIconView(context,pkg);}catch(Exception ignored){appIcon=new View(context);}
        // The contact portrait now leads the row and the app glyph closes it: the card's tinted
        // pool sits behind the left corner, so the portrait has to be the first thing the eye meets.
        LinearLayout.LayoutParams iconParams=new LinearLayout.LayoutParams(size,size);
        if(portrait!=null){
            header.addView(new IslandIconView(context,portrait),iconParams);
        }else{
            header.addView(appIcon,iconParams);
        }
        TextView title=new TextView(context);title.setText(sender);title.setTextColor(color);title.setIncludeFontPadding(false);
        title.setTextSize(16);title.setTypeface(null,android.graphics.Typeface.BOLD);title.setPadding(dp(context,12),0,0,0);
        title.setSingleLine(true);title.setEllipsize(TextUtils.TruncateAt.END);title.setGravity(Gravity.CENTER_VERTICAL);
        title.setAutoSizeTextTypeUniformWithConfiguration(12,16,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        header.addView(title,new LinearLayout.LayoutParams(0,-1,1));
        if(portrait!=null){
            LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(size,size);params.leftMargin=dp(context,12);
            header.addView(appIcon,params);
        }
        return header;
    }
    private static int dp(Context context,float value){return Math.round(value*context.getResources().getDisplayMetrics().density);}
}
