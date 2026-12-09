package car.salt.player;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Roots reported by Android for the specific volume requested by the saved document. */
final class StorageRoutes {
    static final class Mount {
        final File root;
        final String id,state;
        Mount(File root,String id,String state){this.root=root;this.id=id;this.state=state;}
        boolean matches(String volume){return volume.equalsIgnoreCase(id)||volume.equalsIgnoreCase(root.getName());}
        boolean contains(String path){return path!=null&&(root.getPath().equals(path)||path.startsWith(root.getPath()+File.separator));}
        String label(){return volumeLabel(id.isEmpty()?root.getName():id);}
    }
    private static final Map<File,Mount> broadcasts=new LinkedHashMap<>();

    static Mount observe(Intent intent){
        Uri data=intent.getData();
        String path=data==null?null:data.getPath();
        if(path==null)return null;
        File root=new File(path);
        if(!root.isAbsolute()||root.getParent()==null)return null;
        String id="";
        if(Build.VERSION.SDK_INT>=24){
            try{
                Object value=intent.getParcelableExtra(StorageVolume.EXTRA_STORAGE_VOLUME);
                if(value instanceof StorageVolume){
                    StorageVolume volume=(StorageVolume)value;
                    id=volume.isPrimary()?"primary":nonNull(volume.getUuid());
                }
            }catch(RuntimeException ignored){}
        }
        String action=intent.getAction();
        String state=Intent.ACTION_MEDIA_MOUNTED.equals(action)?Environment.MEDIA_MOUNTED:
                Intent.ACTION_MEDIA_BAD_REMOVAL.equals(action)?Environment.MEDIA_BAD_REMOVAL:
                Intent.ACTION_MEDIA_EJECT.equals(action)?Environment.MEDIA_EJECTING:
                Intent.ACTION_MEDIA_REMOVED.equals(action)?Environment.MEDIA_REMOVED:Environment.MEDIA_UNMOUNTED;
        Mount mount=new Mount(root,id,state);
        synchronized(broadcasts){
            if(mounted(state)&&!mount.id.isEmpty()){
                Iterator<Mount> previous=broadcasts.values().iterator();
                while(previous.hasNext())if(previous.next().id.equalsIgnoreCase(mount.id))previous.remove();
            }
            broadcasts.remove(root);
            broadcasts.put(root,mount);
            if(broadcasts.size()>16)broadcasts.remove(broadcasts.keySet().iterator().next());
        }
        return mount;
    }

    static Map<File,String> roots(Context context,String volume){
        Map<File,String> roots=new LinkedHashMap<>();
        List<Mount> recent;
        synchronized(broadcasts){
            recent=new ArrayList<>(broadcasts.values());
        }
        Collections.reverse(recent);
        for(Mount mount:recent)if(mount.matches(volume))roots.put(mount.root,mount.state);
        StorageManager manager=context.getSystemService(StorageManager.class);
        if(manager!=null){
            if(Build.VERSION.SDK_INT>=24){
                try{for(StorageVolume item:manager.getStorageVolumes())addVolume(roots,volume,item);}
                catch(RuntimeException ignored){}
            }
            for(String method:new String[]{"getVolumeList","getVolumes"}){
                Object values=invoke(manager,method);
                if(values instanceof Object[])values=Arrays.asList((Object[])values);
                if(values instanceof Iterable)for(Object item:(Iterable<?>)values)addVolume(roots,volume,item);
            }
        }
        String safeName=volume.matches("[A-Za-z0-9_-]+")?volume:"";
        if("primary".equalsIgnoreCase(volume))addRoot(roots,Environment.getExternalStorageDirectory(),"");
        else if(!safeName.isEmpty()){
            File fallback=new File("/storage",safeName);
            try{addRoot(roots,fallback,fallback.isDirectory()?"":Environment.MEDIA_UNKNOWN);}
            catch(SecurityException ignored){addRoot(roots,fallback,Environment.MEDIA_UNKNOWN);}
        }
        return roots;
    }

    private static void addVolume(Map<File,String> roots,String volume,Object item){
        if(item==null)return;
        Object path=null;
        if(Build.VERSION.SDK_INT>=30&&item instanceof StorageVolume)path=((StorageVolume)item).getDirectory();
        if(path==null)path=invoke(item,"getPathFile");
        if(path==null)path=invoke(item,"getPath");
        File root=path instanceof File?(File)path:path instanceof String?new File((String)path):null;
        boolean primary=Boolean.TRUE.equals(invoke(item,"isPrimary"));
        if(root!=null && (primary&&"primary".equalsIgnoreCase(volume)||volume.equalsIgnoreCase(root.getName())
                ||volume.equalsIgnoreCase(value(item,"getUuid"))||volume.equalsIgnoreCase(value(item,"getFsUuid")))){
            addRoot(roots,root,value(item,"getState"));
        }
    }

    private static void addRoot(Map<File,String> roots,File root,String state){
        if(root==null||!root.isAbsolute()||root.getParent()==null)return;
        String reported=state.isEmpty()||state.matches("[0-9]+")?state(root):state;
        String existing=roots.get(root);
        if(existing==null||Environment.MEDIA_UNKNOWN.equals(existing))roots.put(root,reported);
    }

    static boolean mounted(String state){
        return Environment.MEDIA_MOUNTED.equals(state)||Environment.MEDIA_MOUNTED_READ_ONLY.equals(state);
    }
    static boolean unavailable(String state){
        switch(state){
            case Environment.MEDIA_UNMOUNTED:case Environment.MEDIA_REMOVED:case Environment.MEDIA_BAD_REMOVAL:
            case Environment.MEDIA_CHECKING:case Environment.MEDIA_EJECTING:case Environment.MEDIA_UNMOUNTABLE:
            case Environment.MEDIA_NOFS:case Environment.MEDIA_SHARED:return true;
            default:return false;
        }
    }
    static String state(File file){
        try{return nonNull(Environment.getExternalStorageState(file));}
        catch(RuntimeException ignored){return Environment.MEDIA_UNKNOWN;}
    }
    static String volumeLabel(String volume){
        if(volume.isEmpty())return "未知";
        return "primary".equalsIgnoreCase(volume)?"主存储":"卷#"+Integer.toHexString(volume.toLowerCase(Locale.ROOT).hashCode());
    }
    private static Object invoke(Object object,String method){
        try{return object.getClass().getMethod(method).invoke(object);}catch(Exception ignored){return null;}
    }
    private static String value(Object object,String method){Object result=invoke(object,method);return result==null?"":result.toString();}
    private static String nonNull(String value){return value==null?"":value;}
}
