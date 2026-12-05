package cn.wordedge.app;

import org.json.JSONObject;
import java.util.*;

/** Retains compact canonical text; parsed batches can be reclaimed during large exchanges. */
final class SyncRecords extends AbstractList<JSONObject> {
    private final List<String> bodies=new ArrayList<>();
    @Override public JSONObject get(int index){return SyncJson.object(bodies.get(index));}
    @Override public int size(){return bodies.size();}
    @Override public boolean add(JSONObject record){bodies.add(SyncJson.canonical(record));return true;}
    void addBody(String body){bodies.add(body);}
    String body(int index){return bodies.get(index);}
    static String body(List<JSONObject> records,int index){return records instanceof SyncRecords compact?compact.body(index):SyncJson.canonical(records.get(index));}
}
