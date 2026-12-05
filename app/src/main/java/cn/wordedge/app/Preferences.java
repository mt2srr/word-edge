package cn.wordedge.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.util.*;
import java.util.function.Consumer;
import org.json.*;

final class Preferences {
    static final String SHOW_EDGE = "show_edge";
    static final String EDGE_LEFT = "edge_left";
    static final String EDGE_HEIGHT = "edge_height";
    static final String OPEN_DOUBAO = "open_doubao";
    static final String DOUBAO_TEMPLATE = "doubao_template";
    static final String STUDY_BOOK = "study_book";
    static final String STUDY_NEW_GOAL = "study_new_goal";
    static final String STUDY_REVIEW_GOAL = "study_review_goal";
    static final String STUDY_MIX = "study_mix";
    static final String STUDY_RETENTION = "study_retention";
    static final String SPEECH_ENGINE = "speech_engine";
    static final String SPEECH_VOICE = "speech_voice";
    static final String SPEECH_SPEED = "speech_speed";
    static final String SPEECH_AVAILABLE = "speech_available";
    static final String SPEECH_NEEDS_NETWORK = "speech_needs_network";

    private Preferences() {}

    private static volatile Map<String,Object> common;

    static void refresh(SQLiteDatabase database) {
        Map<String,Object> values=new HashMap<>();
        try(Cursor c=database.rawQuery("SELECT key,value FROM sync_settings",null)) {
            while(c.moveToNext()) {
                try { values.put(c.getString(0),new JSONTokener(c.getString(1)).nextValue()); }
                catch(JSONException error){throw new IllegalArgumentException(error);}
            }
        }
        common=Collections.unmodifiableMap(values);
    }

    static void setShared(Context context,String key,Object value,Consumer<Boolean> callback) {
        WordHistory.execute(context,db->{
            SyncStore.requireWritable();db.beginTransaction();
            try {SyncStore.setting(db,key,value);db.setTransactionSuccessful();return true;}
            finally {db.endTransaction();}
        },ok->{if(callback!=null)callback.accept(Boolean.TRUE.equals(ok));});
    }

    static SharedPreferences get(Context context) {
        SharedPreferences local=context.getSharedPreferences("word_edge", Context.MODE_PRIVATE);
        return new SharedPreferences() {
            private Object value(String key,Object fallback) {
                Map<String,Object> values=common;
                if(SyncStore.SHARED.contains(key)&&values!=null)return values.getOrDefault(key,fallback);
                Object stored=local.getAll().get(key);return stored==null?fallback:stored;
            }
            public Map<String,?> getAll(){Map<String,Object> result=new HashMap<>(local.getAll());if(common!=null){for(String k:SyncStore.SHARED)result.remove(k);result.putAll(common);}return result;}
            public String getString(String key,String fallback){return (String)value(key,fallback);}
            @SuppressWarnings("unchecked") public Set<String> getStringSet(String key,Set<String> fallback){return (Set<String>)value(key,fallback);}
            public int getInt(String key,int fallback){return ((Number)value(key,fallback)).intValue();}
            public long getLong(String key,long fallback){return ((Number)value(key,fallback)).longValue();}
            public float getFloat(String key,float fallback){return ((Number)value(key,fallback)).floatValue();}
            public boolean getBoolean(String key,boolean fallback){return (Boolean)value(key,fallback);}
            public boolean contains(String key){return getAll().containsKey(key);}
            public Editor edit(){return local.edit();}
            public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener){local.registerOnSharedPreferenceChangeListener(listener);}
            public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener){local.unregisterOnSharedPreferenceChangeListener(listener);}
        };
    }
}
