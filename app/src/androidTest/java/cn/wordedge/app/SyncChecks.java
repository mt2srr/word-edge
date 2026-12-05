package cn.wordedge.app;

import android.content.Context;
import android.database.*;
import android.database.sqlite.*;
import org.json.*;
import java.io.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

final class SyncChecks {
    static final String A="11111111-1111-4111-8111-111111111111", B="22222222-2222-4222-8222-222222222222";
    static final long T=Instant.parse("2026-11-01T12:00:00Z").toEpochMilli();
    static SQLiteDatabase fresh(){
        SQLiteDatabase db=SQLiteDatabase.create(null);StorageChecks.createLegacy(db,1);WordHistory.upgradeSchema(db,1);
        for(String table:SyncStore.TABLES)db.delete(table,null,null);db.delete("study_days",null,null);return db;
    }
    static JSONObject change(String origin,long seq,String kind,String key,JSONObject data){return SyncJson.make("v",1,"id",origin+"/"+seq,"origin",origin,"seq",seq,"kind",kind,"entity",key,"data",data);}
    static JSONObject event(String origin,int seq,String word,String type,String result,long at,String pred,String task,boolean schedule){
        JSONObject e=SyncJson.make("id",origin+"-attempt-"+seq,"word_key",word,"source","BOOK","type",type,"result",result,
                "occurred_at",at,"day",Instant.ofEpochMilli(at).atZone(ZoneOffset.UTC).toLocalDate().toString(),"zone","UTC","hints",0,"plays",0,"independent",1,"formal",task==null?0:1,"task_id",task,"next_due",0,"next_phase",null,"response",result,"audio_history",null,"replay",null);
        JSONObject replay=result==null?null:SyncJson.make("model",Memory.MODEL,"rules",1,"retention",90,"rating",Memory.rating(LearningEvent.Result.valueOf(result)).name(),"schedule",schedule,"pred",pred,"enable",new JSONArray());
        return change(origin,seq,"EVENT",word,SyncJson.make("event",e,"replay",replay));
    }
    static JSONObject base(String origin,String baseline,int count){return change(origin,1,"BASE","retain",SyncJson.make("baseline",baseline,"table","word_history","row",SyncJson.make("word_key","retain","display_word","Retain","lookup_count",count,"last_lookup",T-100,"saved_at",10)));}
    static void equal(Object a,Object b){if(!a.equals(b))throw new AssertionError(a+" != "+b);}
    static long n(SQLiteDatabase db,String sql){return DatabaseUtils.longForQuery(db,sql,null);}
    static void merge(SQLiteDatabase db,List<JSONObject> records){db.beginTransaction();try{for(JSONObject r:records)SyncStore.insert(db,r);SyncMerger.rebuild(db,records);db.setTransactionSuccessful();}finally{db.endTransaction();}}
    interface Checked{void run()throws Exception;}
    static void reject(Checked action)throws Exception{try{action.run();}catch(IOException|IllegalArgumentException|SQLiteException expected){return;}throw new AssertionError("Invalid sync input accepted");}

    static String run(boolean benchmark)throws Exception {
        checkMigration();checkMerge();checkConflict();checkProtocol();android.util.Log.i("SyncChecks","Functional cases passed");
        StringBuilder report=new StringBuilder("Sync checks passed: migrations 1–6, 5+2+1=8, daily 10+8-3=15, task deduplication, ability replay, field conflicts, tombstones, corruption, framed I/O, retries.\n");
        if(!benchmark)return report.toString();
        String small=benchmark(10000);android.util.Log.i("SyncChecks",small);report.append(small).append('\n');
        String large=benchmark(100000);android.util.Log.i("SyncChecks",large);report.append(large);return report.toString();
    }
    static void checkMigration(){
        for(int version=1;version<=6;version++)try(SQLiteDatabase db=SQLiteDatabase.create(null)){
            StorageChecks.createLegacy(db,Math.min(version,3));
            if(version>=4){db.execSQL("ALTER TABLE learning_words ADD COLUMN source TEXT NOT NULL DEFAULT 'LEGACY'");LearningEvent.createSchema(db);}
            if(version>=5)Memory.install(db);if(version>=6)LearningEvent.addAudioSchema(db);
            WordHistory.upgradeSchema(db,version);
            equal(7L,n(db,"SELECT lookup_count FROM word_history WHERE word_key='retain'"));
            equal(1234L,n(db,"SELECT saved_at FROM word_history WHERE word_key='retain'"));
            equal(0L,n(db,"SELECT COUNT(*) FROM sync_changes"));
            SyncStore.putMeta(db,"origin",A);SyncStore.putMeta(db,"seq","0");
            db.beginTransaction();try{SyncStore.favorite(db,"retain",false);db.setTransactionSuccessful();}finally{db.endTransaction();}
            equal(1L,n(db,"SELECT COUNT(*) FROM sync_changes"));
        }
    }
    static void checkMerge()throws Exception {
        List<JSONObject> rows=new ArrayList<>();rows.add(base(A,A,5));
        rows.add(event(A,2,"retain","LOOKUP",null,T,"",null,false));rows.add(event(A,3,"retain","LOOKUP",null,T+1,"",null,false));rows.add(event(B,1,"retain","LOOKUP",null,T+2,"",null,false));
        for(int i=0;i<10;i++)rows.add(event(A,10+i,"word "+letter(i),"JOIN",null,T,"",null,false));
        for(int i=7;i<15;i++)rows.add(event(B,10+i,"word "+letter(i),"JOIN",null,T,"",null,false));
        JSONObject one=event(A,50,"retain","RECALL","RIGHT",T,"","common-task",true);
        JSONObject two=event(B,50,"retain","RECALL","WRONG",T+1,"","common-task",true);
        SyncJson.child(SyncJson.child(one,"data"),"replay").put("enable",new JSONArray().put(SyncJson.make("ability","LISTEN_SPELL","delay",86400000L))).put("retention",85);
        SyncJson.child(SyncJson.child(two,"data"),"replay").put("retention",95);
        rows.add(one);rows.add(two);
        rows.add(event(A,51,"retain","SPELL","RIGHT",T+3,SyncJson.child(SyncJson.child(one,"data"),"event").optString("id"),null,true));
        // A predecessor may have an earlier or later wall clock; topology takes priority.
        rows.add(event(B,51,"retain","RECALL","HARD",T-1000,SyncJson.child(SyncJson.child(two,"data"),"event").optString("id"),null,true));
        try(SQLiteDatabase first=fresh();SQLiteDatabase second=fresh()) {
            merge(first,rows);
            equal(8L,n(first,"SELECT lookup_count FROM word_history WHERE word_key='retain'"));
            equal(15L,n(first,"SELECT COUNT(*) FROM spelling_history WHERE word_key LIKE 'word %'"));
            equal(2L,n(first,"SELECT COUNT(*) FROM learning_events WHERE task_id='common-task'"));
            equal(1L,n(first,"SELECT COUNT(DISTINCT task_id) FROM learning_events WHERE task_id='common-task' AND formal=1"));
            equal(3L,n(first,"SELECT reviews FROM memory_states WHERE word_key='retain' AND ability='RECALL'"));
            equal(1L,n(first,"SELECT reviews FROM memory_states WHERE word_key='retain' AND ability='SPELL'"));
            equal(1L,n(first,"SELECT COUNT(*) FROM memory_states WHERE ability='LISTEN_SPELL'"));
            String expected=SyncMerger.stateDigest(first);
            for(int seed=0;seed<12;seed++) {
                Collections.shuffle(rows,new Random(seed));merge(second,rows);equal(expected,SyncMerger.stateDigest(second));
                List<JSONObject> repeated=SyncEngine.union(rows,rows);merge(first,repeated);equal(expected,SyncMerger.stateDigest(first));
            }
            JSONObject earlier=event(B,60,"word a","JOIN",null,T-86400000,"",null,false);rows.add(earlier);merge(first,rows);
            equal(1L,n(first,"SELECT kind FROM spelling_history WHERE word_key='word a' AND day='2026-10-31'"));
            equal(2L,n(first,"SELECT kind FROM spelling_history WHERE word_key='word a' AND day='2026-11-01'"));
            String before=SyncMerger.stateDigest(first);
            JSONObject collision=SyncJson.object(SyncJson.canonical(one));SyncJson.child(SyncJson.child(collision,"data"),"event").put("result","WRONG");
            List<JSONObject> invalid=new ArrayList<>(rows);invalid.add(collision);reject(()->merge(first,invalid));equal(before,SyncMerger.stateDigest(first));
        }
    }
    static void checkConflict()throws Exception {
        List<JSONObject> rows=new ArrayList<>(List.of(base(A,A,5),base(B,B,12)));
        equal(1,SyncMerger.conflicts(rows).size());
        rows.add(change(A,2,"PICK","retain",SyncJson.make("value",A,"parents",new JSONArray())));
        JSONObject s1=change(A,3,"SET",Preferences.STUDY_NEW_GOAL,SyncJson.make("value",20,"parents",new JSONArray()));
        JSONObject s2=change(B,3,"SET",Preferences.STUDY_NEW_GOAL,SyncJson.make("value",30,"parents",new JSONArray()));
        rows.add(s1);rows.add(s2);equal(1,SyncMerger.conflicts(rows).size());
        rows.add(change(A,4,"SET",Preferences.STUDY_NEW_GOAL,SyncJson.make("value",25,"parents",new JSONArray().put(s1.optString("id")).put(s2.optString("id")))));
        JSONObject saved=change(A,5,"FAV","retain",SyncJson.make("value",true,"at",100,"parents",new JSONArray()));
        JSONObject removed=change(B,5,"FAV","retain",SyncJson.make("value",false,"at",90,"parents",new JSONArray()));rows.add(saved);rows.add(removed);
        try(SQLiteDatabase db=fresh()) {
            merge(db,rows);equal(5L,n(db,"SELECT lookup_count FROM word_history"));equal(0L,n(db,"SELECT saved_at FROM word_history"));
            equal("25",DatabaseUtils.stringForQuery(db,"SELECT value FROM sync_settings WHERE key='study_new_goal'",null));
            rows.add(change(A,6,"FAV","retain",SyncJson.make("value",true,"at",200,"parents",new JSONArray().put(saved.optString("id")).put(removed.optString("id")))));
            merge(db,rows);equal(200L,n(db,"SELECT saved_at FROM word_history"));
        }
        rows.add(change(B,90,"SET",Preferences.DOUBAO_TEMPLATE,SyncJson.make("value","平板 {word}","parents",new JSONArray())));
        rows.add(change(A,90,"SET",Preferences.DOUBAO_TEMPLATE,SyncJson.make("value","手机 {word}","parents",new JSONArray())));
        equal(1,SyncMerger.conflicts(rows).size());
    }
    static void checkProtocol()throws Exception {
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();SyncProtocol sender=new SyncProtocol(new ByteArrayInputStream(new byte[0]),bytes);
        sender.write("ack",SyncJson.make("hello","中文𠮷"));sender.write("result",SyncJson.make("durable",true));
        InputStream fragmented=new FilterInputStream(new ByteArrayInputStream(bytes.toByteArray())){public int read(byte[] b,int off,int len)throws IOException{return super.read(b,off,Math.min(1,len));}};
        SyncProtocol receiver=new SyncProtocol(fragmented,new ByteArrayOutputStream());equal("中文𠮷",receiver.read("ack").optString("hello"));equal(true,receiver.read("result").optBoolean("durable"));
        reject(()->new SyncProtocol(new ByteArrayInputStream(new byte[]{127,127,127,127}),new ByteArrayOutputStream()).read("ack"));
        reject(()->new SyncProtocol(new ByteArrayInputStream(Arrays.copyOf(bytes.toByteArray(),7)),new ByteArrayOutputStream()).read("ack"));
        List<JSONObject> gap=List.of(event(A,1,"retain","LOOKUP",null,T,"",null,false),event(A,3,"retain","LOOKUP",null,T,"",null,false));
        JSONObject inv=SyncProtocol.inventory(gap);equal(false,SyncProtocol.contains(inv,A,2));
        List<JSONObject> full=new ArrayList<>(gap);full.add(event(A,2,"retain","LOOKUP",null,T,"",null,false));
        if(SyncProtocol.missing(full,inv,SyncProtocol.inventory(full)).stream().noneMatch(r->r.optLong("seq")==2))throw new AssertionError("Sequence gap skipped");
        SyncEngine.verifyScope(full,SyncProtocol.inventory(full));
        reject(()->SyncEngine.verifyScope(gap,SyncProtocol.inventory(full)));
        List<JSONObject> clash=new ArrayList<>(full);JSONObject changed=SyncJson.object(SyncJson.canonical(full.get(0)));
        SyncJson.child(SyncJson.child(changed,"data"),"event").put("occurred_at",T+9999);clash.set(0,changed);
        reject(()->SyncEngine.verifyScope(clash,SyncProtocol.inventory(full)));
        JSONObject incompatible=SyncJson.make("app","other");reject(()->SyncEngine.checkHandshake(incompatible,A));
        // Batch ACK over a duplex stream; replaying it after an interrupted completion remains idempotent.
        PipedInputStream inA=new PipedInputStream(1024*1024),inB=new PipedInputStream(1024*1024);
        PipedOutputStream outA=new PipedOutputStream(inB),outB=new PipedOutputStream(inA);
        SyncProtocol pA=new SyncProtocol(inA,outA),pB=new SyncProtocol(inB,outB);
        ExecutorService thread=Executors.newSingleThreadExecutor();Future<?> send=thread.submit(()->{try{pA.batches(full);}catch(IOException e){throw new RuntimeException(e);}});
        List<JSONObject> got=pB.receive(batch->{});send.get(10,TimeUnit.SECONDS);equal(3,got.size());thread.shutdownNow();
        inA.close();inB.close();outA.close();outB.close();
        try(SQLiteDatabase left=fresh();SQLiteDatabase right=fresh()) {
            merge(left,full);merge(right,gap);String committed=SyncMerger.stateDigest(left);
            reject(()->new SyncProtocol(new ByteArrayInputStream(new byte[0]),new ByteArrayOutputStream()).read("result"));
            merge(right,SyncEngine.union(full,gap));merge(left,SyncEngine.union(full,full));
            equal(committed,SyncMerger.stateDigest(left));equal(committed,SyncMerger.stateDigest(right));
        }
    }
    static String letter(int i){return Character.toString('a'+i);}
    static String benchmark(int size)throws Exception {
        long began=android.os.SystemClock.elapsedRealtime();List<JSONObject> rows=new SyncRecords();
        for(int i=1;i<=size;i++)rows.add(event(A,i,"retain","LOOKUP",null,T+i,"",null,false));
        android.util.Log.i("SyncChecks",size+" records prepared");
        try(SQLiteDatabase db=fresh()) {
            merge(db,rows);long merged=android.os.SystemClock.elapsedRealtime();
            android.util.Log.i("SyncChecks",size+" records merged");
            equal((long)size,n(db,"SELECT lookup_count FROM word_history"));
            JSONObject old=SyncProtocol.inventory(rows);for(int i=size+1;i<=size+100;i++)rows.add(event(A,i,"retain","LOOKUP",null,T+i,"",null,false));
            List<JSONObject> incremental=SyncProtocol.missing(rows,old,SyncProtocol.inventory(rows));
            if(incremental.size()>355)throw new AssertionError("Incremental sent full history");
            long incrementalBegan=android.os.SystemClock.elapsedRealtime();
            db.beginTransaction();try{List<JSONObject> added=new SyncRecords();for(JSONObject r:incremental)if(SyncStore.insert(db,r))added.add(r);if(!SyncMerger.applyLookups(db,added))throw new AssertionError("Lookup fast apply rejected");db.setTransactionSuccessful();}finally{db.endTransaction();}
            equal((long)size+100,n(db,"SELECT lookup_count FROM word_history"));
            long incrementalApplied=android.os.SystemClock.elapsedRealtime()-incrementalBegan;
            long count=0;for(JSONObject r:incremental)count+=SyncJson.canonical(r).getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
            long memory=Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory();
            return size+" events merge "+(merged-began)+" ms; +100 sends "+incremental.size()+" records / "+count+" bytes; incremental apply "+incrementalApplied+" ms; heap snapshot "+memory+" bytes; inventory and incremental "+(android.os.SystemClock.elapsedRealtime()-merged)+" ms";
        }
    }
}
