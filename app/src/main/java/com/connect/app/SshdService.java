package com.connect.app;
import android.app.*; import android.content.*; import android.os.*; import android.util.*;
import java.io.*; import java.security.*;
public class SshdService extends Service {
    private static final String TAG="Connect.Sshd";
    public static final String ACTION_STOP="com.connect.app.SSHD_STOP";
    public static final String PREF_SSHD_RUN="sshd_run";
    private static final long WD_INTERVAL_MS=10000L;
    /** Настоящее состояние процесса sshd-lite, а не «мы просили запустить». Читает MainActivity. */
    public static volatile boolean processAlive=false;
    private java.lang.Process sshdProcess; private boolean userStopped=false;
    private final Object lock=new Object();
    private final FrpService.Backoff backoff=new FrpService.Backoff();
    private volatile boolean wdRunning=false; private Thread wdThread;
    private static final java.util.concurrent.atomic.AtomicInteger spawned=new java.util.concurrent.atomic.AtomicInteger();
    private static final java.util.concurrent.atomic.AtomicInteger reaped=new java.util.concurrent.atomic.AtomicInteger();
    /** Живые sshd-lite (плюс по шеллу на сессию) — то же следствие phantom-учёта, что и в FrpService. */
    public static int liveChildren(){int n=spawned.get()-reaped.get();return n<0?0:n;}
    @Override public void onCreate(){
        super.onCreate();
        CrashGuard.install(this);
        // Уведомление описывается каналом FrpService. Если SSH поднимают без FRP (вотчдог после
        // загрузки, отдельная кнопка), канал ещё не создан — notification просто теряется.
        FrpService.ensureChannel(this);
        startWatchdog();
    }
    @Override public int onStartCommand(Intent intent,int f,int id){
        // startForeground ПЕРВЫМ делом, до разбора action: нас поднимают через
        // startForegroundService() (кнопка STOP, вотчдог), и если сервис при этом ещё не
        // создан, а startForeground не вызван в течение ~5 сек — система валит приложение
        // с RemoteServiceException.
        startForeground(2,notif("SSH starting..."));
        if(ACTION_STOP.equals(intent!=null?intent.getAction():null)){
            userStopped=true; pref(false);
            synchronized(lock){ kill(); }
            stopSelf(); return START_NOT_STICKY;
        }
        userStopped=false; keyRetried=false; pref(true);
        synchronized(lock){ if(alive(sshdProcess)){Log.d(TAG,"sshd alive, skip");return START_STICKY;} }
        new Thread(new Runnable(){public void run(){launch();}},"sshd-launcher").start();
        return START_STICKY;
    }
    private boolean alive(java.lang.Process p){if(p==null)return false;try{p.exitValue();return false;}catch(IllegalThreadStateException e){return true;}}

    /**
     * Вотчдог именно для sshd-lite: раньше перезапуск случался только если умирал ВЕСЬ сервис
     * (onDestroy) или если срабатывал внеш будильник. Живой сервис + мёртвый процесс был невидим.
     */
    private void startWatchdog(){
        if(wdRunning)return; wdRunning=true;
        wdThread=new Thread(new Runnable(){public void run(){
            while(wdRunning&&!userStopped){
                try{Thread.sleep(WD_INTERVAL_MS);}catch(InterruptedException e){break;}
                if(userStopped)break;
                if(!getSharedPreferences(FrpService.PREFS_NAME,MODE_PRIVATE).getBoolean(PREF_SSHD_RUN,false))break;
                synchronized(lock){
                    if(alive(sshdProcess)){processAlive=true;heartbeat("watchdog");continue;}
                    long now=SystemClock.elapsedRealtime();
                    if(sshdProcess!=null){Log.w(TAG,"sshd-lite упал, перезапускаюсь");sshdProcess=null;processAlive=false;backoff.died(now);}
                    if(!backoff.ready(now))continue;
                    launchLocked(false);
                }
            }
        }},"sshd-watchdog"); wdThread.setDaemon(true); wdThread.start();
    }
    private void launch(){ synchronized(lock){ launchLocked(false); } }
    /** Вызывать только владея lock — иначе вотчдог и ретрай ключа могут поднять два процесса. */
    private void launchLocked(boolean replace){
        SshdConfig cfg=readConfig();
        if(!cfg.enabled){
            // Обязательно гасим pref и флаг "пользователь остановил": иначе onDestroy увидит
            // sshd_run=true, разослёт RESTART_SSHD, вотчдог снова вызовет launch() — и так по кругу.
            userStopped=true;
            pref(false);
            Log.i(TAG,"sshd выключен в sshd.conf (enabled=false) — останавливаюсь");
            stopSelf(); return;
        }
        if(alive(sshdProcess)&&!replace)return;
        kill();
        try{
            File so=new File(getApplicationInfo().nativeLibraryDir+"/libsshd.so");
            if(!so.exists()) so=extract("libsshd.so");
            if(so==null){Log.e(TAG,"no libsshd.so");processAlive=false;backoff.died(SystemClock.elapsedRealtime());return;}
            so.setExecutable(true,false);
            File key=hostKeyFile();
            if(!key.exists()||key.length()==0) genKey(key);
            File bbBin=BusyboxSetup.ensureInstalled(this);
            ProcessBuilder pb=new ProcessBuilder(so.getAbsolutePath(),
                "--port",String.valueOf(cfg.port),"--shell",cfg.shell,
                "--keyfile",key.getAbsolutePath(),"--sftp",cfg.username+":"+cfg.password);
            pb.redirectErrorStream(true); pb.directory(getFilesDir());
            // busybox (ls/grep/awk/nc/...) доступен в шелле по короткому имени, без полного пути.
            // Если libsshd.so передаёт своё окружение дочернему шеллу - подхватится само.
            // Исполнять файлы из getFilesDir() Android не даёт (см. BusyboxSetup), поэтому
            // команды busybox/myip/sysinfo - это shell-функции в bin/profile.sh (". bin/profile.sh"),
            // а не бинарники в PATH. nativeLibraryDir сюда всё же добавляем - он исполняемый,
            // так что "libbusybox.so <applet>" можно вызвать и напрямую, без обёртки.
            String oldPath=System.getenv("PATH");
            pb.environment().put("PATH", getApplicationInfo().nativeLibraryDir+":"+bbBin.getAbsolutePath()
                +(oldPath!=null?":"+oldPath:":/system/bin:/system/xbin"));
            // HOME не задан в окружении процесса по умолчанию (у Android нет осмысленного
            // /etc/passwd для uid приложения) - из-за этого SFTP-клиенты (WinSCP "Домой" и т.п.)
            // уходили в /sdcard. Задаём явно - тогда "дом" сессии это папка приложения.
            pb.environment().put("HOME", getFilesDir().getAbsolutePath());
            // ENV=profile.sh пробовали для автозагрузки на mksh, но это меняет вид приглашения
            // (путь пропадает из PS1) - больше не ставим, активация остаётся ". bin/profile.sh" вручную.
            sshdProcess=pb.start();
            spawned.incrementAndGet();
            processAlive=true; backoff.started(SystemClock.elapsedRealtime()); heartbeat("SSH :"+cfg.port);
            Log.i(TAG,"sshd-lite started: port="+cfg.port+" user="+cfg.username);
            updateNotif("SSH :"+cfg.port+" ["+cfg.username+"] ✓");
            drain(sshdProcess,key);
        }catch(IOException e){Log.e(TAG,"launch: "+e);processAlive=false;backoff.died(SystemClock.elapsedRealtime());}
    }
    private File extract(String n){
        try{
            String abi=Build.SUPPORTED_ABIS[0];
            java.util.zip.ZipFile z=new java.util.zip.ZipFile(getApplicationInfo().sourceDir);
            java.util.zip.ZipEntry e=z.getEntry("lib/"+abi+"/"+n);
            if(e==null)e=z.getEntry("lib/armeabi-v7a/"+n);
            if(e==null){z.close();return null;}
            File o=new File(getFilesDir(),n);
            InputStream is=z.getInputStream(e); FileOutputStream fo=new FileOutputStream(o);
            byte[]b=new byte[8192];int r;while((r=is.read(b))!=-1)fo.write(b,0,r);
            fo.close();is.close();z.close();o.setExecutable(true,false);return o;
        }catch(Exception e){Log.e(TAG,"extract: "+e);return null;}
    }
    /** PKCS#8 -> PKCS#1: правильный обход TLV (тег и длина читаются раздельно на каждом шаге). */
    /**
     * Хост-ключ sshd-lite держим на общей памяти: при удалении приложения files/ стирается,
     * и после установки заново клиент видит «REMOTE HOST IDENTIFICATION HAS CHANGED» — ровно то,
     * чего пользователь просил избежать. Уже выданный ключ переезжает на новое место, а не
     * генерируется заново, поэтому отпечаток не меняется. Некуда писать (нет разрешения на
     * хранилище) — тихо остаёмся в files/: работает, но переустановку не переживёт.
     */
    private File hostKeyFile() {
        File shared=new File(ConfigReader.getConfigDir(),"ssh_host_key");
        File priv=new File(getFilesDir(),"ssh_host_key");
        if(shared.exists()&&shared.length()>0) return shared;
        if(priv.exists()&&priv.length()>0){
            try{
                java.io.FileInputStream in=new java.io.FileInputStream(priv);
                java.io.FileOutputStream out=new java.io.FileOutputStream(shared);
                byte[] buf=new byte[8192]; int n;
                while((n=in.read(buf))>0) out.write(buf,0,n);
                out.flush(); out.close(); in.close();
                if(shared.length()==priv.length()){ priv.delete(); return shared; }
            }catch(Exception e){ Log.w(TAG,"перенос host-ключа на sdcard не удался: "+e); }
            return priv;
        }
        return shared;
    }

    private void genKey(File f){
        try{
            KeyPairGenerator kpg=KeyPairGenerator.getInstance("RSA");kpg.initialize(2048);
            KeyPair kp=kpg.generateKeyPair();byte[]pkcs8=kp.getPrivate().getEncoded();
            int p=0;
            int[] outer=tlv(pkcs8,p); p+=outer[0];                 // SEQUENCE PrivateKeyInfo
            int[] ver=tlv(pkcs8,p);   p+=ver[0]+ver[1];             // INTEGER version
            int[] alg=tlv(pkcs8,p);   p+=alg[0]+alg[1];             // SEQUENCE AlgorithmIdentifier
            int[] oct=tlv(pkcs8,p);   p+=oct[0];                    // OCTET STRING, содержимое - готовый PKCS#1
            byte[]pkcs1=new byte[oct[1]]; System.arraycopy(pkcs8,p,pkcs1,0,oct[1]);
            java.io.FileWriter fw=new java.io.FileWriter(f);
            fw.write("-----BEGIN RSA PRIVATE KEY-----\n");
            String b64=android.util.Base64.encodeToString(pkcs1,android.util.Base64.NO_WRAP);
            for(int i=0;i<b64.length();i+=64)fw.write(b64.substring(i,Math.min(i+64,b64.length()))+"\n");
            fw.write("-----END RSA PRIVATE KEY-----\n"); fw.close();
            Log.i(TAG,"RSA key generated");
        }catch(Exception e){Log.e(TAG,"genKey: "+e);}
    }
    /** Читает один TLV-элемент DER начиная с байта ТЕГА. Возвращает {длина заголовка (тег+длина), длина содержимого}. */
    private int[] tlv(byte[]d,int p){
        int headerLen=1;
        int b=d[p+1]&0xFF;
        int contentLen;
        if(b<0x80){contentLen=b;headerLen+=1;}
        else{int n=b&0x7F;contentLen=0;for(int i=0;i<n;i++)contentLen=(contentLen<<8)|(d[p+2+i]&0xFF);headerLen+=1+n;}
        return new int[]{headerLen,contentLen};
    }
    private volatile boolean keyRetried=false;
    /** Читает вывод sshd-lite; если ключ оказался битым (старая версия/сбой), перегенерирует его один раз и перезапускает. */
    private void drain(final java.lang.Process p,final File key){Thread t=new Thread(new Runnable(){public void run(){
        try{
            BufferedReader br=new BufferedReader(new InputStreamReader(p.getInputStream()));
            String l;
            while((l=br.readLine())!=null){
                Log.d(TAG,"[sshd] "+l);
                if(!keyRetried&&l.contains("failed to parse private key")){
                    keyRetried=true;
                    Log.w(TAG,"host key невалиден, перегенерирую и перезапускаю sshd-lite");
                    key.delete();
                    new Thread(new Runnable(){public void run(){
                        try{Thread.sleep(500);}catch(InterruptedException ignored){}
                        // replace=true: битый ключ мог остаться в "живом" процессе, который
                        // сам не выходит — обычный launch() его бы не тронул.
                        synchronized(lock){ launchLocked(true); }
                    }},"sshd-key-retry").start();
                    return;
                }
            }
        }catch(IOException ignored){}
        try{p.waitFor();}catch(InterruptedException ignored){Thread.currentThread().interrupt();}catch(Exception ignored){}
        reaped.incrementAndGet();
    }},"sshd-drain");t.setDaemon(true);t.start();}
    /** pref + файл-дубл: флаг должен видеть и процесс :guard (см. Wanted). */
    private void pref(boolean v){
        getSharedPreferences(FrpService.PREFS_NAME,MODE_PRIVATE).edit().putBoolean(PREF_SSHD_RUN,v).apply();
        Wanted.setFlag(this,Wanted.SSHD,v);
        heartbeat(v?"запрошен":"остановлен");
        try{ Guard.reevaluate(this); }catch(Exception e){Log.e(TAG,"guard: "+e);}
    }
    private void heartbeat(String note){
        Wanted.patch(this,Wanted.STATE_SSHD,"alive",processAlive?"1":"0","note",note,"kids",String.valueOf(liveChildren()),
            "pid",String.valueOf(android.os.Process.myPid()));
    }
    private void kill(){
        processAlive=false;
        if(sshdProcess==null)return;
        try{sshdProcess.destroy();final java.lang.Process p=sshdProcess;
            new Thread(new Runnable(){public void run(){try{Thread.sleep(500);}catch(Exception ignored){}try{p.destroyForcibly();p.waitFor();reaped.incrementAndGet();}catch(Exception ignored2){}}},"sshd-reap").start();}
        catch(Exception e){Log.e(TAG,"kill: "+e);}
        sshdProcess=null;
    }
    @Override public void onDestroy(){
        super.onDestroy();
        wdRunning=false; if(wdThread!=null)wdThread.interrupt();
        synchronized(lock){ kill(); }
        if(getSharedPreferences(FrpService.PREFS_NAME,MODE_PRIVATE).getBoolean(PREF_SSHD_RUN,false)&&!userStopped){
            Intent i=new Intent("com.connect.app.RESTART_SSHD");i.setPackage(getPackageName());sendBroadcast(i);
        }
    }
    private Notification notif(String t){
        PendingIntent pi=PendingIntent.getActivity(this,1,new Intent(this,MainActivity.class),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        if(Build.VERSION.SDK_INT>=26)return new Notification.Builder(this,FrpService.CHANNEL_ID).setContentTitle("Connect SSH").setContentText(t).setSmallIcon(android.R.drawable.ic_menu_share).setOngoing(true).setContentIntent(pi).build();
        return new Notification.Builder(this).setContentTitle("Connect SSH").setContentText(t).setSmallIcon(android.R.drawable.ic_menu_share).setPriority(Notification.PRIORITY_MIN).setOngoing(true).setContentIntent(pi).build();
    }
    private void updateNotif(String t){NotificationManager nm=getSystemService(NotificationManager.class);if(nm!=null)nm.notify(2,notif(t));}
    public static class SshdConfig{public int port=8022;public String username="connect",password="Myconnect",shell="/system/bin/sh";public boolean enabled=true;}
    public static SshdConfig readConfig(){
        SshdConfig c=new SshdConfig();File f=new File(ConfigReader.getConfigDir(),"sshd.conf");
        if(!f.exists())return c;
        try{BufferedReader br=new BufferedReader(new FileReader(f));String l;
            while((l=br.readLine())!=null){l=l.trim();if(l.isEmpty()||l.startsWith("#"))continue;
                String[]p=l.split("=",2);if(p.length!=2)continue;String k=p[0].trim().toLowerCase(),v=p[1].trim();
                if("port".equals(k))c.port=Integer.parseInt(v);else if("username".equals(k))c.username=v;
                else if("password".equals(k))c.password=v;else if("shell".equals(k))c.shell=v;
                else if("enabled".equals(k))c.enabled=v.equals("true")||v.equals("1");}
            br.close();}catch(Exception e){Log.e(TAG,"readConfig: "+e);}
        return c;
    }
    /** true, если SSH должен работать (настройка), не зависит от того, жив ли процесс. */
    public static boolean isRunning(Context ctx){return ctx.getSharedPreferences(FrpService.PREFS_NAME,Context.MODE_PRIVATE).getBoolean(PREF_SSHD_RUN,false);}
    public IBinder onBind(Intent i){return null;}
}
