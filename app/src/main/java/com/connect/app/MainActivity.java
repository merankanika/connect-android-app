package com.connect.app;
import android.Manifest; import android.app.*; import android.content.*;
import android.content.pm.PackageManager; import android.net.Uri; import android.os.*;
import android.provider.Settings; import android.util.Log; import android.view.View; import android.widget.*;
import java.io.*; import java.text.SimpleDateFormat; import java.util.*; import java.util.Locale;
public class MainActivity extends Activity {
    private static final String TAG="Connect.Main";
    private Button btnStart,btnStop,btnSshStart,btnSshStop,btnInit,btnAdb,btnSave,btnClear;
    private TextView tvStatus,tvSshStatus,tvInitStatus,tvLog; private ScrollView svLog;
    private final StringBuilder logBuf=new StringBuilder();
    private final Handler uiH=new Handler(Looper.getMainLooper());
    /** Кнопки и статусы раньше обновлялись только в onResume — "умерший" компонент висел зелёным. */
    private final Runnable uiTick=new Runnable(){public void run(){updateUI();uiH.postDelayed(this,5000);}};
    @Override protected void onCreate(Bundle s){
        super.onCreate(s);
        try{
            setContentView(R.layout.activity_main);
        CrashGuard.install(this);   // стек необработанного исключения — в files/crash.log и в «💾 лог»
            btnStart=(Button)findViewById(R.id.btn_start); btnStop=(Button)findViewById(R.id.btn_stop);
            btnSshStart=(Button)findViewById(R.id.btn_ssh_start); btnSshStop=(Button)findViewById(R.id.btn_ssh_stop);
            btnInit=(Button)findViewById(R.id.btn_init); btnAdb=(Button)findViewById(R.id.btn_adb);
            btnSave=(Button)findViewById(R.id.btn_save_log); btnClear=(Button)findViewById(R.id.btn_clear_log);
            tvStatus=(TextView)findViewById(R.id.tv_status); tvSshStatus=(TextView)findViewById(R.id.tv_ssh_status);
            tvInitStatus=(TextView)findViewById(R.id.tv_init_status);
        tvInitStatus.setOnClickListener(new View.OnClickListener(){ public void onClick(View v){ openAppPermissions(); }});
            svLog=(ScrollView)findViewById(R.id.sv_log); tvLog=(TextView)findViewById(R.id.tv_log);
            btnStart.setOnClickListener(new View.OnClickListener(){public void onClick(View v){safeStart();}});
            btnStop.setOnClickListener(new View.OnClickListener(){public void onClick(View v){safeStop();}});
            btnSshStart.setOnClickListener(new View.OnClickListener(){public void onClick(View v){startSshd();}});
            btnSshStop.setOnClickListener(new View.OnClickListener(){public void onClick(View v){stopSshd();}});
            btnInit.setOnClickListener(new View.OnClickListener(){public void onClick(View v){runInit();}});
            btnAdb.setOnClickListener(new View.OnClickListener(){public void onClick(View v){runAdb();}});
            btnSave.setOnClickListener(new View.OnClickListener(){public void onClick(View v){saveLog();}});
            btnClear.setOnClickListener(new View.OnClickListener(){public void onClick(View v){logBuf.setLength(0);if(tvLog!=null)tvLog.setText("");}});
            updateUI();
            new Handler(Looper.getMainLooper()).post(new Runnable(){public void run(){boot();}});
        }catch(Exception e){Log.e(TAG,"onCreate: "+e,e);}
    }
    @Override protected void onResume(){super.onResume();try{updateUI();uiH.removeCallbacks(uiTick);uiH.postDelayed(uiTick,2000);}catch(Exception ignored){}}
    @Override protected void onPause(){super.onPause();try{uiH.removeCallbacks(uiTick);}catch(Exception ignored){}}
    private void boot(){
        log("Connect v39 — FRP + SSH + SOCKS5 + надзор за bin/"); log("──────────────────────────────");
        if(!hasPerm()){log("⚠ Нажми START для разрешений");}
        else{log("✓ Доступ к файлам OK");ConfigReader.ensureDefaultConfigs();showCfg();}
        try{PowerManager pm=(PowerManager)getSystemService(POWER_SERVICE);
            if(pm!=null&&!pm.isIgnoringBatteryOptimizations(getPackageName())){
                log("⚠ Нажми на статус FRP — отключить оптимизацию батареи");
                tvStatus.setOnClickListener(new View.OnClickListener(){public void onClick(View v){
                    try{startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,Uri.parse("package:"+getPackageName())));}catch(Exception ignored){}
                }});
            }else log("✓ Оптимизация батареи: отключена");
        }catch(Exception ignored){}
        reqNotifPerm();
        AdbInitManager aim=new AdbInitManager(this);
        if(aim.isInitialized()){tvInitStatus.setText("✓ Инициализировано");tvInitStatus.setTextColor(0xFF1DB954);log("✓ WRITE_SECURE_SETTINGS: OK");}
        else{tvInitStatus.setText("○ ADB-автоактивация не настроена");tvInitStatus.setTextColor(0xFF9E9E9E);log("○ ⚡ INIT необязателен: туннель, SOCKS5 и SSH работают и без него");}
        try{String en=Settings.Secure.getString(getContentResolver(),Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if(en!=null&&en.contains(getPackageName()))log("✓ Спец. возможности: активны");
            else{log("⚠ Спец. возможности: не включены");log("  Настройки → Спец. возможности → Connect → ВКЛ");}
        }catch(Exception ignored){}
        guardStatus();
        miuiHint();
    }
    /** Пробуждение стража при каждом открытии приложения + что видно по ограничениям системы. */
    private void guardStatus(){
        try{
            Guard.check(this,"activity");              // rearm: после force-stop только открытие приложения всё переставляет
            log("страж: "+Guard.diag(this));
            log("автозапуск: "+HomeSetup.startupSummary(this));
            String cr=CrashGuard.summary(this);
            if(cr.indexOf("крашей не было")<0){ log("⚠ "+cr); log("  подробности: файлы приложения / crash.log"); }
            String[] chk=Hardening.noAdbChecklist(this);
            for(int i=0;i<chk.length;i++)log(chk[i]);
            int b=Guard.bucket(this);
            if(b>20){
                log("⊕ App Standby bucket = "+Guard.bucketName(b)+": система режет будильники и джобы приложения.");
                log("  Снять один раз (нужен adb shell, root не обязателен):");
                log("  adb shell sh /sdcard/Documents/Connect/"+Hardening.SCRIPT_NAME);
            }
            if(!Guard.jobScheduled(this))log("⊕ периодическая джоба не поставлена — проверит следующий запуск FRP/Activity");
        }catch(Exception e){Log.e(TAG,"guardStatus: "+e);}
    }
    private void showCfg(){
        try{File fc=ConfigReader.getFrpcConfig();if(fc==null)log("  frpc.toml не найден");
            else if(!ConfigReader.isConfigReady(fc))log("⚠ "+fc.getName()+": замени CHANGE_ME на свой сервер и токен ("+fc.getParent()+")");
            else log("✓ frpc: "+fc.getName());
            SshdService.SshdConfig sc=SshdService.readConfig();if(sc.enabled)log("✓ SSH: порт "+sc.port+" | "+sc.username);
            ConfigReader.Socks5Config s5=ConfigReader.readSocks5Config();if(s5.enabled)log("✓ SOCKS5: порт "+s5.port);
        }catch(Exception ignored){}
    }
    private void runInit(){
        btnInit.setEnabled(false);tvInitStatus.setText("⏳...");tvInitStatus.setTextColor(0xFFFFFF00);
        log("──────────────────────────────"); log("⚡ Запуск инициализации...");
        new Thread(new Runnable(){public void run(){
            new AdbInitManager(MainActivity.this).initialize(new AdbInitManager.InitCallback(){
                public void onProgress(final String m){runOnUiThread(new Runnable(){public void run(){log("  "+m);}});}
                public void onSuccess(final String m){runOnUiThread(new Runnable(){public void run(){
                    log(m);tvInitStatus.setText("✓ Инициализировано");tvInitStatus.setTextColor(0xFF1DB954);btnInit.setEnabled(true);
                    new AlertDialog.Builder(MainActivity.this).setTitle("✓ Готово!").setMessage(m).setPositiveButton("OK",null).show();
                }});}
                public void onError(final String m){runOnUiThread(new Runnable(){public void run(){
                    log("❌ "+m);tvInitStatus.setText("○ Не инициализировано");tvInitStatus.setTextColor(0xFFFF8C00);btnInit.setEnabled(true);
                    new AlertDialog.Builder(MainActivity.this).setTitle("Ошибка").setMessage(m).setPositiveButton("OK",null).show();
                }});}
            });
        }},"init").start();
    }
    private void runAdb(){
        btnAdb.setEnabled(false); log("──────────────────────────────"); log("🔌 Запуск ADB daemon...");
        new Thread(new Runnable(){public void run(){
            new AdbManager(MainActivity.this).enableAndGetPort(new AdbManager.Callback(){
                public void onLog(final String m){runOnUiThread(new Runnable(){public void run(){log("  "+m);}});}
                public void onSuccess(final int port){runOnUiThread(new Runnable(){public void run(){
                    log("✓ ADB работает на порту "+port);
                    log("  Подключись: adb connect <device_ip>:"+port);
                    btnAdb.setEnabled(true);
                    new AlertDialog.Builder(MainActivity.this)
                        .setTitle("✓ ADB запущен!")
                        .setMessage("Порт: "+port+"\n\nПодключись:\nadb connect <ip>:"+port)
                        .setPositiveButton("OK",null).show();
                }});}
                public void onError(final String m){runOnUiThread(new Runnable(){public void run(){
                    log("❌ "+m);btnAdb.setEnabled(true);
                    new AlertDialog.Builder(MainActivity.this).setTitle("ADB").setMessage(m).setPositiveButton("OK",null).show();
                }});}
            });
        }},"adb-start").start();
    }
    private void safeStart(){if(!hasPerm()){reqPerm();return;}doStart();}
    private void safeStop(){try{doStop();}catch(Exception e){Log.e(TAG,e.getMessage());}}
    private void doStart(){
        log("Запуск FRP..."); Intent s=new Intent(this,FrpService.class);s.putExtra(FrpService.EXTRA_MANUAL,true);
        if(Build.VERSION.SDK_INT>=26)startForegroundService(s);else startService(s);
        Guard.schedule(this);   // будильник + периодическая джоба: после force-stop это единственное, что нас будит
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable(){public void run(){updateUI();}},500);
    }
    private void doStop(){
        log("Остановка FRP..."); Guard.reevaluate(this);   // снимает стража, только если и SSH больше не нужен
        Intent s=new Intent(this,FrpService.class);s.setAction(FrpService.ACTION_STOP);
        if(Build.VERSION.SDK_INT>=26)startForegroundService(s);else startService(s);
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable(){public void run(){updateUI();}},500);
    }
    private void startSshd(){
        log("Запуск SSH..."); Intent s=new Intent(this,SshdService.class);
        if(Build.VERSION.SDK_INT>=26)startForegroundService(s);else startService(s);
        SshdService.SshdConfig cfg=SshdService.readConfig();log("✓ SSH: порт "+cfg.port+" | "+cfg.username);
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable(){public void run(){updateUI();}},500);
    }
    private void stopSshd(){
        log("Остановка SSH..."); Intent s=new Intent(this,SshdService.class);s.setAction(SshdService.ACTION_STOP);
        if(Build.VERSION.SDK_INT>=26)startForegroundService(s);else startService(s);
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable(){public void run(){updateUI();}},500);
    }
    private void saveLog(){
        try{String ts=new SimpleDateFormat("yyyyMMdd_HHmmss",Locale.US).format(new Date());
            File f=new File(ConfigReader.getConfigDir(),"connect_log_"+ts+"_.txt");
            FileWriter fw=new FileWriter(f);fw.write("Connect Log — "+new Date()+"\nDevice: "+Build.MODEL+" Android "+Build.VERSION.RELEASE+"\n──────────────────────────────\n");
            fw.write(logBuf.toString());
            fw.write("\n──────── диагностика живучести ────────\n");
            fw.write(Guard.diag(this)+"\n");
            fw.write(CrashGuard.summary(this)+"\n");
            String[] chk=Hardening.noAdbChecklist(this);
            for(int i=0;i<chk.length;i++)fw.write(chk[i]+"\n");
            fw.write("файлы состояния: guard="+Wanted.state(this,Wanted.STATE_GUARD)
                +" frp="+Wanted.state(this,Wanted.STATE_FRP)
                +" sshd="+Wanted.state(this,Wanted.STATE_SSHD)+"\n");
            fw.write("автозапуск: "+HomeSetup.startupSummary(this)+"\n");
            fw.write("crash.log (хвост):\n"+CrashGuard.tail(this,1500)+"\n");
            fw.write("startup.log (хвост):\n"+HomeSetup.tail(this,3000)+"\n");
            fw.close();
            log("✓ Лог: "+f.getName());Toast.makeText(this,f.getAbsolutePath(),Toast.LENGTH_LONG).show();
        }catch(Exception e){log("❌ "+e.getMessage());}
    }
    private void updateUI(){
        try{
            boolean fr=FrpService.shouldRun(this);boolean frLive=fr&&FrpService.frpcAlive;
            tvStatus.setText(fr?(frLive?"● FRP Running":"◐ FRP: "+(FrpService.state.length()>0?FrpService.state:"поднимаю...")):"○ FRP Stopped");
            tvStatus.setTextColor(frLive?0xFF1DB954:(fr?0xFFFFC080:0xFFCF6679));
            btnStart.setEnabled(!fr);btnStop.setEnabled(fr);
            boolean sr=SshdService.isRunning(this);boolean srLive=sr&&SshdService.processAlive;
            tvSshStatus.setText(sr?(srLive?"● SSH Running":"◐ SSH: поднимаю..."):"○ SSH Stopped");
            tvSshStatus.setTextColor(srLive?0xFF1DB954:(sr?0xFFFFC080:0xFFCF6679));
            btnSshStart.setEnabled(!sr);btnSshStop.setEnabled(sr);
        }catch(Exception e){Log.e(TAG,"updateUI: "+e);}
    }
    /** Android 13+: без этого разрешения notification foreground-сервиса не показывается (сам сервис работает). */
    private void reqNotifPerm(){
        try{
            if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED){
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},2);
            }
        }catch(Exception ignored){}
    }
    private void log(final String m){
        Log.d(TAG,m);
        String ts=new SimpleDateFormat("HH:mm:ss",Locale.US).format(new Date());
        logBuf.append("[").append(ts).append("] ").append(m).append("\n");
        if(tvLog==null)return;
        runOnUiThread(new Runnable(){public void run(){try{tvLog.append(m+"\n");if(svLog!=null)svLog.post(new Runnable(){public void run(){svLog.fullScroll(View.FOCUS_DOWN);}});}catch(Exception ignored){}}});
    }
    private boolean hasPerm(){try{if(Build.VERSION.SDK_INT>=30)return Environment.isExternalStorageManager();return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)==PackageManager.PERMISSION_GRANTED;}catch(Exception e){return true;}}
    private void reqPerm(){try{if(Build.VERSION.SDK_INT>=30){try{startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,Uri.parse("package:"+getPackageName())));}catch(Exception e){startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));}}else{requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE,Manifest.permission.WRITE_EXTERNAL_STORAGE},1);}}catch(Exception e){log("Настройки → Приложения → Connect → Разрешения");}}
    /** Приложения → разрешения приложения: там и «Автозапуск», и «Изменение системных настроек». */
    private void openAppPermissions(){
        if(Hardening.openMiuiPermissionEditor(this))return;
        try{
            Intent i=new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            i.setData(android.net.Uri.fromParts("package",getPackageName(),null));
            startActivity(i);
        }catch(Exception e){Log.e(TAG,"perm screen: "+e);}
    }
    private void miuiHint(){
        try{String v=(String)Class.forName("android.os.SystemProperties").getMethod("get",String.class).invoke(null,"ro.miui.ui.version.name");
            if(v==null||v.isEmpty())return;
            SharedPreferences p=getSharedPreferences(FrpService.PREFS_NAME,MODE_PRIVATE);
            if(p.getBoolean("miui_v22",false))return;p.edit().putBoolean("miui_v22",true).apply();
            new AlertDialog.Builder(this).setTitle("MIUI: настройка").setMessage("1. Автозапуск → ВКЛ\n2. Батарея → Без ограничений\n3. Спец. возможности → Connect → ВКЛ\n4. ⚡ INIT").setPositiveButton("OK",null).show();
        }catch(Exception ignored){}
    }
}
