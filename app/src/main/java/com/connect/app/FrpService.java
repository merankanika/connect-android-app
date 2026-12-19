package com.connect.app;
import android.app.*; import android.content.*; import android.os.*; import android.telephony.*;
import android.net.ConnectivityManager; import android.net.Network;
import android.util.Log;
import java.io.*; import java.net.*; import java.util.*; import java.util.regex.*;
public class FrpService extends Service {
    private static final String TAG="Connect.Service";
    public static final String CHANNEL_ID="connect_svc",ACTION_STOP="com.connect.app.ACTION_STOP";
    public static final String EXTRA_MANUAL="manual";
    public static final String PREF_SHOULD_RUN="should_run",PREFS_NAME="connect_prefs";
    public static final int NOTIF_ID=1;

    private static final long WD_INTERVAL_MS=10000L;       // период watchdog
    private static final int HEALTH_EVERY_TICKS=6;         // проверка frpc API раз в минуту
    private static final int NET_SYSINFO_EVERY_TICKS=360;  // myip/sysinfo по таймеру - резервно, раз в час
    private static final long REFRESH_POLL_MS=300L;        // как часто проверять файлы-триггеры myip/sysinfo
    private static final int NOREPLY_FAILS_TO_RESTART=3;   // API молчит ~3 мин при живом процессе
    private static final int NOTRUN_FAILS_TO_RESTART=30;   // API отвечает, но прокси не running ~30 мин
    private static final long STABLE_MS=60000L;            // процесс прожил >= минуты: сбросить счётчик падений
    private static final long BACKOFF_MAX_MS=300000L;      // максимальная пауза между перезапусками
    private static final Pattern RUNNING=Pattern.compile("\"status\"\\s*:\\s*\"running\"");

    /**
     * Нарастающая пауза между перезапусками одного компонента. Общая для всех сервисов:
     * у SshdService ровно та же логика (процесс мог упасть сразу или отработать день).
     */
    static class Backoff {
        int fails; long startedAt; long nextTry;
        boolean ready(long now){return now>=nextTry;}
        void started(long now){startedAt=now;}
        void died(long now){
            long up=startedAt>0?now-startedAt:0;
            fails=(up>=STABLE_MS)?1:fails+1;
            long d=10000L<<Math.min(fails-1,5);
            if(d>BACKOFF_MAX_MS)d=BACKOFF_MAX_MS;
            nextTry=now+d; startedAt=0;
        }
        void reset(){fails=0;nextTry=0;startedAt=0;}
    }

    private final Object lock=new Object();
    private final Backoff bFrpc=new Backoff(),bFrps=new Backoff(),bS5=new Backoff();
    private PowerManager.WakeLock wl;
    private java.lang.Process frpcP,frpsP; private Socks5Server s5;
    /**
     * Учёт детей: Android 12+ считает «phantom-процессами» именно дочерние процессы приложения
     * и при превышении лимита убивает их, а без reap'а мёртвый ребёнок остаётся в таблице
     * процессов как зомби и продолжает считаться. Прав на Settings.Global/DeviceConfig у нас нет
     * (нет adb), поэтому единственное доступное средство — не плодить детей: реapить сразу.
     */
    private static final java.util.concurrent.atomic.AtomicInteger spawned=new java.util.concurrent.atomic.AtomicInteger();
    private static final java.util.concurrent.atomic.AtomicInteger reaped=new java.util.concurrent.atomic.AtomicInteger();
    public static int liveChildren(){int n=spawned.get()-reaped.get();return n<0?0:n;}
    private volatile boolean stopped=false;
    private TelephonyManager tm; private PhoneStateListener psl;
    private volatile boolean wdRunning=false; private Thread wdThread;
    private volatile boolean refreshRunning=false; private Thread refreshThread;
    private int tick=0,noReplyFails=0,notRunFails=0;
    private boolean cfgWarned=false;
    private String frpcNote="";
    /**
     * Реальное состояние компонентов, видимое из MainActivity (статические = тот же процесс).
     * shouldRun()/sshd_run показывают лишь "пользователь просил запуск", а не факт, что frpc жив:
     * без этого UI врал бы "Running" при неверном конфиге или заглушке CHANGE_ME.
     */
    public static volatile boolean frpcAlive=false;
    public static volatile String state="";

    @Override public void onCreate(){
        super.onCreate();
        CrashGuard.install(this); createChan();
        PowerManager pm=(PowerManager)getSystemService(POWER_SERVICE);
        wl=pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"Connect:WL");
        wl.setReferenceCounted(false);
        setupPhone();
        watchNetwork();
        startRefreshWatcher();
        // Выполняется один раз за жизнь процесса (onCreate, а не onStartCommand - тот дёргается
        // и при простых "ревайвах" уже работающего сервиса): симлинк на конфиги, busybox,
        // автозапуск startup/-скриптов, первичное наполнение network.txt/sysinfo.txt.
        new Thread(new Runnable(){public void run(){
            HomeSetup.ensureSymlink(FrpService.this);
            HomeSetup.ensureReverseLink(FrpService.this);
            HomeSetup.ensureStorageLinks(FrpService.this);
            File bin=BusyboxSetup.ensureInstalled(FrpService.this);
            int got = HomeSetup.restoreFromSharedStore(FrpService.this);   // склад на sdcard -> files/bin
            if (got > 0) Log.i(TAG, "restoreFromSharedStore: развернуто файлов " + got);
            HomeSetup.ensureBinExecutable(bin);
            HomeSetup.ensureCurlInstalled(FrpService.this);
            HomeSetup.ensureStartupExecutable(FrpService.this);
            NetInfo.writeLocal(FrpService.this); NetInfo.fetchPublicIp(); SysInfo.write(FrpService.this);
            HomeSetup.runStartupScripts(FrpService.this,bin);
        }},"init-once").start();
    }
    /** myip/sysinfo по требованию: ждут файл-триггер и обновляют данные немедленно, без лишнего сетевого опроса по таймеру. */
    private void startRefreshWatcher(){
        if(refreshRunning)return; refreshRunning=true;
        refreshThread=new Thread(new Runnable(){public void run(){
            File dir=ConfigReader.getConfigDir();
            File mNet=new File(dir,".refresh_myip"), mSys=new File(dir,".refresh_sysinfo");
            while(refreshRunning){
                try{
                    if(mNet.exists()){NetInfo.writeLocal(FrpService.this);NetInfo.fetchPublicIp();mNet.delete();}
                    if(mSys.exists()){SysInfo.write(FrpService.this);mSys.delete();}
                    Thread.sleep(REFRESH_POLL_MS);
                }catch(InterruptedException e){break;}
                catch(Exception e){Log.e(TAG,"refresh-watcher: "+e);}
            }
        }},"refresh-watcher"); refreshThread.setDaemon(true); refreshThread.start();
    }
    @Override public int onStartCommand(Intent i,int f,int id){
        // startForeground до всего остального: нас поднимают через startForegroundService()
        // (кнопка STOP, будильник, спец-возможности) даже когда сервис уже убит системой.
        // Не вызовем в течение ~5 сек — RemoteServiceException и падение приложения.
        startForeground(NOTIF_ID,notif("Starting..."));
        if(ACTION_STOP.equals(i!=null?i.getAction():null)){stopped=true;pref(false);frpcAlive=false;state="";stopAll();stopSelf();return START_NOT_STICKY;}
        stopped=false;pref(true);
        if(!wl.isHeld())wl.acquire();
        if(i!=null&&i.getBooleanExtra(EXTRA_MANUAL,false)){
            synchronized(lock){bFrpc.reset();bFrps.reset();bS5.reset();}
        }
        new Thread(new Runnable(){public void run(){ensureAll();}},"launcher").start();
        startWD(); return START_STICKY;   // будильник/джобу здесь не переставляем: этот метод дёргается каждые 30 сек вотчдогом
    }
    private boolean alive(java.lang.Process p){if(p==null)return false;try{p.exitValue();return false;}catch(IllegalThreadStateException e){return true;}}
    private void startWD(){if(wdRunning)return;wdRunning=true;wdThread=new Thread(new Runnable(){public void run(){
        while(wdRunning&&!stopped){try{Thread.sleep(WD_INTERVAL_MS);}catch(InterruptedException e){break;}if(!stopped)check();}
    }},"watchdog");wdThread.setDaemon(true);wdThread.start();}

    /** Периодическая проверка: здоровье frpc + перезапуск только упавших компонентов. */
    private void check(){
        tick++;
        if(tick%HEALTH_EVERY_TICKS==0){
            healthCheck();
            File bd=new File(getFilesDir(),"bin");
            HomeSetup.ensureBinExecutable(bd); HomeSetup.ensureStartupExecutable(this);
            HomeSetup.runStartupScriptsThrottled(this,bd,"watchdog");   // надзор за сторонними демонами (syncthing и т.п.)
        }
        if(tick%NET_SYSINFO_EVERY_TICKS==0){NetInfo.writeLocal(this);NetInfo.fetchPublicIp();SysInfo.write(this);}
        ensureAll();
    }

    /** Поднимает то, что не работает. Все запуски идут через lock, поэтому гонок между потоками нет. */
    private void ensureAll(){
        synchronized(lock){
            if(stopped)return;
            long now=SystemClock.elapsedRealtime();
            ensureFrpc(now);ensureFrps(now);ensureS5(now);
            updateNotif();
        }
    }
    private void ensureFrpc(long now){
        if(alive(frpcP))return;
        if(frpcP!=null){Log.w(TAG,"frpc died");frpcP=null;bFrpc.died(now);noReplyFails=0;notRunFails=0;}
        File fc=ConfigReader.getFrpcConfig();
        if(fc==null){frpcNote="нет frpc.toml";return;}
        if(!ConfigReader.isConfigReady(fc)){
            frpcNote="заполни frpc.toml";
            if(!cfgWarned){Log.w(TAG,"frpc.toml содержит CHANGE_ME — frpc не запускается");cfgWarned=true;}
            return;
        }
        cfgWarned=false;
        if(!bFrpc.ready(now)){frpcNote="пауза перед перезапуском";return;}
        frpcP=run("libfrpc.so",fc);
        if(frpcP!=null){bFrpc.started(now);frpcNote="";Log.i(TAG,"frpc started");}
        else bFrpc.died(now);
    }
    private void ensureFrps(long now){
        if(alive(frpsP))return;
        if(frpsP!=null){Log.w(TAG,"frps died");frpsP=null;bFrps.died(now);}
        File fs=ConfigReader.getFrpsConfig();
        if(fs==null||!bFrps.ready(now))return;
        frpsP=run("libfrps.so",fs);
        if(frpsP!=null){bFrps.started(now);Log.i(TAG,"frps started");}
        else bFrps.died(now);
    }
    private void ensureS5(long now){
        ConfigReader.Socks5Config sc=ConfigReader.readSocks5Config();
        if(!sc.enabled){if(s5!=null){s5.stop();s5=null;}return;}
        if(s5!=null&&s5.isRunning())return;
        if(s5!=null){Log.w(TAG,"socks5 died");s5.stop();s5=null;bS5.died(now);}
        if(!bS5.ready(now))return;
        String dns=("system".equalsIgnoreCase(sc.dns))?null:sc.dns;
        Socks5Server n=new Socks5Server(sc.port,sc.username,sc.password,dns);
        try{n.start();s5=n;bS5.started(now);Log.i(TAG,"socks5 :"+sc.port);}
        catch(IOException e){Log.e(TAG,"socks5: "+e);bS5.died(now);}
    }

    /** Проверка «живости» frpc через его локальный API (webServer в frpc.toml). Без webServer пропускается. */
    private void healthCheck(){
        java.lang.Process p; File fc;
        synchronized(lock){p=frpcP;fc=ConfigReader.getFrpcConfig();}
        if(p==null||!alive(p)||fc==null)return;
        int port=ConfigReader.readFrpcWebPort(fc);
        if(port<=0)return;
        String r=httpGet(port,"/api/status");
        if(r!=null&&RUNNING.matcher(r).find()){noReplyFails=0;notRunFails=0;return;}
        boolean noReply=(r==null);
        if(noReply){noReplyFails++;notRunFails=0;}else{notRunFails++;noReplyFails=0;}
        Log.w(TAG,"frpc health: "+(noReply?"нет ответа API "+noReplyFails+"/"+NOREPLY_FAILS_TO_RESTART
            :"прокси не running "+notRunFails+"/"+NOTRUN_FAILS_TO_RESTART));
        if(noReplyFails>=NOREPLY_FAILS_TO_RESTART||notRunFails>=NOTRUN_FAILS_TO_RESTART){
            synchronized(lock){
                if(p==frpcP){
                    Log.w(TAG,"frpc health: перезапуск");
                    kill(frpcP,"frpc");frpcP=null;bFrpc.died(SystemClock.elapsedRealtime());
                    noReplyFails=0;notRunFails=0;
                }
            }
        }
    }
    /** Сырой HTTP/1.0 по сокету: обычный HttpURLConnection блокирует cleartext, а нам нужен только localhost. */
    private String httpGet(int port,String path){
        Socket s=null;
        try{
            s=new Socket();s.connect(new InetSocketAddress("127.0.0.1",port),2000);s.setSoTimeout(3000);
            OutputStream o=s.getOutputStream();
            o.write(("GET "+path+" HTTP/1.0\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n").getBytes("US-ASCII"));o.flush();
            InputStream in=s.getInputStream();ByteArrayOutputStream bo=new ByteArrayOutputStream();
            byte[]b=new byte[2048];int r,total=0;
            while((r=in.read(b))!=-1){bo.write(b,0,r);total+=r;if(total>32768)break;}
            return bo.toString("UTF-8");
        }catch(Exception e){return null;}
        finally{if(s!=null)try{s.close();}catch(IOException ignored){}}
    }

    private void setupPhone(){
        try{tm=(TelephonyManager)getSystemService(TELEPHONY_SERVICE);
            psl=new PhoneStateListener(){@Override public void onCallStateChanged(int state,String n){
                if(state==TelephonyManager.CALL_STATE_IDLE){new Thread(new Runnable(){public void run(){
                    try{Thread.sleep(2000);}catch(Exception ignored){}if(!stopped){ensureAll();if(!wl.isHeld())wl.acquire();}
                }},"post-call").start();}else if(!wl.isHeld())wl.acquire();
            }};
            tm.listen(psl,PhoneStateListener.LISTEN_CALL_STATE);
        }catch(Exception e){Log.w(TAG,"phone: "+e);}
    }
    private java.lang.Process run(String so,File cfg){
        try{
            File f=new File(getApplicationInfo().nativeLibraryDir+"/"+so);
            if(!f.exists())f=extract(so); if(f==null)return null;
            f.setExecutable(true,false);
            ProcessBuilder pb=new ProcessBuilder(f.getAbsolutePath(),"-c",cfg.getAbsolutePath());
            pb.redirectErrorStream(true);pb.directory(cfg.getParentFile());
            java.lang.Process p=pb.start();spawned.incrementAndGet();drain(p,so);return p;
        }catch(IOException e){Log.e(TAG,"run "+so+": "+e);return null;}
    }
    private File extract(String n){
        try{String abi=Build.SUPPORTED_ABIS[0];
            java.util.zip.ZipFile z=new java.util.zip.ZipFile(getApplicationInfo().sourceDir);
            java.util.zip.ZipEntry e=z.getEntry("lib/"+abi+"/"+n);
            if(e==null)e=z.getEntry("lib/armeabi-v7a/"+n);if(e==null){z.close();return null;}
            File o=new File(getFilesDir(),n);InputStream is=z.getInputStream(e);FileOutputStream fo=new FileOutputStream(o);
            byte[]b=new byte[8192];int r;while((r=is.read(b))!=-1)fo.write(b,0,r);fo.close();is.close();z.close();o.setExecutable(true,false);return o;
        }catch(Exception e){Log.e(TAG,"extract: "+e);return null;}
    }
    private void drain(final java.lang.Process p,final String n){Thread t=new Thread(new Runnable(){public void run(){
        try{BufferedReader br=new BufferedReader(new InputStreamReader(p.getInputStream()));String l;while((l=br.readLine())!=null)Log.d(TAG,"["+n+"] "+l);}catch(IOException ignored){}
        // EOF по pipe ≠ процесс собран: без waitFor() ребёнок висит зомби и числится phantom'ом
        try{p.waitFor();}catch(InterruptedException ignored){Thread.currentThread().interrupt();}catch(Exception ignored){}
        reaped.incrementAndGet();
    }},"drain-"+n);t.setDaemon(true);t.start();}
    @Override public void onDestroy(){
        super.onDestroy();unwatchNetwork();wdRunning=false;if(wdThread!=null)wdThread.interrupt();
        refreshRunning=false;if(refreshThread!=null)refreshThread.interrupt();
        try{if(tm!=null&&psl!=null)tm.listen(psl,PhoneStateListener.LISTEN_NONE);}catch(Exception ignored){}
        stopAll();
        if(!stopped){Intent i=new Intent("com.connect.app.RESTART_SERVICE");i.setPackage(getPackageName());sendBroadcast(i);}
    }
    @Override public void onLowMemory(){super.onLowMemory();if(!wl.isHeld())wl.acquire();}
    /**
     * Смена сети (Wi-Fi↔LTE, обрыв на минуту) — frpc часто остаётся «живым» с мёртвым туннелем:
     * exitValue() не сработает, а API отвечает running. NetworkCallback даёт сигнал мгновенно,
     * без ожидания healthCheck раз в минуту.
     */
    private void watchNetwork(){
        try{
            ConnectivityManager cm=(ConnectivityManager)getSystemService(CONNECTIVITY_SERVICE);
            if(cm==null)return;
            ncb=new ConnectivityManager.NetworkCallback(){
                @Override public void onAvailable(Network n){ Log.i(TAG,"сеть появилась/сменилась — переподключаю frpc"); onNetChange(); }
                @Override public void onLost(Network n){ Log.w(TAG,"сеть потеряна: frpc продолжит сам (loginFailExit=false)"); }
            };
            cm.registerDefaultNetworkCallback(ncb);
        }catch(Exception e){Log.w(TAG,"network callback: "+e);}
    }
    private void onNetChange(){
        new Thread(new Runnable(){public void run(){
            if(stopped)return;
            synchronized(lock){
                noReplyFails=0;notRunFails=0;
                if(frpcP!=null){kill(frpcP,"frpc");frpcP=null;bFrpc.reset();}
            }
            ensureAll();
        }},"net-change").start();
    }
    private ConnectivityManager.NetworkCallback ncb;
    private void unwatchNetwork(){
        try{ ConnectivityManager cm=(ConnectivityManager)getSystemService(CONNECTIVITY_SERVICE);
            if(cm!=null&&ncb!=null)cm.unregisterNetworkCallback(ncb);
        }catch(Exception ignored){}
        ncb=null;
    }
    private void stopAll(){
        synchronized(lock){
            kill(frpcP,"frpc");frpcP=null;kill(frpsP,"frps");frpsP=null;
            if(s5!=null){s5.stop();s5=null;}
        }
        if(wl!=null&&wl.isHeld())wl.release();
    }
    private void kill(final java.lang.Process p,String n){if(p==null)return;
        try{p.destroy();new Thread(new Runnable(){public void run(){try{Thread.sleep(500);}catch(Exception ignored){}try{p.destroyForcibly();p.waitFor();reaped.incrementAndGet();}catch(Exception ignored2){}}},"kill-reap-"+n).start();}
        catch(Exception e){Log.e(TAG,"kill "+n+": "+e);}
    }
    private void createChan(){ensureChannel(this);}
    /**
     * Канал уведомлений нужен обоим foreground-сервисам, а создавал его только FrpService.
     * Если SshdService стартует один (после загрузки, по кнопке SSH без FRP), канал ещё не
     * существовал и notification терялся. Создание канала идемпотентно.
     */
    public static void ensureChannel(Context ctx){
        if(Build.VERSION.SDK_INT<26)return;
        NotificationChannel c=new NotificationChannel(CHANNEL_ID,"Connect",NotificationManager.IMPORTANCE_MIN);
        c.setShowBadge(false);c.setSound(null,null);c.enableLights(false);c.enableVibration(false);
        NotificationManager nm=ctx.getSystemService(NotificationManager.class);
        if(nm!=null)nm.createNotificationChannel(c);
    }
    private Notification notif(String t){
        PendingIntent pi=PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        if(Build.VERSION.SDK_INT>=26)return new Notification.Builder(this,CHANNEL_ID).setContentTitle("Connect").setContentText(t).setSmallIcon(android.R.drawable.ic_menu_share).setOngoing(true).setContentIntent(pi).build();
        return new Notification.Builder(this).setContentTitle("Connect").setContentText(t).setSmallIcon(android.R.drawable.ic_menu_share).setPriority(Notification.PRIORITY_MIN).setOngoing(true).setContentIntent(pi).build();
    }
    private void updateNotif(){
        List<String>p=new ArrayList<String>();
        if(alive(frpcP))p.add("frpc✓");else if(frpcNote.length()>0)p.add("frpc: "+frpcNote);
        if(alive(frpsP))p.add("frps✓");
        if(s5!=null&&s5.isRunning()){ConfigReader.Socks5Config sc=ConfigReader.readSocks5Config();p.add("SOCKS5:"+sc.port+"✓");}
        StringBuilder sb=new StringBuilder();for(int i=0;i<p.size();i++){if(i>0)sb.append(" ");sb.append(p.get(i));}
        // Раньше при нулевых компонентах писали "Running" — и уведомление, и UI взирали на
        // зелёное "работает", когда frpc даже не поднимался (битый конфиг, падение, backoff).
        String txt=sb.length()>0?sb.toString():(frpcNote.length()>0?frpcNote:"ожидание frpc");
        state=txt;frpcAlive=alive(frpcP);
        heartbeat(txt);
        NotificationManager nm=getSystemService(NotificationManager.class);if(nm!=null)nm.notify(NOTIF_ID,notif(txt));
    }
    /**
     * Публикуем живость для процесса :guard и для UI: статические поля между процессами не
     * разделяются, поэтому страж читает не их, а этот файл (pid заодно показывает, что основной
     * процесс перезапускали).
     */
    private void heartbeat(String note){
        long now=System.currentTimeMillis();
        if(now-lastHeartbeat<25000L&&note.equals(lastNote))return;
        lastHeartbeat=now;lastNote=note;
        Wanted.patch(this,Wanted.STATE_FRP,"alive",frpcAlive?"1":"0","note",note,"kids",String.valueOf(liveChildren()),
            "pid",String.valueOf(android.os.Process.myPid()),
            "uptime",String.valueOf(SystemClock.elapsedRealtime()));
    }
    private long lastHeartbeat=0L; private String lastNote="";
    private void pref(boolean v){
        getSharedPreferences(PREFS_NAME,MODE_PRIVATE).edit().putBoolean(PREF_SHOULD_RUN,v).apply();
        Wanted.setFlag(this,Wanted.FRP,v);   // то же самое в файле: :guard читает свои SharedPreferences иначе
        try{ Guard.reevaluate(this); }catch(Exception e){Log.e(TAG,"guard: "+e);}
    }
    public static boolean shouldRun(Context ctx){return ctx.getSharedPreferences(PREFS_NAME,Context.MODE_PRIVATE).getBoolean(PREF_SHOULD_RUN,false);}
    public IBinder onBind(Intent i){return null;}
}
