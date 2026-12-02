package car.salt.player;
import java.nio.*;
import java.nio.charset.*;
import java.util.*;
import java.util.regex.*;
import org.json.*;

final class Lyrics {
    static String decode(byte[] bytes){
        if(bytes==null)return "";
        if(bytes.length>=2&&((bytes[0]==(byte)0xff&&bytes[1]==(byte)0xfe)||(bytes[0]==(byte)0xfe&&bytes[1]==(byte)0xff)))return new String(bytes,Charset.forName("UTF-16"));
        try{return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString().replace("\uFEFF","");}
        catch(CharacterCodingException e){return new String(bytes,Charset.forName("GB18030"));}
    }
    static TreeMap<Integer,String> parse(String text){
        TreeMap<Integer,String> parsed=new TreeMap<>();long offset=0;
        Matcher adjustment=Pattern.compile("(?i)\\[offset:([+-]?\\d+)\\]").matcher(text);while(adjustment.find())try{offset=Long.parseLong(adjustment.group(1));}catch(Exception ignored){}
        Pattern pat=Pattern.compile("\\[(\\d{1,6}):(\\d{2})(?:[.:](\\d{1,3}))?\\]");
        ArrayList<Integer> stamps=new ArrayList<>();
        for(String line:text.split("\n")){
            Matcher m=pat.matcher(line);
            String word=pat.matcher(line).replaceAll("").trim();
            if(m.find()){
                stamps.clear();
                do{
                    String fraction=(m.group(3)==null?"":m.group(3))+"000";
                    long time=(Long.parseLong(m.group(1))*60+Integer.parseInt(m.group(2)))*1000+
                        Integer.parseInt(fraction.substring(0,3))-offset;
                    int stamp=(int)Math.max(0,Math.min(Integer.MAX_VALUE,time));
                    stamps.add(stamp);
                    mergeLine(parsed,stamp,word);
                }while(m.find());
            }else if(!word.isEmpty()&&!word.startsWith("[")){
                for(int stamp:stamps)mergeLine(parsed,stamp,word);
            }else stamps.clear();
        }
        return parsed;
    }
    private static boolean hanOnlyLanguage(String value){
        boolean han=false;
        for(int i=0;i<value.length();i++){
            char c=value.charAt(i);
            if(c>=0x3400&&c<=0x9fff)han=true;
            else if(Character.isLetter(c))return false;
        }
        return han;
    }
    private static void mergeLine(TreeMap<Integer,String> result,int time,String word){
        String old=result.get(time);
        if(old==null||old.isEmpty()){result.put(time,word);return;}
        if(word.isEmpty()||Arrays.asList(old.split("\n")).contains(word))return;
        result.put(time,hanOnlyLanguage(old)&&!hanOnlyLanguage(word)?word+"\n"+old:old+"\n"+word);
    }
    static String structured(JSONObject reply){
        JSONObject list=reply.optJSONObject("lyricsList");
        JSONArray all=list==null?null:list.optJSONArray("structuredLyrics");
        if(all==null)return "";
        JSONObject original=null,chinese=null;
        for(int i=0;i<all.length();i++){
            JSONObject track=all.optJSONObject(i);
            if(track==null||track.optJSONArray("line")==null||track.optJSONArray("line").length()==0)continue;
            String lang=track.optString("lang").toLowerCase(Locale.ROOT);
            if(lang.matches("(zh|zho|chi|cmn)([-_].*)?")){
                if(chinese==null||(!chinese.optBoolean("synced")&&track.optBoolean("synced")))chinese=track;
            }else if(original==null||(!original.optBoolean("synced")&&track.optBoolean("synced")))original=track;
        }
        if(original==null){original=chinese;chinese=null;}
        if(original==null)return "";
        JSONArray rows=original.optJSONArray("line");
        Map<Long,String> translations=new HashMap<>();
        if(chinese!=null && original.optBoolean("synced") && chinese.optBoolean("synced")){
            JSONArray entries=chinese.optJSONArray("line");
            for(int i=0;i<entries.length();i++){
                JSONObject row=entries.optJSONObject(i);
                if(row!=null&&row.has("start"))translations.put(row.optLong("start")-chinese.optLong("offset"),row.optString("value"));
            }
        }
        StringBuilder out=new StringBuilder();
        for(int i=0;i<rows.length();i++){
            JSONObject row=rows.optJSONObject(i);if(row==null)continue;
            String prefix="",translation=null;
            if(original.optBoolean("synced")&&row.has("start")){
                long time=row.optLong("start")-original.optLong("offset");
                translation=translations.get(time);
                time=Math.max(0,time);
                prefix=String.format(Locale.ROOT,"[%02d:%02d.%03d]",time/60000,time/1000%60,time%1000);
            }else if(chinese!=null&&!original.optBoolean("synced")&&!chinese.optBoolean("synced")&&chinese.optJSONArray("line").length()==rows.length()){
                JSONObject second=chinese.optJSONArray("line").optJSONObject(i);
                if(second!=null)translation=second.optString("value");
            }
            String value=row.optString("value");
            out.append(prefix).append(value).append('\n');
            if(translation!=null&&!translation.isEmpty()&&!translation.equals(value))out.append(prefix).append(translation).append('\n');
        }
        return out.toString();
    }
}
