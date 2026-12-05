package cn.wordedge.app;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import org.json.*;
import java.time.*;
import java.util.*;

final class SyncMerger {
    record Conflict(String kind,String entity,List<JSONObject> choices) {}
    static List<JSONObject> heads(List<JSONObject> records) {
        Set<String> ancestors=new HashSet<>();
        for(JSONObject r:records) {
            JSONArray parents=SyncJson.child(r,"data").optJSONArray("parents");
            if(parents!=null)for(int i=0;i<parents.length();i++)ancestors.add(parents.optString(i));
        }
        List<JSONObject> result=new ArrayList<>();
        for(JSONObject r:records)if(!ancestors.contains(r.optString("id")))result.add(r);
        result.sort(Comparator.comparing(r->r.optString("id")));
        return result;
    }
    static Map<String,List<JSONObject>> groups(List<JSONObject> records,String kind) {
        Map<String,List<Integer>> indices=new TreeMap<>();
        for(int i=0;i<records.size();i++){JSONObject r=records.get(i);if(kind.equals(r.optString("kind")))indices.computeIfAbsent(r.optString("entity"),k->new ArrayList<>()).add(i);}
        Map<String,List<JSONObject>> result=new TreeMap<>();
        for(var entry:indices.entrySet()){List<Integer> selected=entry.getValue();result.put(entry.getKey(),new AbstractList<>(){public int size(){return selected.size();}public JSONObject get(int i){return records.get(selected.get(i));}});}
        return result;
    }
    static List<Conflict> conflicts(List<JSONObject> records) {
        List<Conflict> result=new ArrayList<>();
        for(String kind:List.of("SET","PICK")) {
            for(var entry:groups(records,kind).entrySet()) {
                List<JSONObject> heads=heads(entry.getValue());
                Set<String> values=new HashSet<>();
                for(JSONObject h:heads)values.add(SyncJson.canonical(SyncJson.child(h,"data").opt("value")));
                if(values.size()>1)result.add(new Conflict(kind,entry.getKey(),heads));
            }
        }
        Map<String,List<JSONObject>> picks=groups(records,"PICK");
        for(var entry:groups(records,"BASE").entrySet()) {
            Map<String,JSONObject> baselines=new TreeMap<>();
            for(JSONObject r:entry.getValue()) {
                JSONObject d=SyncJson.child(r,"data");
                if(d.optString("table").equals("word_history")||d.optString("table").equals("memory_states"))baselines.putIfAbsent(d.optString("baseline"),r);
            }
            if(baselines.size()>1&&!picks.containsKey(entry.getKey()))result.add(new Conflict("BASE",entry.getKey(),new ArrayList<>(baselines.values())));
        }
        return result;
    }
    static void validateDependencies(List<JSONObject> records) {
        Map<String,String> ids=new HashMap<>(); Map<String,String> events=new HashMap<>();
        Set<String> eventIds=new HashSet<>();
        for(JSONObject r:records) {
            SyncStore.validate(r);
            String identity=r.optString("kind")+"/"+r.optString("entity");
            String prior=ids.putIfAbsent(r.optString("id"),identity);
            if(prior!=null)throw new IllegalArgumentException("同步身份重复");
            if(r.optString("kind").equals("EVENT")) {
                JSONObject e=SyncJson.child(SyncJson.child(r,"data"),"event");String id=e.optString("id");
                String value=SyncJson.hash(SyncJson.canonical(SyncJson.child(r,"data")));
                String previous=events.putIfAbsent(id,value);
                if(previous!=null&&!previous.equals(value))throw new IllegalArgumentException("同一实际作答内容不同");
                eventIds.add(id);
            }
        }
        for(JSONObject r:records) {
            JSONObject d=SyncJson.child(r,"data");JSONArray parents=d.optJSONArray("parents");
            if(parents!=null)for(int i=0;i<parents.length();i++) {
                String parent=ids.get(parents.optString(i));
                if(parent==null||!parent.equals(r.optString("kind")+"/"+r.optString("entity")))throw new IllegalArgumentException("变更缺少前置版本");
            }
            if(r.optString("kind").equals("EVENT")) {
                JSONObject replay=d.optJSONObject("replay");
                String pred=replay==null?"":replay.optString("pred");
                if(!pred.isEmpty()&&!pred.startsWith("baseline/")&&!eventIds.contains(pred))throw new IllegalArgumentException("作答缺少前驱");
            }
        }
        // Kahn ordering also rejects cyclic field histories.
        Map<String,Integer> indegree=new HashMap<>(); Map<String,List<String>> children=new HashMap<>();
        for(JSONObject r:records) {
            String id=r.optString("id");JSONArray parents=SyncJson.child(r,"data").optJSONArray("parents");
            indegree.put(id,parents==null?0:parents.length());
            if(parents!=null)for(int i=0;i<parents.length();i++)children.computeIfAbsent(parents.optString(i),k->new ArrayList<>()).add(id);
        }
        ArrayDeque<String> ready=new ArrayDeque<>();indegree.forEach((k,v)->{if(v==0)ready.add(k);});int n=0;
        while(!ready.isEmpty()){String id=ready.remove();n++;for(String child:children.getOrDefault(id,List.of()))if(indegree.compute(child,(k,v)->v-1)==0)ready.add(child);}
        if(n!=indegree.size())throw new IllegalArgumentException("变更出现循环依赖");
    }
    static void rebuild(SQLiteDatabase db,List<JSONObject> records) {
        validateDependencies(records);
        if(!conflicts(records).isEmpty())throw new IllegalArgumentException("请先处理历史或设置差异");
        for(String table:SyncStore.TABLES)db.delete(table,null,null);
        db.delete("study_days",null,null); db.delete("sync_settings",null,null);
        db.delete("sync_meta","key LIKE 'rev/%'",null);
        Map<String,List<JSONObject>> base=groups(records,"BASE"), picks=groups(records,"PICK");
        Map<String,Map<String,String>> columns=new HashMap<>();
        for(String table:SyncStore.TABLES) {
            Map<String,String> names=new HashMap<>();
            try(Cursor c=db.rawQuery("PRAGMA table_info("+table+")",null)){while(c.moveToNext())names.put(c.getString(1),c.getString(2));}
            columns.put(table,names);
        }
        for(var entry:base.entrySet()) {
            String key=entry.getKey();TreeSet<String> baselines=new TreeSet<>();
            for(JSONObject r:entry.getValue())baselines.add(SyncJson.child(r,"data").optString("baseline"));
            String chosen=picks.containsKey(key)?SyncJson.child(heads(picks.get(key)).get(0),"data").optString("value"):baselines.first();
            if(!baselines.contains(chosen))throw new IllegalArgumentException("历史选择缺少原始检查点");
            // Keep the chosen cumulative totals and model checkpoints. Preserve distinct old attempts and days.
            for(JSONObject r:entry.getValue()) {
                JSONObject d=SyncJson.child(r,"data"),row=SyncJson.child(d,"row");String table=d.optString("table");
                boolean selected=chosen.equals(d.optString("baseline"));
                if(table.equals("learning_events")) {
                    String original=row.optString("id");
                    JSONObject copy=SyncJson.object(SyncJson.canonical(row));
                    try {copy.put("id","legacy/"+SyncJson.hash(SyncJson.canonical(row)));copy.put("task_id",row.optInt("formal")==1?original:JSONObject.NULL);}catch(JSONException e){throw new IllegalArgumentException(e);}
                    put(db,table,copy,columns.get(table));
                } else if(table.equals("spelling_history")) {
                    put(db,table,row,columns.get(table));
                    WordHistory.recordDay(db,row.optString("day"),key);
                } else if(selected) {
                    put(db,table,row,columns.get(table));
                    if(table.equals("memory_states"))SyncStore.putMeta(db,"rev/"+key+"/"+row.optString("ability"),"baseline/"+chosen+"/"+key+"/"+row.optString("ability"));
                }
            }
            // A capability unique to the other checkpoint must remain available as historical data.
            for(JSONObject r:entry.getValue()) {
                JSONObject d=SyncJson.child(r,"data");
                if(d.optString("table").equals("memory_states"))put(db,"memory_states",SyncJson.child(d,"row"),columns.get("memory_states"));
                if(d.optString("table").equals("learning_words")) {
                    JSONObject row=SyncJson.child(d,"row");
                    put(db,"learning_words",row,columns.get("learning_words"));
                    db.execSQL("UPDATE learning_words SET first_day=MIN(first_day,?) WHERE word_key=?",new Object[]{row.optLong("first_day"),key});
                }
            }
        }
        for(var entry:groups(records,"SET").entrySet()) {
            JSONObject value=SyncJson.child(heads(entry.getValue()).get(0),"data");
            db.execSQL("INSERT INTO sync_settings VALUES(?,?)",new Object[]{entry.getKey(),SyncJson.canonical(value.opt("value"))});
        }
        List<JSONObject> ordered=orderEvents(records);
        Set<String> applied=new HashSet<>();Map<String,Set<String>> successes=new HashMap<>();
        try(Cursor c=db.rawQuery("SELECT word_key,type,day FROM learning_events WHERE independent=1 AND result='RIGHT'",null)) {
            while(c.moveToNext())successes.computeIfAbsent(c.getString(0)+"/"+c.getString(1),k->new HashSet<>()).add(c.getString(2));
        }
        for(JSONObject r:ordered) {
            JSONObject data=SyncJson.child(r,"data"),event=SyncJson.child(data,"event");String id=event.optString("id");
            if(!applied.add(id))continue;
            String key=event.optString("word_key");WordQuery word=WordQuery.from(key);
            put(db,"learning_events",event,columns.get("learning_events"));
            db.execSQL("INSERT OR IGNORE INTO word_history(word_key,display_word) VALUES(?,?)",new Object[]{key,key});
            LearningEvent.Type type=LearningEvent.Type.valueOf(event.optString("type"));
            long millis=event.optLong("occurred_at");LocalDate day=LocalDate.parse(event.optString("day"));
            if(type==LearningEvent.Type.LOOKUP) {
                db.execSQL("UPDATE word_history SET lookup_count=lookup_count+1,last_lookup=MAX(last_lookup,?) WHERE word_key=?",new Object[]{millis,key});
                continue;
            }
            LearningEvent.Time time=new LearningEvent.Time(millis,day,event.optString("zone"));
            WordHistory.recordLearning(db,word,LearningEvent.Source.valueOf(event.optString("source")),time);
            db.execSQL("UPDATE learning_words SET first_day=MIN(first_day,?) WHERE word_key=?",new Object[]{day.toEpochDay(),key});
            if(event.isNull("result"))continue;
            JSONObject replay=SyncJson.child(data,"replay");
            LearningEvent.Result result=LearningEvent.Result.valueOf(event.optString("result"));
            Set<String> days=successes.computeIfAbsent(key+"/"+type.name(),k->new HashSet<>());
            if(event.optInt("independent")==1&&result==LearningEvent.Result.RIGHT)days.add(day.toString());
            long nextDue=0;Memory.Phase phase=null;
            if(replay.optBoolean("schedule")) {
                Memory.Model model=Memory.grade(db,key,type,result,time,replay.optInt("retention"),days.size());
                nextDue=model.card().getDue().toEpochMilli();phase=model.phase();
                JSONArray enabled=replay.optJSONArray("enable");
                if(enabled!=null)for(int i=0;i<enabled.length();i++) {
                    JSONObject ability=enabled.optJSONObject(i);
                    if(ability==null)throw new IllegalArgumentException("能力启用记录错误");
                    LearningEvent.Type a=LearningEvent.Type.valueOf(ability.optString("ability"));
                    Memory.ensure(db,key,a,millis+ability.optLong("delay"));
                }
                SyncStore.putMeta(db,"rev/"+key+"/"+type.name(),id);
            } else if(result!=LearningEvent.Result.RIGHT) {
                nextDue=millis+Memory.TEN_MINUTES;phase=Memory.Phase.RELEARNING;Memory.supplement(db,key,type,nextDue);
            }
            db.execSQL("UPDATE learning_events SET next_due=?,next_phase=? WHERE id=?",new Object[]{nextDue,phase==null?null:phase.name(),id});
        }
        for(var entry:groups(records,"FAV").entrySet()) {
            List<JSONObject> heads=heads(entry.getValue());boolean saved=true;long at=0;
            for(JSONObject h:heads){JSONObject d=SyncJson.child(h,"data");saved &= d.optBoolean("value");at=Math.max(at,d.optLong("at"));}
            db.execSQL("INSERT OR IGNORE INTO word_history(word_key,display_word) VALUES(?,?)",new Object[]{entry.getKey(),entry.getKey()});
            db.execSQL("UPDATE word_history SET saved_at=? WHERE word_key=?",new Object[]{saved?Math.max(1,at):0,entry.getKey()});
        }
        db.execSQL("""
                UPDATE spelling_history SET kind=CASE
                  WHEN day=date((SELECT first_day FROM learning_words w WHERE w.word_key=spelling_history.word_key)*86400,'unixepoch') THEN 1
                  ELSE 2 END
                WHERE kind<>0 AND EXISTS(SELECT 1 FROM learning_words w WHERE w.word_key=spelling_history.word_key)
                """);
    }
    static boolean lookupOnly(List<JSONObject> changes) {
        for(JSONObject r:changes) {
            if(!r.optString("kind").equals("EVENT"))return false;
            JSONObject e=SyncJson.child(SyncJson.child(r,"data"),"event");
            if(!e.optString("type").equals("LOOKUP")||!e.isNull("result"))return false;
        }
        return true;
    }
    static boolean applyLookups(SQLiteDatabase db,List<JSONObject> added) {
        if(!lookupOnly(added))return false;
        Map<String,String> columns=new HashMap<>();
        try(Cursor c=db.rawQuery("PRAGMA table_info(learning_events)",null)){while(c.moveToNext())columns.put(c.getString(1),c.getString(2));}
        for(JSONObject r:added) {
            JSONObject e=SyncJson.child(SyncJson.child(r,"data"),"event");String key=e.optString("word_key");
            boolean exists=DatabaseUtils.longForQuery(db,"SELECT COUNT(*) FROM learning_events WHERE id=?",new String[]{e.optString("id")})>0;
            put(db,"learning_events",e,columns);
            if(exists)continue;
            db.execSQL("INSERT OR IGNORE INTO word_history(word_key,display_word) VALUES(?,?)",new Object[]{key,key});
            db.execSQL("UPDATE word_history SET lookup_count=lookup_count+1,last_lookup=MAX(last_lookup,?) WHERE word_key=?",new Object[]{e.optLong("occurred_at"),key});
        }
        return true;
    }
    private static void put(SQLiteDatabase db,String table,JSONObject row,Map<String,String> columns) {
        ContentValues values=new ContentValues();
        Iterator<String> keys=row.keys();
        while(keys.hasNext()) {
            String key=keys.next();if(!columns.containsKey(key))throw new IllegalArgumentException("不支持的数据字段");
            Object v=row.opt(key);
            if(v==null||v==JSONObject.NULL)values.putNull(key);
            else if(v instanceof Number n) {
                if(columns.get(key).equals("REAL"))values.put(key,n.doubleValue());else values.put(key,n.longValue());
            } else if(v instanceof String)values.put(key,(String)v);else throw new IllegalArgumentException("数据字段类型错误");
        }
        db.insertWithOnConflict(table,null,values,SQLiteDatabase.CONFLICT_IGNORE);
    }
    static List<JSONObject> orderEvents(List<JSONObject> records) {
        record Index(int index,long time,String pred){}
        Map<String,Index> events=new HashMap<>();
        for(int i=0;i<records.size();i++) {
            JSONObject r=records.get(i);
            if(r.optString("kind").equals("EVENT")) {
                JSONObject d=SyncJson.child(r,"data"),e=SyncJson.child(d,"event"),replay=d.optJSONObject("replay");
                events.put(e.optString("id"),new Index(i,e.optLong("occurred_at"),replay==null?"":replay.optString("pred")));
            }
        }
        Comparator<String> cmp=Comparator.<String>comparingLong(id->events.get(id).time()).thenComparing(id->id);
        PriorityQueue<String> ready=new PriorityQueue<>(cmp);Map<String,List<String>> children=new HashMap<>();Set<String> waiting=new HashSet<>();
        for(var entry:events.entrySet()) {
            String pred=entry.getValue().pred();
            if(events.containsKey(pred)){waiting.add(entry.getKey());children.computeIfAbsent(pred,k->new ArrayList<>()).add(entry.getKey());}else ready.add(entry.getKey());
        }
        List<Integer> ordered=new ArrayList<>();
        while(!ready.isEmpty()){String id=ready.remove();ordered.add(events.get(id).index());for(String child:children.getOrDefault(id,List.of())){waiting.remove(child);ready.add(child);}}
        if(ordered.size()!=events.size())throw new IllegalArgumentException("作答出现循环依赖");
        return new AbstractList<>() {public int size(){return ordered.size();}public JSONObject get(int index){return records.get(ordered.get(index));}};
    }
    static String eventDigest(SQLiteDatabase db) {
        StringBuilder values=new StringBuilder();try(Cursor c=db.rawQuery("SELECT id,hash FROM sync_changes ORDER BY id",null)){while(c.moveToNext())values.append(c.getString(0)).append(':').append(c.getString(1)).append('\n');}
        return SyncJson.hash(values.toString());
    }
    static String stateDigest(SQLiteDatabase db) {
        StringBuilder values=new StringBuilder();
        for(String table:List.of("word_history","learning_words","spelling_history","memory_states","sync_settings")) {
            List<String> rows=new ArrayList<>();try(Cursor c=db.query(table,null,null,null,null,null,null)){while(c.moveToNext()){
                JSONObject row=SyncStore.row(c);row.remove("display_word"); // Presentation casing is local; normalized keys carry identity.
                rows.add(SyncJson.canonical(row));
            }}
            Collections.sort(rows);values.append(table).append('\n');for(String row:rows)values.append(row).append('\n');
        }
        return SyncJson.hash(values.toString());
    }
}
