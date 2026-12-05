package cn.wordedge.app;

import android.annotation.SuppressLint;
import android.bluetooth.*;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.Build;
import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

final class SyncEngine {
    interface View {void changed();}
    record Question(String title,String text,List<String> choices,boolean editable) {}
    private static SyncEngine instance;
    static synchronized SyncEngine get(Context context){if(instance==null)instance=new SyncEngine(context.getApplicationContext());return instance;}
    final Context context;
    volatile String status="请先在系统设置中配对两台设备，再让一端等待连接。";
    volatile boolean running;
    volatile Question question;
    volatile View view;
    volatile long sent,received;
    private volatile CompletableFuture<String> response;
    private volatile BluetoothSyncTransport transport;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private volatile boolean canceled;
    private SyncEngine(Context context){this.context=context;}
    void update(String text){status=text;notifyView();}
    void notifyView(){context.getMainExecutor().execute(()->{View v=view;if(v!=null)v.changed();});}
    void answer(String value){CompletableFuture<String> waiting=response;if(waiting!=null)waiting.complete(value);}
    private String ask(Question next) throws Exception {
        CompletableFuture<String> waiting=new CompletableFuture<>();response=waiting;question=next;notifyView();
        try{return waiting.get(5,TimeUnit.MINUTES);}finally{question=null;response=null;notifyView();}
    }
    private void confirm(String title,String text)throws Exception {
        if(!"继续".equals(ask(new Question(title,text,List.of("继续","取消"),false))))throw new IOException("已取消同步");
    }
    synchronized void start(BluetoothDevice device) {
        if(running)return;
        running=true;canceled=false;sent=received=0;
        transport=new BluetoothSyncTransport(context);update(device==null?"等待连接，最长两分钟…":"正在连接已配对设备…");
        worker.execute(()->run(device));
    }
    void cancel(){canceled=true;BluetoothSyncTransport active=transport;if(active!=null)active.close();CompletableFuture<String> waiting=response;if(waiting!=null)waiting.complete("取消");update("正在取消…");}
    private void active()throws IOException{if(canceled)throw new IOException("已取消同步");}
    @SuppressLint("MissingPermission")
    private void run(BluetoothDevice device) {
        String session=UUID.randomUUID().toString(),peer="";boolean committed=false,complete=false;
        SyncProtocol protocol=null;
        try {
            BluetoothSocket socket=device==null?transport.accept():transport.connect(device);
            transport.sessionDeadline();active();
            boolean leader=device!=null;
            protocol=new SyncProtocol(socket.getInputStream(),socket.getOutputStream());
            String origin=WordHistory.blocking(context,db->SyncStore.meta(db,"origin"));
            JSONObject hello=SyncJson.make("app","cn.wordedge.app","protocol",SyncProtocol.VERSION,"event",1,"normalization",1,
                    "model",Memory.MODEL,"rules",1,"origin",origin,"name",Build.MANUFACTURER+" "+Build.MODEL,"version","0.8.0","time",System.currentTimeMillis());
            protocol.write("handshake",hello);JSONObject remote=protocol.read("handshake");
            checkHandshake(remote,origin);
            peer=remote.optString("origin");String peerId=peer,name=remote.optString("name"),address=socket.getRemoteDevice().getAddress();
            long confirmedAt=WordHistory.blocking(context,db->{try(Cursor c=db.rawQuery("SELECT success_at FROM sync_peers WHERE origin=? AND address=?",new String[]{peerId,address})){return c.moveToFirst()?c.getLong(0):-1L;}});
            boolean trusted=confirmedAt>=0;
            if(!trusted)confirm("确认自己的设备","连接到 "+name+"\n系统配对设备 "+socket.getRemoteDevice().getName()+"\n请确认两台设备都属于你。更换安装后需要重新确认。");
            protocol.write("ack",SyncJson.make("trusted",true,"established",confirmedAt>0));
            JSONObject trust=protocol.read("ack");
            if(!trust.optBoolean("trusted"))throw new IOException("对方未确认设备");
            boolean established=confirmedAt>0&&trust.optBoolean("established");
            WordHistory.blocking(context,db->{
                db.execSQL("INSERT OR IGNORE INTO sync_peers(origin,name,address) VALUES(?,?,?)",new Object[]{peerId,name,address});
                db.execSQL("UPDATE sync_peers SET name=?,address=? WHERE origin=?",new Object[]{name,address,peerId});return true;
            });
            update("准备记录…同步期间请稍后提交新的学习记录。");
            List<JSONObject> local=WordHistory.blocking(context,db->{SyncStore.frozen=true;db.delete("sync_stage",null,null);return SyncStore.all(db);});
            if(!established)backup(session,local);
            JSONObject inventory=SyncProtocol.inventory(local);
            JSONObject other;
            if(leader){protocol.write("inventory",inventory);other=protocol.read("inventory");}
            else{other=protocol.read("inventory");protocol.write("inventory",inventory);}
            List<JSONObject> outgoing=SyncProtocol.missing(local,other,inventory);
            if(leader){protocol.write("request",SyncJson.make("direction","both"));protocol.read("request");}
            else{protocol.read("request");protocol.write("request",SyncJson.make("direction","both"));}
            update("交换记录…");
            List<JSONObject> incoming;
            java.util.function.Consumer<List<JSONObject>> stage=rows->WordHistory.blocking(context,db->{
                db.beginTransaction();try{
                    for(JSONObject r:rows){String id=r.optString("id"),body=SyncJson.canonical(r);
                        if(!SyncProtocol.contains(other,r.optString("origin"),r.optLong("seq")))throw new IllegalArgumentException("收到的记录不在对方固定清单中");
                        try(Cursor c=db.rawQuery("SELECT body FROM sync_stage WHERE session=? AND id=?",new String[]{session,id})) {
                            if(c.moveToFirst()&&!body.equals(c.getString(0)))throw new IllegalArgumentException("暂存记录身份冲突");
                        }
                        db.execSQL("INSERT OR IGNORE INTO sync_stage VALUES(?,?,?)",new Object[]{session,id,body});
                    }
                    db.setTransactionSuccessful();return true;
                }finally{db.endTransaction();}
            });
            if(leader){protocol.batches(outgoing);incoming=protocol.receive(stage);}else{incoming=protocol.receive(stage);protocol.batches(outgoing);}
            List<JSONObject> union=union(local,incoming);
            verifyScope(union,other);
            SyncMerger.validateDependencies(union);
            update("合并预览…");
            List<JSONObject> resolutions=new ArrayList<>();
            if(leader) {
                List<SyncMerger.Conflict> conflicts=SyncMerger.conflicts(union);
                List<SyncMerger.Conflict> old=conflicts.stream().filter(c->c.kind().equals("BASE")).collect(java.util.stream.Collectors.toList());
                if(!old.isEmpty()) {
                    if(established)backup(session,local);
                    String choice=ask(new Question("旧历史基准","有 "+old.size()+" 个词的旧累计记录可能重叠。选择重叠部分的基准，双方新增记录和各自独有词条仍会保留。两端合并前的原始记录已保存，可从同步页导出。",List.of("本机历史","对方历史","取消"),false));
                    if(choice.equals("取消"))throw new IOException("已取消同步");
                    Set<String> localIds=new HashSet<>();for(JSONObject r:local)localIds.add(r.optString("id"));
                    for(var c:old) {
                        JSONObject selected=c.choices().stream().filter(r->localIds.contains(r.optString("id"))==choice.equals("本机历史")).findFirst().orElse(c.choices().get(0));
                        JSONObject resolution=resolution("PICK",c.entity(),SyncJson.child(selected,"data").optString("baseline"),List.of());
                        resolutions.add(resolution);union.add(resolution);
                    }
                }
                for(var c:conflicts)if(!c.kind().equals("BASE")) {
                    List<String> options=new ArrayList<>();int i=0;StringBuilder texts=new StringBuilder();
                    for(JSONObject r:c.choices()){String value=String.valueOf(SyncJson.child(r,"data").opt("value"));options.add("选择 "+(++i));texts.append("版本 ").append(i).append("\n").append(value).append("\n\n");}
                    boolean editable=c.entity().equals(Preferences.DOUBAO_TEMPLATE);if(editable)options.add("编辑合并");options.add("取消");
                    String choice=ask(new Question("处理设置差异 · "+settingLabel(c.entity()),texts.toString(),options,editable));
                    if(choice.equals("取消"))throw new IOException("已取消同步");
                    Object value=choice.startsWith("自定义\n")?choice.substring(4):SyncJson.child(c.choices().get(Integer.parseInt(choice.substring(3))-1),"data").opt("value");
                    JSONObject resolution=resolution(c.kind(),c.entity(),value,c.choices());resolutions.add(resolution);union.add(resolution);
                }
                protocol.batches(resolutions);
            } else {
                resolutions=protocol.receive(rows->{});
                for(JSONObject r:resolutions) {
                    if(!Set.of("SET","PICK").contains(r.optString("kind"))||!peerId.equals(r.optString("origin")))throw new IOException("收到不支持的差异处理记录");
                }
                final List<JSONObject> receivedResolutions=resolutions;
                WordHistory.blocking(context,db->{db.beginTransaction();try{for(JSONObject r:receivedResolutions)db.execSQL("INSERT OR REPLACE INTO sync_stage VALUES(?,?,?)",new Object[]{session,r.optString("id"),SyncJson.canonical(r)});db.setTransactionSuccessful();return true;}finally{db.endTransaction();}});
                union=union(union,resolutions);
            }
            SyncMerger.validateDependencies(union);
            if(!SyncMerger.conflicts(union).isEmpty())throw new IOException("设置差异尚未处理完整");
            long words=union.stream().map(r->r.optString("entity")).filter(k->WordQuery.from(k)!=null).distinct().count();
            if(!established||!resolutions.isEmpty())confirm("开始双向同步","本机记录 "+local.size()+" 条\n收到记录 "+incoming.size()+" 条\n发送记录 "+outgoing.size()+" 条\n合并后词条 "+words+" 个\n将重算每天统计和各能力的复习时间。未提交的练习草稿保留在原设备。");
            protocol.write("ack",SyncJson.make("approved",true));if(!protocol.read("ack").optBoolean("approved"))throw new IOException("对方取消合并");
            active();update("合并进度…");final List<JSONObject> merged=union;
            final List<JSONObject> candidates=union(incoming,resolutions);
            boolean lookupOnly=established&&resolutions.isEmpty()&&SyncMerger.lookupOnly(incoming)&&SyncMerger.lookupOnly(outgoing);
            JSONObject digests=WordHistory.blocking(context,db->{
                db.beginTransaction();try {
                    List<JSONObject> added=new SyncRecords();
                    for(JSONObject r:candidates)if(SyncStore.insert(db,r))added.add(r);
                    if(!lookupOnly||!SyncMerger.applyLookups(db,added))SyncMerger.rebuild(db,merged);
                    if(canceled)throw new IllegalArgumentException("已取消合并，事务已撤销");
                    String event=SyncMerger.eventDigest(db),state=SyncMerger.stateDigest(db);
                    db.execSQL("UPDATE sync_peers SET pending=1,event_digest=?,state_digest=? WHERE origin=?",new Object[]{event,state,peerId});
                    db.setTransactionSuccessful();return SyncJson.make("events",event,"state",state,"durable",true);
                }finally{db.endTransaction();}
            });committed=true;update("等待对方确认…");
            protocol.write("result",digests);JSONObject remoteResult=protocol.read("result");
            if(!remoteResult.optBoolean("durable")||!digests.optString("events").equals(remoteResult.optString("events"))||!digests.optString("state").equals(remoteResult.optString("state")))throw new IOException("双方核对尚未一致，请重新连接对账");
            protocol.write("ack",SyncJson.make("confirmed",true));if(!protocol.read("ack").optBoolean("confirmed"))throw new IOException("尚未收到对方完成确认");
            WordHistory.blocking(context,db->{db.execSQL("UPDATE sync_peers SET pending=0,success_at=? WHERE origin=?",new Object[]{System.currentTimeMillis(),peerId});db.delete("sync_stage","session=?",new String[]{session});return true;});
            complete=true;sent=protocol.sent;received=protocol.received;
            update("同步完成\n收到 "+incoming.size()+" 条，发送 "+outgoing.size()+" 条。两台设备本次进度已一致。");
        } catch(Exception error) {
            String message=error.getMessage();Throwable cause=error.getCause();if(cause!=null)message=cause.getMessage();
            if(protocol!=null)try{protocol.write("error",SyncJson.make("message",message==null?"连接中断":message));}catch(Exception ignored){}
            update(committed?"本机已保存，对方完成状态待确认。请重新连接对账。\n"+message:"同步未完成，学习记录保持原样。\n"+(canceled?"已取消":message));
        } finally {
            if(protocol!=null){sent=protocol.sent;received=protocol.received;}
            if(transport!=null)transport.close();
            SyncStore.frozen=false;running=false;question=null;notifyView();
            context.getMainExecutor().execute(WordHistory::notifyChanged);
        }
    }
    private JSONObject resolution(String kind,String entity,Object value,List<JSONObject> parents) {
        JSONArray ids=new JSONArray();for(JSONObject r:parents)ids.put(r.optString("id"));
        return WordHistory.blocking(context,db->{db.beginTransaction();try{JSONObject r=SyncStore.reserve(db,kind,entity,SyncJson.make("value",value,"parents",ids));db.setTransactionSuccessful();return r;}finally{db.endTransaction();}});
    }
    static List<JSONObject> union(List<JSONObject> first,List<JSONObject> second) {
        Map<String,String> result=new TreeMap<>();
        for(List<JSONObject> list:List.of(first,second))for(int i=0;i<list.size();i++) {
            JSONObject r=list.get(i);String body=SyncRecords.body(list,i),prior=result.putIfAbsent(r.optString("id"),body);
            if(prior!=null&&!prior.equals(body))throw new IllegalArgumentException("同一记录身份的内容不同");
        }
        SyncRecords compact=new SyncRecords();for(String body:result.values())compact.addBody(body);return compact;
    }
    static void checkHandshake(JSONObject peer,String own)throws IOException {
        if(!peer.optString("app").equals("cn.wordedge.app")||peer.optInt("protocol")!=1||peer.optInt("event")!=1||peer.optInt("normalization")!=1||peer.optInt("rules")!=1||!peer.optString("model").equals(Memory.MODEL)||!peer.optString("origin").matches("[0-9a-f-]{36}")||peer.optString("origin").equals(own))throw new IOException("应用、记录或调度规则不兼容，请核对两端版本");
        if(Math.abs(System.currentTimeMillis()-peer.optLong("time"))>5*60000)throw new IOException("设备时间相差超过五分钟，请校准两台设备的时间后重试");
    }
    static void verifyScope(List<JSONObject> merged,JSONObject inventory)throws IOException {
        SyncRecords scope=new SyncRecords();
        for(int i=0;i<merged.size();i++){JSONObject r=merged.get(i);if(SyncProtocol.contains(inventory,r.optString("origin"),r.optLong("seq")))scope.addBody(SyncRecords.body(merged,i));}
        if(!SyncJson.canonical(SyncProtocol.inventory(scope)).equals(SyncJson.canonical(inventory)))throw new IOException("收到的记录与对方固定清单不一致");
    }
    private void backup(String session,List<JSONObject> records)throws IOException {
        File dir=new File(context.getFilesDir(),"sync-backups");if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException("无法保存同步前恢复点");
        File target=new File(dir,session+".jsonl");
        try(FileOutputStream out=new FileOutputStream(target)) {
            for(JSONObject r:records)out.write((SyncJson.canonical(r)+"\n").getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        }
    }
    static String settingLabel(String key){return switch(key){case Preferences.STUDY_BOOK->"词书";case Preferences.STUDY_NEW_GOAL->"每日新词";case Preferences.STUDY_REVIEW_GOAL->"每日复习";case Preferences.STUDY_MIX->"新旧混排";case Preferences.STUDY_RETENTION->"目标保持率";case Preferences.DOUBAO_TEMPLATE->"豆包提示词";case Preferences.OPEN_DOUBAO->"自动打开豆包";default->key;};}
}
