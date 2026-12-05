package cn.wordedge.app;

import org.json.*;
import java.io.*;
import java.nio.*;
import java.nio.charset.*;
import java.util.*;

final class SyncProtocol {
    static final int VERSION=1, MAX_RECORD=64*1024, MAX_FRAME=1024*1024;
    static final long MAX_TOTAL=256L*1024*1024;
    static final Set<String> TYPES=Set.of("handshake","inventory","request","batch","ack","result","error");
    final DataInputStream input; final DataOutputStream output;long received,sent;
    SyncProtocol(InputStream input,OutputStream output){this.input=new DataInputStream(new BufferedInputStream(input));this.output=new DataOutputStream(new BufferedOutputStream(output));}
    void write(String type,JSONObject body) throws IOException {
        if(!TYPES.contains(type))throw new IOException("未知协议消息");
        byte[] data=SyncJson.canonical(SyncJson.make("type",type,"body",body)).getBytes(StandardCharsets.UTF_8);
        if(data.length>MAX_FRAME||(sent+=data.length)>MAX_TOTAL)throw new IOException("同步发送超过容量限制");
        output.writeInt(data.length);output.write(data);output.flush();
    }
    JSONObject read(String expected) throws IOException {
        int size=input.readInt();
        if(size<=0||size>MAX_FRAME||(received+=size)>MAX_TOTAL)throw new IOException("同步消息超过容量限制");
        byte[] data=new byte[size];input.readFully(data);
        try {
            String text=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(data)).toString();
            JSONObject message=SyncJson.object(text);String type=SyncJson.string(message,"type");
            if(type.equals("error"))throw new IOException(SyncJson.child(message,"body").optString("message","对方结束同步"));
            if(!expected.equals(type))throw new IOException("同步消息顺序不兼容");
            return SyncJson.child(message,"body");
        } catch(IllegalArgumentException|CharacterCodingException error){throw new IOException("无法解析同步消息",error);}
    }
    static JSONObject inventory(List<JSONObject> records) {
        Map<String,TreeMap<Long,String>> origins=new TreeMap<>();
        for(JSONObject r:records)origins.computeIfAbsent(r.optString("origin"),k->new TreeMap<>()).put(r.optLong("seq"),SyncJson.hash(SyncJson.canonical(r)));
        JSONObject result=new JSONObject();
        for(var entry:origins.entrySet()) {
            JSONArray ranges=new JSONArray();long begin=-1,last=-1;StringBuilder hashes=new StringBuilder();
            Map<Long,StringBuilder> blockText=new TreeMap<>();
            for(var seq:entry.getValue().entrySet()) {
                long n=seq.getKey();hashes.append(n).append(':').append(seq.getValue()).append('\n');
                blockText.computeIfAbsent(n/256,k->new StringBuilder()).append(n).append(':').append(seq.getValue()).append('\n');
                if(begin<0){begin=n;last=n;}else if(n==last+1)last=n;else{ranges.put(new JSONArray().put(begin).put(last));begin=last=n;}
            }
            if(begin>0)ranges.put(new JSONArray().put(begin).put(last));
            JSONObject blocks=new JSONObject();
            try{for(var b:blockText.entrySet())blocks.put(Long.toString(b.getKey()),SyncJson.hash(b.getValue().toString()));
                result.put(entry.getKey(),SyncJson.make("ranges",ranges,"hash",SyncJson.hash(hashes.toString()),"blocks",blocks));}catch(JSONException e){throw new IllegalArgumentException(e);}
        }
        return result;
    }
    static boolean contains(JSONObject inventory,String origin,long sequence) {
        JSONObject group=inventory.optJSONObject(origin);if(group==null)return false;
        JSONArray ranges=group.optJSONArray("ranges");if(ranges==null||ranges.length()>100000)throw new IllegalArgumentException("来源序号范围错误");
        long previous=0;
        for(int i=0;i<ranges.length();i++) {
            JSONArray range=ranges.optJSONArray(i);if(range==null||range.length()!=2)throw new IllegalArgumentException("来源序号范围错误");
            long start=range.optLong(0),end=range.optLong(1);
            if(start<=previous||end<start)throw new IllegalArgumentException("来源序号范围重叠");
            previous=end;if(sequence>=start&&sequence<=end)return true;
        }
        return false;
    }
    static List<JSONObject> missing(List<JSONObject> local,JSONObject peerInventory,JSONObject localInventory) {
        SyncRecords result=new SyncRecords();
        for(int index=0;index<local.size();index++) {
            JSONObject r=local.get(index);
            String origin=r.optString("origin");JSONObject a=localInventory.optJSONObject(origin),b=peerInventory.optJSONObject(origin);
            String block=Long.toString(r.optLong("seq")/256);
            JSONObject ab=a.optJSONObject("blocks"),bb=b==null?null:b.optJSONObject("blocks");
            boolean changed=bb!=null&&bb.has(block)&&!ab.optString(block).equals(bb.optString(block));
            if(!contains(peerInventory,origin,r.optLong("seq"))||changed)result.addBody(SyncRecords.body(local,index));
        }
        return result;
    }
    void batches(List<JSONObject> records) throws IOException {
        int offset=0,index=0;
        while(offset<records.size()) {
            JSONArray batch=new JSONArray();int bytes=0;
            while(offset<records.size()&&batch.length()<100&&bytes<512*1024) {
                JSONObject record=records.get(offset++);bytes+=SyncJson.canonical(record).length()*3;batch.put(record);
            }
            String digest=SyncJson.hash(SyncJson.canonical(batch));String id=Integer.toString(index++);
            write("batch",SyncJson.make("id",id,"records",batch,"hash",digest,"end",false));
            JSONObject ack=read("ack");if(!id.equals(ack.optString("id"))||!digest.equals(ack.optString("hash")))throw new IOException("数据批次确认不一致");
        }
        write("batch",SyncJson.make("end",true,"count",records.size()));
    }
    List<JSONObject> receive(java.util.function.Consumer<List<JSONObject>> stage) throws IOException {
        List<JSONObject> result=new SyncRecords();int index=0;
        while(true) {
            JSONObject body=read("batch");
            if(body.optBoolean("end")) {if(body.optInt("count",-1)!=result.size())throw new IOException("记录总数不一致");return result;}
            JSONArray batch=body.optJSONArray("records");String id=Integer.toString(index++);
            if(batch==null||batch.length()==0||batch.length()>100||!id.equals(body.optString("id"))||!SyncJson.hash(SyncJson.canonical(batch)).equals(body.optString("hash")))throw new IOException("数据批次校验失败");
            List<JSONObject> accepted=new ArrayList<>();
            for(int i=0;i<batch.length();i++) {
                JSONObject record=batch.optJSONObject(i);if(record==null)throw new IOException("无效记录");
                try{SyncStore.validate(record);}catch(RuntimeException e){throw new IOException(e.getMessage(),e);}
                accepted.add(record);
            }
            stage.accept(accepted);result.addAll(accepted);
            write("ack",SyncJson.make("id",id,"hash",body.optString("hash")));
        }
    }
}
