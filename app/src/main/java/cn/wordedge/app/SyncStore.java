package cn.wordedge.app;

import android.content.*;
import android.database.*;
import android.database.sqlite.*;
import org.json.*;
import java.util.*;

final class SyncStore {
    static volatile boolean frozen;
    static final Set<String> SHARED = Set.of(Preferences.STUDY_BOOK, Preferences.STUDY_NEW_GOAL,
            Preferences.STUDY_REVIEW_GOAL, Preferences.STUDY_MIX, Preferences.STUDY_RETENTION,
            Preferences.DOUBAO_TEMPLATE, Preferences.OPEN_DOUBAO);
    static final Set<String> TABLES = Set.of("word_history", "learning_words", "spelling_history", "learning_events", "memory_states");

    static void create(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE sync_meta(key TEXT PRIMARY KEY,value TEXT NOT NULL)");
        db.execSQL("CREATE TABLE sync_changes(id TEXT PRIMARY KEY,origin TEXT NOT NULL,seq INTEGER NOT NULL,kind TEXT NOT NULL,entity TEXT NOT NULL,body TEXT NOT NULL,hash TEXT NOT NULL,UNIQUE(origin,seq))");
        db.execSQL("CREATE INDEX sync_entity ON sync_changes(kind,entity)");
        db.execSQL("CREATE TABLE sync_settings(key TEXT PRIMARY KEY,value TEXT NOT NULL)");
        db.execSQL("CREATE TABLE sync_stage(session TEXT NOT NULL,id TEXT NOT NULL,body TEXT NOT NULL,PRIMARY KEY(session,id))");
        db.execSQL("CREATE TABLE sync_peers(origin TEXT PRIMARY KEY,name TEXT NOT NULL,address TEXT NOT NULL,success_at INTEGER NOT NULL DEFAULT 0,pending INTEGER NOT NULL DEFAULT 0,event_digest TEXT,state_digest TEXT)");
        db.execSQL("ALTER TABLE learning_events ADD COLUMN task_id TEXT");
        db.execSQL("ALTER TABLE learning_events ADD COLUMN replay TEXT");
        db.execSQL("CREATE INDEX learning_task_day ON learning_events(task_id,day) WHERE formal=1");
    }

    static void initialize(SQLiteDatabase db, Context context) {
        if (!meta(db,"origin").isEmpty()) {
            ensureInstallation(db,context);
            return;
        }
        db.beginTransaction();
        try {
            putMeta(db,"origin", UUID.randomUUID().toString()); putMeta(db,"seq","0");
            String baseline = UUID.randomUUID().toString(); putMeta(db,"baseline",baseline);
            for (String table : new TreeSet<>(TABLES)) {
                try (Cursor c = db.query(table,null,null,null,null,null,null)) {
                    while(c.moveToNext()) {
                        JSONObject row = row(c);
                        String key = row.optString("word_key");
                        append(db,"BASE",key,SyncJson.make("baseline",baseline,"table",table,"row",row));
                        if(table.equals("memory_states"))putMeta(db,"rev/"+key+"/"+row.optString("ability"),"baseline/"+baseline+"/"+key+"/"+row.optString("ability"));
                    }
                }
            }
            for (Map.Entry<String,?> entry : context.getSharedPreferences("word_edge",Context.MODE_PRIVATE).getAll().entrySet()) {
                if (SHARED.contains(entry.getKey())) setting(db,entry.getKey(),entry.getValue());
            }
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
        ensureInstallation(db,context);
    }

    private static String checkedInstallation;
    private static void ensureInstallation(SQLiteDatabase db,Context context) {
        String origin=meta(db,"origin");if(origin.equals(checkedInstallation))return;
        java.io.File marker=new java.io.File(context.getNoBackupFilesDir(),"sync-installation");
        try {
            String installed=marker.isFile()?new String(java.nio.file.Files.readAllBytes(marker.toPath()),java.nio.charset.StandardCharsets.UTF_8).trim():"";
            if(!installed.equals(origin)) {
                // A restored database keeps all immutable origins, while this installation starts a fresh sequence.
                String next=java.util.UUID.randomUUID().toString();
                db.beginTransaction();try{putMeta(db,"origin",next);putMeta(db,"seq","0");db.setTransactionSuccessful();}finally{db.endTransaction();}
                origin=next;
                try(java.io.FileOutputStream out=new java.io.FileOutputStream(marker)){out.write(origin.getBytes(java.nio.charset.StandardCharsets.UTF_8));out.getFD().sync();}
            }
            checkedInstallation=origin;
        } catch(java.io.IOException error){throw new SQLiteException("无法保存本机同步身份",error);}
    }

    static String meta(SQLiteDatabase db,String key) {
        try(Cursor c=db.rawQuery("SELECT value FROM sync_meta WHERE key=?",new String[]{key})) { return c.moveToFirst()?c.getString(0):""; }
    }
    static void putMeta(SQLiteDatabase db,String key,String value) {
        db.execSQL("INSERT OR REPLACE INTO sync_meta VALUES(?,?)",new Object[]{key,value});
    }
    static JSONObject row(Cursor c) {
        JSONObject result=new JSONObject();
        for(int i=0;i<c.getColumnCount();i++) {
            Object value=switch(c.getType(i)) {
                case Cursor.FIELD_TYPE_NULL -> JSONObject.NULL;
                case Cursor.FIELD_TYPE_INTEGER -> c.getLong(i);
                case Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i);
                case Cursor.FIELD_TYPE_STRING -> c.getString(i);
                case Cursor.FIELD_TYPE_BLOB -> throw new IllegalArgumentException("同步不支持二进制字段");
                default -> throw new IllegalArgumentException("未知数据库字段类型");
            };
            try {result.put(c.getColumnName(i),value);} catch(JSONException error){throw new IllegalArgumentException(error);}
        }
        return result;
    }

    static JSONObject reserve(SQLiteDatabase db,String kind,String entity,JSONObject data) {
        String origin=meta(db,"origin");
        if(origin.isEmpty()) return null; // In-memory pre-migration fixtures have no installation identity.
        if (!db.inTransaction()) throw new SQLiteException("同步记录需要事务");
        long seq=Long.parseLong(meta(db,"seq"))+1;
        putMeta(db,"seq",Long.toString(seq));
        return SyncJson.make("v",1,"id",origin+"/"+seq,"origin",origin,"seq",seq,
                "kind",kind,"entity",entity,"data",data);
    }
    static JSONObject append(SQLiteDatabase db,String kind,String entity,JSONObject data) {
        JSONObject record=reserve(db,kind,entity,data);
        if(record!=null) insert(db,record);
        return record;
    }
    static boolean insert(SQLiteDatabase db,JSONObject record) {
        validate(record);
        String id=record.optString("id"), origin=record.optString("origin"); long seq=record.optLong("seq");
        String body=SyncJson.canonical(record), hash=SyncJson.hash(body);
        try(Cursor c=db.rawQuery("SELECT id,hash FROM sync_changes WHERE id=? OR (origin=? AND seq=?)",new String[]{id,origin,Long.toString(seq)})) {
            if(c.moveToFirst()) {
                if(!id.equals(c.getString(0))||!hash.equals(c.getString(1)))throw new IllegalArgumentException("同一记录身份的内容不同，已停止合并");
                return false;
            }
        }
        db.execSQL("INSERT INTO sync_changes VALUES(?,?,?,?,?,?,?)",new Object[]{id,origin,seq,record.optString("kind"),record.optString("entity"),body,hash});
        return true;
    }
    static void validate(JSONObject record) {
        String origin=SyncJson.string(record,"origin"), id=SyncJson.string(record,"id"); long seq=record.optLong("seq",-1);
        if(record.optInt("v")!=1||!origin.matches("[0-9a-f-]{36}")||seq<=0||!id.equals(origin+"/"+seq)
                || SyncJson.canonical(record).getBytes(java.nio.charset.StandardCharsets.UTF_8).length>SyncProtocol.MAX_RECORD)
            throw new IllegalArgumentException("不支持的同步记录身份或大小");
        String kind=SyncJson.string(record,"kind"),entity=SyncJson.string(record,"entity");
        JSONObject data=SyncJson.child(record,"data");
        if(!Set.of("BASE","EVENT","SET","FAV","PICK").contains(kind))throw new IllegalArgumentException("未知记录类型");
        if(kind.equals("SET")) {
            if(!SHARED.contains(entity))throw new IllegalArgumentException("非共享设置");
            validateSetting(entity,data.opt("value"));
        } else if(WordQuery.from(entity)==null||!WordQuery.from(entity).key.equals(entity))throw new IllegalArgumentException("词条规范不兼容");
        if(kind.equals("EVENT")) {
            JSONObject event=SyncJson.child(data,"event");
            if(!entity.equals(event.optString("word_key"))||event.optString("id").isEmpty())throw new IllegalArgumentException("作答身份错误");
            LearningEvent.Type.valueOf(event.optString("type")); LearningEvent.Source.valueOf(event.optString("source"));
            java.time.LocalDate.parse(event.optString("day")); java.time.ZoneId.of(event.optString("zone"));
            if(event.optLong("occurred_at")<=0)throw new IllegalArgumentException("无效作答时间");
            if(!event.isNull("result")) {
                LearningEvent.Result.valueOf(event.optString("result"));
                JSONObject replay=SyncJson.child(data,"replay");
                if(!Memory.MODEL.equals(replay.optString("model"))||replay.optInt("rules")!=1||replay.optInt("retention")<70||replay.optInt("retention")>99)
                    throw new IllegalArgumentException("调度模型不兼容，请升级点词");
            }
        }
        if(kind.equals("BASE")) {
            if(!TABLES.contains(data.optString("table"))||!entity.equals(SyncJson.child(data,"row").optString("word_key"))
                    ||!data.optString("baseline").matches("[0-9a-f-]{36}"))throw new IllegalArgumentException("历史检查点错误");
        }
        if(kind.equals("SET")||kind.equals("FAV")||kind.equals("PICK")) {
            JSONArray parents=data.optJSONArray("parents");
            if(parents==null||parents.length()>1000)throw new IllegalArgumentException("变更前置版本错误");
            for(int i=0;i<parents.length();i++) if(parents.optString(i).equals(id))throw new IllegalArgumentException("循环依赖");
        }
    }
    static void validateSetting(String key,Object value) {
        if(key.equals(Preferences.DOUBAO_TEMPLATE)) {
            if(!(value instanceof String)||((String)value).length()>12000)throw new IllegalArgumentException("提示词格式错误");
        } else if(key.equals(Preferences.STUDY_BOOK)) {
            if(!Set.of("cet4","cet6","kaoyan").contains(value))throw new IllegalArgumentException("未知词书");
        } else if(key.equals(Preferences.OPEN_DOUBAO)) {
            if(!(value instanceof Boolean))throw new IllegalArgumentException("设置类型错误");
        } else {
            if(!(value instanceof Number))throw new IllegalArgumentException("设置类型错误");
            Number number=(Number)value;
            long n=number.longValue();
            int min=key.equals(Preferences.STUDY_RETENTION)?70:0;
            int max=key.equals(Preferences.STUDY_RETENTION)?99:key.equals(Preferences.STUDY_MIX)?3:Integer.MAX_VALUE;
            if(number.doubleValue()!=n||n<min||n>max||key.equals(Preferences.STUDY_MIX)&&n==1)
                throw new IllegalArgumentException("设置数值超出范围");
        }
    }
    static List<JSONObject> all(SQLiteDatabase db) {
        SyncRecords result=new SyncRecords();
        try(Cursor c=db.rawQuery("SELECT body FROM sync_changes ORDER BY origin,seq",null)) {while(c.moveToNext()) result.addBody(c.getString(0));}
        return result;
    }
    static JSONArray heads(SQLiteDatabase db,String kind,String entity) {
        List<JSONObject> records=new ArrayList<>();
        try(Cursor c=db.rawQuery("SELECT body FROM sync_changes WHERE kind=? AND entity=?",new String[]{kind,entity})) {while(c.moveToNext())records.add(SyncJson.object(c.getString(0)));}
        JSONArray result=new JSONArray();
        for(JSONObject record:SyncMerger.heads(records))result.put(record.optString("id"));
        return result;
    }
    static void setting(SQLiteDatabase db,String key,Object value) {
        validateSetting(key,value);
        append(db,"SET",key,SyncJson.make("value",value,"parents",heads(db,"SET",key)));
        db.execSQL("INSERT OR REPLACE INTO sync_settings VALUES(?,?)",new Object[]{key,SyncJson.canonical(value)});
    }
    static void favorite(SQLiteDatabase db,String key,boolean saved) {
        append(db,"FAV",key,SyncJson.make("value",saved,"at",System.currentTimeMillis(),"parents",heads(db,"FAV",key)));
    }
    static void event(SQLiteDatabase db,String id,JSONObject replay) {
        try(Cursor c=db.rawQuery("SELECT * FROM learning_events WHERE id=?",new String[]{id})) {
            if(c.moveToFirst()) {
                JSONObject row=row(c);
                append(db,"EVENT",row.optString("word_key"),SyncJson.make("event",row,"replay",replay));
            }
        }
    }
    static void requireWritable() {if(frozen) throw new SQLiteException("正在同步，输入已保留，请同步结束后重试");}
}
