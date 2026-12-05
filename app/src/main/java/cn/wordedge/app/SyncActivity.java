package cn.wordedge.app;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.*;
import android.bluetooth.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.file.Files;
import java.util.*;

public final class SyncActivity extends Activity implements SyncEngine.View {
    private LinearLayout body;
    private SyncEngine engine;
    private AlertDialog dialog;
    private SyncEngine.Question showing;
    private boolean active;
    private File exportFile;
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);engine=SyncEngine.get(this);
        if(state!=null&&state.getString("export")!=null)exportFile=new File(state.getString("export"));
        LinearLayout page=Ui.pageColumn(this,Ui.page(this),R.string.sync_title);
        ScrollView scroll=new ScrollView(this);body=Ui.column(this);scroll.addView(body);page.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
    }
    @Override protected void onResume(){super.onResume();active=true;engine.view=this;changed();}
    @Override protected void onPause(){active=false;if(engine.view==this)engine.view=null;super.onPause();}
    @Override protected void onStop(){super.onStop();if(!isChangingConfigurations()&&engine.running)engine.cancel();}
    @Override protected void onDestroy(){if(dialog!=null)dialog.dismiss();super.onDestroy();}
    @Override protected void onSaveInstanceState(Bundle state){super.onSaveInstanceState(state);if(exportFile!=null)state.putString("export",exportFile.getAbsolutePath());}
    @SuppressLint("MissingPermission")
    @Override public void changed() {
        if(!active||isFinishing())return;
        if(engine.running)getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        body.removeAllViews();text(Build.MANUFACTURER+" "+Build.MODEL,20,true);
        text(engine.status,16,false);
        text("同步查词、收藏、学习日期、练习结果、复习计划和通用设置。音频文件和本机权限由各自设备管理。",14,false);
        if(engine.running) {
            button("取消同步",engine::cancel);showQuestion();return;
        }
        if(dialog!=null){dialog.dismiss();dialog=null;}showing=null;
        BluetoothManager manager=getSystemService(BluetoothManager.class);BluetoothAdapter adapter=manager==null?null:manager.getAdapter();
        if(adapter==null){text("这台设备不支持经典蓝牙。",16,false);backups();return;}
        if(!permission()) {button("允许连接附近设备",()->requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT},701));backups();return;}
        if(!adapter.isEnabled()){button("开启蓝牙",()->startActivity(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)));backups();return;}
        button("系统蓝牙配对",()->startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)));
        button("等待连接",()->engine.start(null));
        Set<BluetoothDevice> bonded=adapter.getBondedDevices();
        text("已配对设备",18,true);
        if(bonded.isEmpty())text("还没有已配对设备。请在系统蓝牙设置中配对后返回这里。",14,false);
        List<BluetoothDevice> ordered=new ArrayList<>(bonded);
        String recent=getSharedPreferences("sync-local",MODE_PRIVATE).getString("recent","");
        ordered.sort(Comparator.comparing(d->!d.getAddress().equals(recent)));
        for(BluetoothDevice device:ordered) {
            String name=device.getName();
            button("连接并同步 · "+(name==null?device.getAddress():name),()->{
                getSharedPreferences("sync-local",MODE_PRIVATE).edit().putString("recent",device.getAddress()).apply();engine.start(device);
            });
        }
        WordHistory.execute(this,db->{
            List<String> rows=new ArrayList<>();
            try(android.database.Cursor c=db.rawQuery("SELECT name,success_at,pending FROM sync_peers ORDER BY success_at DESC",null)) {
                while(c.moveToNext())rows.add(c.getString(0)+"\n"+(c.getInt(2)!=0?"对方完成状态待确认，请重新连接":c.getLong(1)>0?"最近双方确认 "+Memory.timeLabel(c.getLong(1)):"已确认设备，尚未同步完成"));
            }return rows;
        },rows->{if(active&&!engine.running&&rows!=null)for(String row:rows)text(row,14,false);});
        backups();
    }
    private void backups(){button("导出最近同步前的原始记录",()->{
        File dir=new File(getFilesDir(),"sync-backups");File[] files=dir.listFiles((d,n)->n.endsWith(".jsonl"));
        if(files==null||files.length==0){Toast.makeText(this,"开始首次同步时会保存恢复点",Toast.LENGTH_SHORT).show();return;}
        Arrays.sort(files,Comparator.comparingLong(File::lastModified).reversed());exportFile=files[0];
        startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/x-ndjson").putExtra(Intent.EXTRA_TITLE,"点词-同步前记录.jsonl"),702);
    });}
    private void showQuestion() {
        SyncEngine.Question next=engine.question;
        if(next==showing)return;
        if(dialog!=null){dialog.dismiss();dialog=null;}showing=next;
        if(next==null)return;
        AlertDialog.Builder builder=new AlertDialog.Builder(this).setTitle(next.title()).setMessage(next.text()).setCancelable(false);
        if(next.choices().size()<=2) {
            builder.setPositiveButton(next.choices().get(0),(d,w)->engine.answer(next.choices().get(0)));
            builder.setNegativeButton(next.choices().get(1),(d,w)->engine.answer(next.choices().get(1)));
        } else {
            // A scrollable message keeps both full prompt versions available before selection.
            ScrollView scroll=new ScrollView(this);LinearLayout content=Ui.column(this);scroll.addView(content);
            content.setPadding(Ui.dp(this,18),Ui.dp(this,8),Ui.dp(this,18),Ui.dp(this,8));
            content.addView(Ui.text(this,next.text(),15,Ui.INK,false));
            builder.setMessage(null).setView(scroll);
            for(String choice:next.choices()) {
                Button b=Ui.button(this,choice,Ui.GREEN,Ui.TINT);content.addView(b,Ui.row(this,10));
                b.setOnClickListener(v->{dialog.dismiss();if(choice.equals("编辑合并"))editPrompt(next);else engine.answer(choice);});
            }
        }
        dialog=builder.create();dialog.show();
    }
    private void editPrompt(SyncEngine.Question q) {
        EditText editor=new EditText(this);editor.setMinLines(6);editor.setHint("输入合并后的豆包提示词");editor.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(12000)});
        dialog=new AlertDialog.Builder(this).setTitle("合并豆包提示词").setView(editor).setPositiveButton("保存并同步",null).setNegativeButton("取消同步",(d,w)->engine.answer("取消")).setCancelable(false).create();
        dialog.show();dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{String value=editor.getText().toString();if(value.trim().isEmpty()){editor.setError("请输入提示词");return;}engine.answer("自定义\n"+value);dialog.dismiss();});
    }
    private boolean permission(){return Build.VERSION.SDK_INT<31||checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)==PackageManager.PERMISSION_GRANTED;}
    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] results){super.onRequestPermissionsResult(request,permissions,results);if(request==701){if(results.length==0||results[0]!=PackageManager.PERMISSION_GRANTED)Toast.makeText(this,"连接权限未开启，可在设置中授权后重试",Toast.LENGTH_LONG).show();changed();}}
    @Override protected void onActivityResult(int request,int result,Intent data){super.onActivityResult(request,result,data);
        if(request==702&&result==RESULT_OK&&data!=null&&data.getData()!=null&&exportFile!=null){File file=exportFile;android.net.Uri uri=data.getData();RecordingStore.background(this,()->{try(OutputStream out=getContentResolver().openOutputStream(uri)){if(out==null)throw new IOException("无法创建文件");Files.copy(file.toPath(),out);}return true;},(ok,error)->Toast.makeText(this,error==null?"原始记录已导出":"导出失败，请重试",Toast.LENGTH_LONG).show());}
    }
    private void text(String text,int size,boolean bold){body.addView(Ui.text(this,text,size,Ui.INK,bold),Ui.row(this,12));}
    private void button(String label,Runnable action){Button b=Ui.button(this,label,Ui.GREEN,Ui.TINT);b.setOnClickListener(v->action.run());body.addView(b,Ui.row(this,10));}
}
