package car.salt.player;

import android.content.Context;
import android.os.Build;
import android.util.Log;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Bounded, app-private history. Callers supply event descriptions, never raw request data. */
final class Journal {
    private static final int LIMIT = 128 * 1024;
    private static final ExecutorService worker = Executors.newSingleThreadExecutor();
    private static final SimpleDateFormat formatter = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.US);

    interface Reader { void accept(String snapshot, boolean success); }

    static void event(Context context, String message) {
        enqueue(context, message, null);
    }

    static void eventSync(Context context, String message) {
        writeEntry(context.getFilesDir(), new Date(), message, null, context);
    }

    static void localStream(Context context, android.net.Uri source, long elapsed, long requestAt, boolean opened) {
        localStream(context, source, elapsed, requestAt, opened, "");
    }

    static void localStream(Context context, android.net.Uri source, long elapsed, long requestAt, boolean opened, String extra) {
        if(elapsed<300)return;
        String suffix=(extra==null||extra.isEmpty())?"":"，"+extra;
        enqueue(context,"本地建流缓慢，建流="+elapsed+" ms，请求时开机="+requestAt+
                " ms，建流成功="+opened+suffix+"，建流后存储快照：",source);
    }

    private static void enqueue(Context context, String message, android.net.Uri source) {
        File dir = context.getFilesDir();
        Date when = new Date();
        worker.execute(() -> writeEntry(dir, when, message, source, context));
    }

    private static synchronized void writeEntry(File dir, Date when, String message, android.net.Uri source, Context context) {
        try {
            File current = new File(dir, "events.txt");
            File previous = new File(dir, "events.previous.txt");
            formatter.setTimeZone(TimeZone.getDefault());
            String stamp = formatter.format(when);
            String detail="";
            if(source!=null){
                try{detail=SourceAccess.storageSnapshot(context,source);}
                catch(RuntimeException ignored){detail="存储状态查询失败";}
            }
            byte[] entry = (stamp + "  " + message + detail + "\n").getBytes(StandardCharsets.UTF_8);
            if (current.length() + entry.length > LIMIT) {
                if (previous.exists() && !previous.delete()) throw new IOException("rotate");
                if (!current.renameTo(previous)) throw new IOException("rotate");
            }
            try (FileOutputStream out = new FileOutputStream(current, true)) { out.write(entry); }
        } catch (IOException ex) { Log.w("NewSalt", "日志写入失败", ex); }
    }

    static String version(Context c){try{return c.getPackageManager().getPackageInfo(c.getPackageName(),0).versionName;}catch(Exception e){return "未知";}}
    static void read(Context context, Reader reader) {
        File dir = context.getFilesDir();
        worker.execute(() -> {
            StringBuilder text = new StringBuilder("轻椒音乐 "+version(context)+" · Android " + Build.VERSION.RELEASE
                    + " · API " + Build.VERSION.SDK_INT + "（导出环境）\n"
                    + "以下按写入顺序排列，首个会话标记前的历史版本未确认。\n");
            try {
                for (String name : new String[]{"events.previous.txt", "events.txt"}) {
                    File file = new File(dir, name);
                    if (file.exists()) try (InputStream in = new FileInputStream(file)) {
                        String history=new String(Library.bytes(in, LIMIT), StandardCharsets.UTF_8);
                        text.append(history.replaceAll("(?m)^(.{29}  播放服务创建，版本=([^，\\r\\n]+)，会话=([^， ·\\r\\n]+))",
                                "\n──── 轻椒音乐 $2 · 会话 $3 ────\n$1"));
                    }
                }
            } catch (IOException ex) { reader.accept("", false); return; }
            reader.accept(text.toString(), true);
        });
    }
}
