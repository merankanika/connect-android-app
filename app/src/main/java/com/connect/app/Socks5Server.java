package com.connect.app;
import android.util.Log;
import java.io.*;
import java.net.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Pure Java SOCKS5 server (RFC 1928) with optional username/password auth (RFC 1929).
 * Поддерживается только COMMAND=CONNECT (TCP). BIND и UDP ASSOCIATE отклоняются как
 * command not supported (X'07').
 */
public class Socks5Server {
    private static final String TAG="Connect.Socks5";
    private static final int HANDSHAKE_TIMEOUT_MS=15000;  // таймер только на negotiation+connect
    private static final int CONNECT_TIMEOUT_MS=10000;
    private static final int MAX_CLIENTS=128;              // потолок потоков: телефон, а не сервер
    private final int port; private final String user,pass,dns; private final boolean auth;
    private ServerSocket ss; private final AtomicBoolean running=new AtomicBoolean(false);
    private final AtomicInteger clients=new AtomicInteger(0);
    public Socks5Server(int port,String u,String p){this(port,u,p,null);}
    /** dns - адрес сервера (например "1.1.1.1") для резолвинга доменных SOCKS5-запросов (ATYP=3)
     *  через выбранный ресолвер вместо того, что выдал оператор/роутер; null/"" - системный. */
    public Socks5Server(int port,String u,String p,String dns){this.port=port;this.user=u==null?"":u;this.pass=p==null?"":p;this.auth=!user.isEmpty();this.dns=dns;}
    public void start() throws IOException {
        ss=new ServerSocket(); ss.setReuseAddress(true); ss.bind(new InetSocketAddress(port));
        running.set(true);
        Thread t=new Thread(new Runnable(){public void run(){accept();}}, "socks5-accept");
        t.setDaemon(true); t.start();
        Log.i(TAG,"SOCKS5 on port "+port+(auth?" (auth)":" (open)"));
    }
    public boolean isRunning(){return running.get()&&ss!=null&&!ss.isClosed();}
    public int clientCount(){return clients.get();}
    public void stop(){running.set(false);try{if(ss!=null)ss.close();}catch(IOException ignored){}}
    private void accept(){
        while(running.get()){
            try{
                final Socket c=ss.accept();
                if(clients.get()>=MAX_CLIENTS){
                    Log.w(TAG,"слишком много соединений ("+clients.get()+"), новое отклонено");
                    fail(c,(byte)1); continue;
                }
                clients.incrementAndGet();
                Thread t=new Thread(new Runnable(){public void run(){try{handle(c);}finally{clients.decrementAndGet();closeQuietly(c);}}},"s5-c");
                t.setDaemon(true); t.start();
            }
            catch(IOException e){if(running.get())Log.w(TAG,"accept:"+e.getMessage());break;}
        }
    }
    private void handle(Socket c){   // все IOException уже пойманы внутри, иначе Runnable.run() не скомпилируется
        Socket tgt=null;
        try{
            // Таймер ТОЛЬКО на negotiation и на установку соединения с целью. После ответа
            // клиенту его надо снять: иначе любое соединение, простаивающее без трафика
            // дольше HANDSHAKE_TIMEOUT_MS (SSH keep-alive, долго открытая вкладка, чат),
            // молча разрывалось бы на пустом месте.
            c.setSoTimeout(HANDSHAKE_TIMEOUT_MS);
            InputStream in=c.getInputStream(); OutputStream out=c.getOutputStream();
            // Ошибки фазы greeting отвечаются 2-байтным {X'05',X'FF'}: 10-байтный REP тут
            // был бы нарушением RFC 1928 и сбил бы клиента с толку.
            int ver=rb(in);
            if(ver!=5){closeQuietly(c);return;}
            int nm=rb(in);
            if(nm<1){denyMethods(out,c);return;}
            byte[]ms=new byte[nm]; fill(in,ms);
            byte chosen=(byte)0xFF;
            for(byte m:ms){if(auth&&m==2){chosen=2;break;}if(!auth&&m==0){chosen=0;break;}}
            out.write(new byte[]{5,chosen});out.flush();
            if(chosen==(byte)0xFF){c.close();return;}
            if(chosen==2){
                if(rb(in)!=1){denyMethods(out,c);return;}   // подпротокол авторизации: VER обязан быть 0x01
                int ul=rb(in);byte[]u=new byte[ul];fill(in,u);int pl=rb(in);byte[]p=new byte[pl];fill(in,p);
                boolean ok=new String(u,"UTF-8").equals(user)&&new String(p,"UTF-8").equals(pass);
                out.write(new byte[]{1,ok?(byte)0:(byte)1});out.flush();
                if(!ok){c.close();return;}
            }
            int rver=rb(in);
            if(rver!=5){fail(c,(byte)1);return;}
            int cmd=rb(in);rb(in);int atyp=rb(in);
            String host;
            if(atyp==1){byte[]a=new byte[4];fill(in,a);host=InetAddress.getByAddress(a).getHostAddress();}
            else if(atyp==4){byte[]a=new byte[16];fill(in,a);host=InetAddress.getByAddress(a).getHostAddress();}
            else if(atyp==3){int l=rb(in);if(l<1||l>255){fail(c,(byte)1);return;}byte[]a=new byte[l];fill(in,a);host=new String(a,"UTF-8");}
            else{fail(c,(byte)8);return;}                       // address type not supported
            int dport=(rb(in)<<8)|rb(in);
            if(cmd!=1){fail(c,(byte)7);return;}                 // только CONNECT: BIND/UDP ASSOCIATE нет
            InetSocketAddress dest;
            if(atyp==3&&dns!=null&&dns.length()>0){
                // "Удалённый DNS" клиента: резолвим через выбранный сервер (например 1.1.1.1),
                // а не через то, что подсунет текущая сеть телефона. При сбое - откат на системный.
                try{dest=new InetSocketAddress(DnsResolver.resolve(host,dns,3000),dport);}
                catch(IOException e){Log.w(TAG,"dns("+dns+") fail for "+host+": "+e.getMessage());dest=new InetSocketAddress(host,dport);}
            }else dest=new InetSocketAddress(host,dport);
            try{tgt=new Socket();tgt.connect(dest,CONNECT_TIMEOUT_MS);}
            catch(IOException e){fail(c,(byte)4);return;}
            c.setSoTimeout(0);                                  // сним handshake-таймер: трафик может молчать сколько угодно
            byte[]la=tgt.getLocalAddress().getAddress();
            if(la.length==4){byte[]r=new byte[10];r[0]=5;r[3]=1;System.arraycopy(la,0,r,4,4);r[8]=(byte)((dport>>8)&0xFF);r[9]=(byte)(dport&0xFF);out.write(r);}
            else{byte[]r=new byte[22];r[0]=5;r[3]=4;System.arraycopy(la,0,r,4,16);r[20]=(byte)((dport>>8)&0xFF);r[21]=(byte)(dport&0xFF);out.write(r);}
            out.flush();
            relay(c,tgt);
        }catch(IOException e){
            String m=e.getMessage();
            if(m!=null&&!m.contains("Software caused connection abort")&&!m.contains("reset"))Log.d(TAG,"client: "+m);
        }finally{closeQuietly(tgt);}
    }
    private void denyMethods(OutputStream out,Socket c){
        try{out.write(new byte[]{5,(byte)0xFF});out.flush();}catch(IOException ignored){}
        closeQuietly(c);
    }
    /** Отказ по RFC 1928 (фаза запроса): REP с нулевым BND.ADDR/PORT, сокет закрывает вызывающий код. */
    private void fail(Socket c,byte rep){
        try{if(c!=null&&!c.isClosed()){c.getOutputStream().write(new byte[]{5,rep,0,1,0,0,0,0,0,0});c.getOutputStream().flush();}}
        catch(IOException ignored){}
        closeQuietly(c);
    }
    private static void closeQuietly(Socket s){if(s!=null)try{s.close();}catch(IOException ignored){}}
    private void relay(final Socket a,final Socket b){
        Thread t1=new Thread(new Runnable(){public void run(){pipe(a,b);}},"s5-p1");
        Thread t2=new Thread(new Runnable(){public void run(){pipe(b,a);}},"s5-p2");
        t1.setDaemon(true);t2.setDaemon(true);t1.start();t2.start();
        try{t1.join();}catch(InterruptedException ignored){}
        try{t2.join();}catch(InterruptedException ignored){}
    }
    private void pipe(Socket f,Socket t){
        try{InputStream in=f.getInputStream();OutputStream out=t.getOutputStream();byte[]buf=new byte[8192];int n;
            while((n=in.read(buf))!=-1){out.write(buf,0,n);out.flush();}
        }catch(IOException ignored){}
        finally{try{t.shutdownOutput();}catch(IOException ignored){}try{f.shutdownInput();}catch(IOException ignored){}}
    }
    private int rb(InputStream in)throws IOException{int b=in.read();if(b<0)throw new EOFException();return b;}
    private void fill(InputStream in,byte[]b)throws IOException{int o=0;while(o<b.length){int n=in.read(b,o,b.length-o);if(n<0)throw new EOFException();o+=n;}}
}
