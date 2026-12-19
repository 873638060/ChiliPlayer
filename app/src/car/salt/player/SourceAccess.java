package car.salt.player;

import android.content.*;
import android.net.Uri;
import android.provider.DocumentsContract;
import java.io.*;
import java.util.*;

final class SourceAccess {
    private static final String EXTERNAL_DOCUMENTS="com.android.externalstorage.documents";
    enum Problem { WAIT_FOR_VOLUME, AUTHORIZATION, FILE_MISSING, UNKNOWN }

    static final class Unavailable extends IOException {
        final Problem problem;
        final String errors,details;
        private final Paths paths;

        Unavailable(Attempt attempt){
            super("本地来源无法打开",attempt.last);
            paths=attempt.paths;
            errors=android.text.TextUtils.join("/",attempt.errors);
            details=paths.describe()+"，候选="+android.text.TextUtils.join("；",attempt.results);
            problem=paths.problem(attempt);
        }

        boolean matches(StorageRoutes.Mount mount){
            if(!paths.volume.isEmpty()){
                if(mount==null)return false;
                if(mount.matches(paths.volume))return true;
                if(paths.roots.containsKey(mount.root))return true;
                return false;
            }
            return paths.file==null||mount!=null&&mount.contains(paths.file.getPath());
        }
    }
    private static final android.util.LruCache<String,Uri> recent=new android.util.LruCache<>(256);
    private static final Map<String,String> volumePreference=new java.util.concurrent.ConcurrentHashMap<>();
    static void remember(Uri original,Uri resolved){recent.put(original.toString(),resolved);}
    static void clearRoutes(){recent.evictAll();volumePreference.clear();}
    static void clearRoute(Uri original){recent.remove(original.toString());}
    // A successful tag read can supply the audio descriptor route for the same document.
    // A failed fast open always falls back to fresh volume and permission resolution.
    static Uri lastVerified(Uri original){
        if(!"content".equals(original.getScheme()))return null;
        Uri route=recent.get(original.toString());
        if(route!=null&&"file".equals(route.getScheme())){
            try{
                File file=new File(route.getPath());
                if(!file.getCanonicalFile().equals(file))return null;
            }catch(IOException|SecurityException e){return null;}
        }
        return route;
    }
    private static String routeKind(String label){
        if(label==null)return "";
        int hash=label.indexOf('#');
        return hash>0?label.substring(0,hash):label;
    }

    private static final class Paths {
        final Uri original;
        final Map<Uri,String> choices=new LinkedHashMap<>();
        final Map<File,String> roots=new LinkedHashMap<>();
        final Map<File,String> files=new LinkedHashMap<>();
        File file;
        String volume="",grant="不适用";

        Paths(Uri original){
            this.original=original;
            choices.put(original,"原始"+("content".equals(original.getScheme())?"文档":"路径"));
        }

        void add(Uri uri,String label){if(!choices.containsKey(uri))choices.put(uri,label);}

        List<Uri> ordered(){
            ArrayList<Uri> result=new ArrayList<>(choices.keySet());
            String preferredKind=volume.isEmpty()?null:volumePreference.get(volume.toLowerCase(Locale.ROOT));
            if(preferredKind!=null&&!preferredKind.isEmpty()){
                ArrayList<Uri> promoted=new ArrayList<>();
                ArrayList<Uri> rest=new ArrayList<>();
                for(Uri uri:result){
                    if(preferredKind.equals(routeKind(choices.get(uri))))promoted.add(uri);
                    else rest.add(uri);
                }
                if(!promoted.isEmpty()){
                    result.clear();
                    result.addAll(promoted);
                    result.addAll(rest);
                }
            }
            Uri preferred=recent.get(original.toString());
            if(preferred!=null&&result.remove(preferred))result.add(0,preferred);
            return result;
        }

        String describe(){
            Set<String> states=new LinkedHashSet<>(roots.values());
            if(file!=null)states.add(StorageRoutes.state(file));
            states.remove("");
            return "存储卷="+StorageRoutes.volumeLabel(volume)
                    +"，挂载="+(states.isEmpty()?"未知":android.text.TextUtils.join("/",states))+"，目录读取授权="+grant;
        }

        Problem problem(Attempt attempt){
            String directState=file==null?"":StorageRoutes.state(file);
            boolean ready=StorageRoutes.mounted(directState),unmounted=StorageRoutes.unavailable(directState);
            for(String state:roots.values()){
                ready|=StorageRoutes.mounted(state);
                unmounted|=StorageRoutes.unavailable(state);
            }
            if(unmounted&&!ready)return Problem.WAIT_FOR_VOLUME;
            if(attempt.errors.size()==1&&attempt.errors.contains("SecurityException")
                    ||ready&&"未找到匹配".equals(grant)&&attempt.treeDenied)return Problem.AUTHORIZATION;
            if(attempt.errors.contains("FileNotFoundException")){
                if(file!=null&&missingInReadableFolder(file))return Problem.FILE_MISSING;
                if("存在匹配记录".equals(grant)){
                    for(Map.Entry<File,String> entry:files.entrySet()){
                        if(StorageRoutes.mounted(entry.getValue())&&missingInReadableFolder(entry.getKey()))return Problem.FILE_MISSING;
                    }
                }
            }
            return Problem.UNKNOWN;
        }
    }

    static final class Attempt {
        private final Paths paths;
        final List<Uri> candidates;
        final Set<String> errors=new LinkedHashSet<>();
        private final List<String> results=new ArrayList<>();
        private Exception last;
        private boolean treeDenied;

        Attempt(Context context,Uri original){paths=resolve(context,original);candidates=paths.ordered();}

        void failed(Uri uri,String phase,Exception exception){
            String type=exception instanceof SecurityException?"SecurityException":exception.getClass().getSimpleName();
            errors.add(type);
            String label=paths.choices.get(uri);
            results.add(label+"/"+phase+"/"+type);
            List<String> segments=uri.getPathSegments();
            treeDenied|=exception instanceof SecurityException&&segments.size()>=2&&"tree".equals(segments.get(0));
            last=exception;
        }

        void remember(Context context,Uri uri,boolean log){
            SourceAccess.remember(paths.original,uri);
            if(!paths.volume.isEmpty()){
                String kind=routeKind(paths.choices.get(uri));
                if(!kind.isEmpty())volumePreference.put(paths.volume.toLowerCase(Locale.ROOT),kind);
            }
            if(log&&!results.isEmpty())Journal.event(context,"本地路径恢复，采用="+paths.choices.get(uri)
                    +"，"+paths.describe()+"，已尝试="+android.text.TextUtils.join("；",results));
        }

        Unavailable unavailable(){
            clearRoute(paths.original);
            if(!paths.volume.isEmpty())volumePreference.remove(paths.volume.toLowerCase(Locale.ROOT));
            return new Unavailable(this);
        }
    }

    private static Paths resolve(Context context,Uri original){
        Paths paths=new Paths(original);
        if("file".equals(original.getScheme())&&original.getPath()!=null)paths.file=new File(original.getPath());
        if("content".equals(original.getScheme())){
            String doc=null;
            try{doc=DocumentsContract.getDocumentId(original);}catch(IllegalArgumentException ignored){}
            if(doc==null)return paths;
            String savedTree="";
            try{savedTree=DocumentsContract.getTreeDocumentId(original);}catch(IllegalArgumentException ignored){}
            paths.grant="未找到匹配";
            try{
                for(UriPermission grant:context.getContentResolver().getPersistedUriPermissions()){
                    if(!grant.isReadPermission()||!Objects.equals(original.getAuthority(),grant.getUri().getAuthority()))continue;
                    try{String root=DocumentsContract.getTreeDocumentId(grant.getUri());
                        if(root.equals(savedTree)||doc.equals(root)||doc.startsWith(root.endsWith(":")?root:root+"/")){
                            paths.grant="存在匹配记录";
                            paths.add(DocumentsContract.buildDocumentUriUsingTree(grant.getUri(),doc),"当前授权树");
                        }
                    }catch(IllegalArgumentException ignored){}
                }
            }catch(RuntimeException ignored){paths.grant="查询失败";}
            paths.add(DocumentsContract.buildDocumentUri(original.getAuthority(),doc),"独立文档");
            int colon=doc.indexOf(':');
            if(EXTERNAL_DOCUMENTS.equals(original.getAuthority())&&colon>0) {
                paths.volume=doc.substring(0,colon);
                String relative=doc.substring(colon+1);
                paths.roots.putAll(StorageRoutes.roots(context,paths.volume));
                for(Map.Entry<File,String> root:paths.roots.entrySet()){
                    try{
                        File base=root.getKey().getCanonicalFile(),file=new File(base,relative).getCanonicalFile();
                        if(file.getPath().startsWith(base.getPath()+File.separator)){
                            paths.files.put(file,root.getValue());
                            paths.add(Uri.fromFile(file),"卷内路径#"+paths.files.size());
                        }
                    }catch(IOException|SecurityException ignored){}
                }
            }
        }
        return paths;
    }

    private static boolean missingInReadableFolder(File file){
        File parent=file.getParentFile();
        try{
            if(parent==null||!parent.isDirectory()||file.exists())return false;
            String[] matches=parent.list((directory,name)->file.getName().equalsIgnoreCase(name));
            return matches!=null&&matches.length==0;
        }
        catch(SecurityException ignored){return false;}
    }

    static String storageSnapshot(Context context,Uri original){return resolve(context,original).describe();}
    static List<Uri> candidates(Context context,Uri original){return resolve(context,original).ordered();}
    static boolean matchesMount(Context context,Uri original,StorageRoutes.Mount mount){
        if(original==null||mount==null)return false;
        Paths paths=resolve(context,original);
        if(!paths.volume.isEmpty())return mount.matches(paths.volume)||paths.roots.containsKey(mount.root);
        return paths.file!=null&&mount.contains(paths.file.getPath());
    }
    static boolean isReadable(Context context,Uri original){
        if(original==null)return false;
        try(InputStream stream=open(context,original,false)){return stream!=null;}
        catch(IOException|RuntimeException ignored){return false;}
    }
    static void metadata(Context context,android.media.MediaMetadataRetriever reader,Uri original)throws IOException{
        for(Uri uri:candidates(context,original)){
            try{
                if("file".equals(uri.getScheme()))reader.setDataSource(uri.getPath());
                else reader.setDataSource(context,uri);
                return;
            }catch(Exception ignored){}
        }
        throw new IOException("无法读取音频元数据");
    }
    static InputStream open(Context context,Uri original)throws IOException{
        return open(context,original,false);
    }
    private static InputStream open(Context context,Uri original,boolean logRecovery)throws IOException{
        Attempt attempt=new Attempt(context,original);
        for(Uri uri:attempt.candidates){
            try{
                InputStream stream=context.getContentResolver().openInputStream(uri);
                if(stream!=null){attempt.remember(context,uri,logRecovery);return stream;}
                throw new FileNotFoundException();
            }catch(IOException|SecurityException|IllegalArgumentException ex){
                attempt.failed(uri,"读流",ex);
            }
        }
        throw attempt.unavailable();
    }
    /** Convert non-seekable document pipes to a seekable, private file for older decoders. */
    static File cache(Context context,Uri uri,java.util.concurrent.Callable<Boolean> cancelled)throws Exception{
        File file=null;
        boolean complete=false;
        try{
            try(InputStream in=open(context,uri,true)){
                file=File.createTempFile("playing-",".audio",context.getCacheDir());
                try(OutputStream out=new FileOutputStream(file)){
                    byte[] buffer=new byte[65536];int count;
                    while((count=in.read(buffer))!=-1){
                        if(cancelled.call())throw new InterruptedIOException();
                        if(file.getUsableSpace()<4*1024*1024)throw new IOException("可用存储空间不足");
                        out.write(buffer,0,count);
                    }
                }
            }
            complete=true;
            return file;
        }finally{if(!complete&&file!=null)file.delete();}
    }
    static void writeLog(Context context,Uri destination,byte[] data)throws IOException{
        IOException failure=new IOException("无法写入目标文件");
        for(String mode:new String[]{"wt","w"}){
            try(OutputStream out=context.getContentResolver().openOutputStream(destination,mode)){
                if(out==null)throw new IOException("目标不可写");
                out.write(data);
                return;
            }catch(IOException|IllegalArgumentException ex){failure=new IOException("无法写入目标文件",ex);}
        }
        throw failure;
    }
}
