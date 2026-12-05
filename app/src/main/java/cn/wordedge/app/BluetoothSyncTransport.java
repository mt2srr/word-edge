package cn.wordedge.app;

import android.annotation.SuppressLint;
import android.bluetooth.*;
import android.content.Context;
import java.io.*;
import java.util.UUID;
import java.util.concurrent.*;

@SuppressLint("MissingPermission")
final class BluetoothSyncTransport implements AutoCloseable {
    static final UUID SERVICE=UUID.fromString("813e8133-2449-44f1-8910-d5ce96727c35");
    private volatile BluetoothSocket socket;
    private volatile BluetoothServerSocket server;
    private volatile boolean closed;
    private final ScheduledExecutorService deadlines=Executors.newSingleThreadScheduledExecutor();
    final BluetoothAdapter adapter;
    BluetoothSyncTransport(Context context){BluetoothManager manager=context.getSystemService(BluetoothManager.class);adapter=manager==null?null:manager.getAdapter();}
    BluetoothSocket connect(BluetoothDevice device) throws IOException {
        if(closed)throw new IOException("同步已取消");
        socket=device.createRfcommSocketToServiceRecord(SERVICE);
        ScheduledFuture<?> timeout=deadlines.schedule(this::close,30,TimeUnit.SECONDS);
        try{socket.connect();return socket;}finally{timeout.cancel(false);}
    }
    BluetoothSocket accept() throws IOException {
        if(closed)throw new IOException("同步已取消");
        server=adapter.listenUsingRfcommWithServiceRecord("WordEdge Sync",SERVICE);
        try{socket=server.accept(120000);return socket;}finally{server.close();server=null;}
    }
    void sessionDeadline(){deadlines.schedule(this::close,30,TimeUnit.MINUTES);}
    @Override public void close(){closed=true;try{if(server!=null)server.close();}catch(IOException ignored){}try{if(socket!=null)socket.close();}catch(IOException ignored){}deadlines.shutdownNow();}
}
