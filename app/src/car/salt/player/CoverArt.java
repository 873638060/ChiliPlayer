package car.salt.player;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;

final class CoverArt {
    private static final int MAX_BYTES = 4 * 1024 * 1024;
    private static final android.util.LruCache<String,Bitmap> playerCovers=
            new android.util.LruCache<String,Bitmap>(768*1024){
                @Override protected int sizeOf(String key,Bitmap b){return b.getByteCount();}
            };

    static String key(Track track) {
        if (track.remote()) {
            String cover = track.get("cover");
            return cover.isEmpty() ? null : track.get("server") + "|" + cover;
        }
        return track.mediaKey();
    }

    static Bitmap read(Context context, Track track, int limit) throws Exception {
        String key = key(track);
        if (key == null) return null;
        String blobKey="cover|"+key;
        synchronized(BlobCache.lockFor(blobKey)){
            if(Thread.currentThread().isInterrupted())return null;
            Bitmap image=limit<=384?playerCovers.get(key):null;
            if(image==null){
                byte[] data=BlobCache.get(context,blobKey,MAX_BYTES,()->bytes(context,track));
                if(Thread.currentThread().isInterrupted())return null;
                boolean shared=limit>=256&&limit<=384;
                image=decode(data,shared?384:limit);
                if(image!=null&&shared)playerCovers.put(key,image);
            }
            if(image==null)return null;
            int longest=Math.max(image.getWidth(),image.getHeight());
            if(longest<=limit)return image;
            return Bitmap.createScaledBitmap(image,Math.max(1,image.getWidth()*limit/longest),
                    Math.max(1,image.getHeight()*limit/longest),true);
        }
    }

    private static Bitmap decode(byte[] data,int limit){
        if (data == null) return null;
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, options);
        options.inSampleSize = 1;
        while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > limit)
            options.inSampleSize *= 2;
        options.inJustDecodeBounds = false;
        return BitmapFactory.decodeByteArray(data, 0, data.length, options);
    }

    private static byte[] bytes(Context context, Track track) throws Exception {
        if (!track.remote()) {
            MediaMetadataRetriever reader = new MediaMetadataRetriever();
            try {
                SourceAccess.metadata(context, reader, Uri.parse(track.id()));
                return reader.getEmbeddedPicture();
            } finally {
                reader.release();
            }
        }
        Server server = Server.load(context);
        if (!server.account().equals(track.get("server"))) return null;
        URL url = new URL(server.url("getCoverArt", "id", track.get("cover"), "size", "384"));
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(7000);
            int status = connection.getResponseCode();
            if (status == 404) return null;
            if (status != 200) throw new IOException("Cover HTTP " + status);
            return Library.bytes(connection.getInputStream(), MAX_BYTES);
        } finally {
            connection.disconnect();
        }
    }

    static Bitmap placeholder(Context context) {
        Bitmap image = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888);
        image.eraseColor(context.getColor(R.color.paper_day));
        Glyph record = new Glyph("record", context.getColor(R.color.blue_grey));
        record.setBounds(0, 0, image.getWidth(), image.getHeight());
        record.draw(new Canvas(image));
        return image;
    }
}
