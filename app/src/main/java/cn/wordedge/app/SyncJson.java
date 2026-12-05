package cn.wordedge.app;

import org.json.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;

final class SyncJson {
    static JSONObject object(String value) {
        try { return new JSONObject(value); }
        catch (JSONException error) { throw new IllegalArgumentException("同步记录格式错误", error); }
    }
    static JSONObject make(Object... pairs) {
        JSONObject result = new JSONObject();
        try {
            for (int i = 0; i < pairs.length; i += 2) result.put((String)pairs[i], pairs[i+1] == null ? JSONObject.NULL : pairs[i+1]);
            return result;
        } catch (JSONException error) { throw new IllegalArgumentException(error); }
    }
    static String canonical(Object value) {
        StringBuilder out=new StringBuilder();append(out,value);return out.toString();
    }
    private static void append(StringBuilder out,Object value) {
        if (value == null || value == JSONObject.NULL) {out.append("null");return;}
        if (value instanceof JSONObject object) {
            List<String> keys=new ArrayList<>();object.keys().forEachRemaining(keys::add);Collections.sort(keys);
            out.append('{');boolean first=true;
            for(String key:keys){if(!first)out.append(',');first=false;out.append(JSONObject.quote(key)).append(':');append(out,object.opt(key));}
            out.append('}');
        } else if(value instanceof JSONArray array) {
            out.append('[');for(int i=0;i<array.length();i++){if(i>0)out.append(',');append(out,array.opt(i));}out.append(']');
        } else if(value instanceof Number || value instanceof Boolean)out.append(value);
        else out.append(JSONObject.quote(value.toString()));
    }
    static String hash(String value) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder text = new StringBuilder();
            for (byte b : bytes) text.append(Character.forDigit((b >>> 4)&15,16)).append(Character.forDigit(b&15,16));
            return text.toString();
        } catch (NoSuchAlgorithmException error) { throw new AssertionError(error); }
    }
    static String string(JSONObject object, String key) {
        try { return object.getString(key); } catch (JSONException error) { throw new IllegalArgumentException("同步记录缺少 " + key); }
    }
    static JSONObject child(JSONObject object, String key) {
        try { return object.getJSONObject(key); } catch (JSONException error) { throw new IllegalArgumentException("同步记录缺少 " + key); }
    }
}
