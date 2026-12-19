package car.salt.player;

import java.io.*;
import java.nio.charset.Charset;
import java.util.*;
import org.json.*;

/** Bounded readers for ID3v2 TXXX and FLAC Vorbis comments. */
final class ReplayGain {
    static Double number(String value){
        try{double n=Double.parseDouble(value.trim().replaceFirst("(?i)\\s*dB$", ""));return Double.isNaN(n)||Double.isInfinite(n)?null:n;}catch(Exception e){return null;}
    }
    static double db(JSONObject tags){
        if(tags==null)return 0;
        Double gain=number(tags.optString("trackGain", ""));String peakKey="trackPeak";
        if(gain==null){gain=number(tags.optString("albumGain",""));peakKey="albumPeak";}
        if(gain==null)return 0;
        double result=Math.max(-60,Math.min(20,gain));
        Double peak=number(tags.optString(peakKey,""));
        if(peak!=null&&peak>0)result=Math.min(result,-20*Math.log10(peak));
        return Math.max(-60,result);
    }
    static void tag(JSONObject tags,String key,String value)throws JSONException{
        String k=key.trim().toUpperCase(Locale.ROOT);String field=null;
        if(k.equals("REPLAYGAIN_TRACK_GAIN"))field="trackGain";
        if(k.equals("REPLAYGAIN_TRACK_PEAK"))field="trackPeak";
        if(k.equals("REPLAYGAIN_ALBUM_GAIN"))field="albumGain";
        if(k.equals("REPLAYGAIN_ALBUM_PEAK"))field="albumPeak";
        Double n=number(value);if(field!=null&&n!=null)tags.put(field,n);
    }
    static int integer(byte[] b,int p,boolean sync){int n=0;for(int i=0;i<4;i++)n=(n<<(sync?7:8))|(b[p+i]&(sync?127:255));return n;}
    static int little(byte[] b,int p){return (b[p]&255)|((b[p+1]&255)<<8)|((b[p+2]&255)<<16)|((b[p+3]&255)<<24);}
    static void skip(DataInputStream in,int n)throws IOException{while(n>0){int used=in.skipBytes(n);if(used==0){in.readByte();used=1;}n-=used;}}
    private static void skipBytes(InputStream in,long n)throws IOException{
        while(n>0){
            long used=in.skip(n);
            if(used<=0){
                if(in.read()<0)throw new EOFException();
                used=1;
            }
            n-=used;
        }
    }
    private static void readFully(InputStream in,byte[] buf,int off,int len)throws IOException{
        while(len>0){
            int n=in.read(buf,off,len);
            if(n<0)throw new EOFException();
            off+=n;len-=n;
        }
    }
    private static int readByte(InputStream in)throws IOException{
        int b=in.read();
        if(b<0)throw new EOFException();
        return b;
    }
    static JSONObject read(android.content.Context context,android.net.Uri uri)throws Exception{
        try(InputStream input=SourceAccess.open(context,uri)){
            JSONObject result=read(input);if(result.length()>0)return result;
            if(input instanceof FileInputStream){java.nio.channels.FileChannel channel=((FileInputStream)input).getChannel();
                try{ape(channel,result);if(result.length()==0)mp4(channel,0,channel.size(),0,result);}catch(java.io.IOException notSeekable){}
            }
            return result;
        }
    }
    static byte[] at(java.nio.channels.FileChannel channel,long position,int size)throws IOException{
        if(position<0||size<0||position+size>channel.size())throw new EOFException();
        byte[] bytes=new byte[size];java.nio.ByteBuffer b=java.nio.ByteBuffer.wrap(bytes);channel.position(position);while(b.hasRemaining()){if(channel.read(b)<0)throw new EOFException();}return bytes;
    }
    static void ape(java.nio.channels.FileChannel channel,JSONObject tags)throws Exception{
        long end=channel.size();if(end<32)return;
        if(end>=128&&new String(at(channel,end-128,3),"US-ASCII").equals("TAG"))end-=128;
        byte[] footer=at(channel,end-32,32);if(!new String(footer,0,8,"US-ASCII").equals("APETAGEX"))return;
        int size=little(footer,12),count=little(footer,16);if(size<32||size>4*1024*1024||count<0||count>4096)return;
        byte[] data=at(channel,end-size,size-32);int p=0;
        for(int i=0;i<count&&p+8<=data.length;i++){int length=little(data,p),flags=little(data,p+4);p+=8;int start=p;while(p<data.length&&data[p]!=0)p++;if(p==data.length)return;String key=new String(data,start,p-start,"UTF-8");p++;if(length<0||length>data.length-p)return;if((flags&6)==0)tag(tags,key,new String(data,p,length,"UTF-8"));p+=length;}
    }
    static void mp4(java.nio.channels.FileChannel channel,long start,long end,int depth,JSONObject tags)throws Exception{
        if(depth>8)return;int count=0;
        for(long p=start;p+8<=end&&count++<10000;){byte[] header=at(channel,p,8);long length=integer(header,0,false)&0xffffffffL;int prefix=8;String type=new String(header,4,4,"ISO-8859-1");
            if(length==1){byte[] wide=at(channel,p+8,8);length=java.nio.ByteBuffer.wrap(wide).getLong();prefix=16;}else if(length==0)length=end-p;
            if(length<prefix||length>end-p)return;long body=p+prefix,limit=p+length;
            if(type.equals("moov")||type.equals("udta")||type.equals("ilst"))mp4(channel,body,limit,depth+1,tags);
            else if(type.equals("meta")&&body+4<=limit)mp4(channel,body+4,limit,depth+1,tags);
            else if(type.equals("----")&&length<=1024*1024){String name="",value="";for(long q=body;q+8<=limit;){byte[] sub=at(channel,q,8);int n=integer(sub,0,false);if(n<8||n>limit-q)break;String kind=new String(sub,4,4,"US-ASCII");if(kind.equals("name")&&n>=12)name=new String(at(channel,q+12,n-12),"UTF-8");if(kind.equals("data")&&n>=16)value=new String(at(channel,q+16,n-16),"UTF-8");q+=n;}tag(tags,name,value);}
            p=limit;
        }
    }
    static void comments(byte[] data,int p,JSONObject tags)throws Exception{
        if(p+8>data.length)return;int vendor=little(data,p);p+=4;if(vendor<0||vendor>data.length-p-4)return;p+=vendor;int count=little(data,p);p+=4;
        for(int i=0;i<count&&p+4<=data.length;i++){int n=little(data,p);p+=4;if(n<0||n>data.length-p)return;String text=new String(data,p,n,"UTF-8");p+=n;int split=text.indexOf('=');if(split>0)tag(tags,text.substring(0,split),text.substring(split+1));}
    }
    static void ogg(DataInputStream in,JSONObject tags)throws Exception{
        ByteArrayOutputStream packet=new ByteArrayOutputStream();int total=0;
        for(int page=0;page<128&&total<4*1024*1024;page++){byte[] head=new byte[27];in.readFully(head);if(!new String(head,0,4,"US-ASCII").equals("OggS"))return;int count=head[26]&255;byte[] lengths=new byte[count];in.readFully(lengths);
            for(byte raw:lengths){int length=raw&255;byte[] part=new byte[length];in.readFully(part);packet.write(part);total+=length;if(packet.size()>1024*1024)return;if(length<255){byte[] data=packet.toByteArray();packet.reset();if(data.length>=8&&new String(data,0,8,"US-ASCII").equals("OpusTags")){comments(data,8,tags);return;}if(data.length>=7&&data[0]==3&&new String(data,1,6,"US-ASCII").equals("vorbis")){comments(data,7,tags);return;}}}
        }
    }
    static JSONObject read(InputStream source)throws Exception{return read(source,false);}
    static JSONObject read(InputStream source,boolean titles)throws Exception{
        JSONObject tags=new JSONObject();
        InputStream stream=source instanceof FileInputStream?source:new BufferedInputStream(source,8192);
        byte[] magic=new byte[4];
        readFully(stream,magic,0,4);
        if(magic[0]=='O'&&magic[1]=='g'&&magic[2]=='g'&&magic[3]=='S'){
            ByteArrayInputStream prefix=new ByteArrayInputStream(magic);
            ogg(new DataInputStream(new SequenceInputStream(prefix,stream)),tags);
            return tags;
        }
        if(magic[0]=='I'&&magic[1]=='D'&&magic[2]=='3'){
            byte[] head=new byte[10];
            System.arraycopy(magic,0,head,0,4);
            readFully(stream,head,4,6);
            int version=head[3]&255,size=integer(head,6,true);
            if((version!=3&&version!=4)||size<0||size>16*1024*1024||(head[5]&128)!=0)return tags;
            int consumed=0;
            if((head[5]&64)!=0){
                if(size<4)return tags;
                byte[] ext=new byte[4];readFully(stream,ext,0,4);consumed+=4;
                int extSize=integer(ext,0,version==4);
                int toSkip=version==3?extSize:Math.max(0,extSize-4);
                if(toSkip<0||consumed+toSkip>size)return tags;
                skipBytes(stream,toSkip);consumed+=toSkip;
            }
            byte[] frameHeader=new byte[10];
            while(consumed+10<=size){
                readFully(stream,frameHeader,0,10);consumed+=10;
                if(frameHeader[0]==0)break;
                String id=new String(frameHeader,0,4,"ISO-8859-1");
                int len=integer(frameHeader,4,version==4);
                int flags=frameHeader[9]&255;
                if(len<=0||len>size-consumed)break;
                boolean wantTitle=titles&&id.equals("TIT2")&&flags==0&&len<=65536;
                boolean wantTxxx=id.equals("TXXX")&&flags==0&&len<=65536;
                if(wantTitle||wantTxxx){
                    byte[] payload=new byte[len];readFully(stream,payload,0,len);consumed+=len;
                    if(wantTitle){
                        int encoding=payload[0]&255;
                        if(encoding<=3){
                            String[] names={"ISO-8859-1","UTF-16","UTF-16BE","UTF-8"};
                            String title=new String(payload,1,len-1,names[encoding]).replace("\u0000","").trim();
                            if(!title.isEmpty())tags.put("title",title);
                        }
                    }else{
                        int enc=payload[0]&255;
                        String charset=enc==1?"UTF-16":enc==2?"UTF-16BE":enc==3?"UTF-8":"ISO-8859-1";
                        String text=new String(payload,1,len-1,Charset.forName(charset));
                        int zero=text.indexOf('\0');
                        if(zero>=0)tag(tags,text.substring(0,zero),text.substring(zero+1).replace("\0","").replace("\uFEFF",""));
                    }
                }else{
                    skipBytes(stream,len);consumed+=len;
                }
            }
        }else if(magic[0]=='f'&&magic[1]=='L'&&magic[2]=='a'&&magic[3]=='C'){
            int total=0;boolean last=false;
            while(!last&&total<32*1024*1024){
                int type=readByte(stream);last=(type&128)!=0;
                int size=(readByte(stream)<<16)|(readByte(stream)<<8)|readByte(stream);
                total+=size;
                if((type&127)!=4||size>1024*1024){skipBytes(stream,size);continue;}
                byte[] b=new byte[size];readFully(stream,b,0,size);
                if(size>=8){
                    int vendor=little(b,0);
                    if(vendor>=0&&vendor<=size-8){
                        int p=4+vendor,count=little(b,p);p+=4;
                        for(int i=0;i<count&&p+4<=size;i++){
                            int len=little(b,p);p+=4;
                            if(len<0||len>size-p)break;
                            String text=new String(b,p,len,"UTF-8");p+=len;
                            int split=text.indexOf('=');
                            if(split>0)tag(tags,text.substring(0,split),text.substring(split+1));
                            if(titles&&text.regionMatches(true,0,"TITLE=",0,6)&&!text.substring(6).trim().isEmpty())tags.put("title",text.substring(6).trim());
                        }
                    }
                }
                break;
            }
        }
        return tags;
    }
}
