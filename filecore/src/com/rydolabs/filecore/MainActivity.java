package com.rydolabs.filecore;

import android.app.*;
import android.os.*;
import android.content.*;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

public final class MainActivity extends Activity {
    static final String DIR = Document.MIME_TYPE_DIR;
    static final int PICK = 10;
    final ExecutorService io = Executors.newSingleThreadExecutor();
    final ArrayList<Entry> route = new ArrayList<>();
    Uri tree;
    Entry clipboard;
    boolean cut, busy;
    TextView path, status;
    LinearLayout rows;
    EditText filter;
    Button choose, up, paste, folder, refresh;
    ArrayList<Entry> items = new ArrayList<>();
    int loadVersion;

    static final class Entry {
        final String id, name, mime;
        final long size, date;
        final int flags;
        Entry(String i,String n,String m,long s,long d,int f) {
            id=i; name=n; mime=m; size=s; date=d; flags=f;
        }
        boolean dir(){return DIR.equals(mime);}
    }
    interface Work { void run() throws Exception; }
    int dp(float x){return (int)(x*getResources().getDisplayMetrics().density+.5f);}
    TextView text(String s,int sp){
        TextView t=new TextView(this); t.setText(s); t.setTextSize(sp);
        t.setTextColor(0xff263238); t.setPadding(dp(12),dp(7),dp(12),dp(7)); return t;
    }
    Button button(String s,View.OnClickListener f){
        Button b=new Button(this); b.setText(s); b.setAllCaps(false); b.setTextSize(13);
        b.setOnClickListener(f); return b;
    }
    LinearLayout bar(){LinearLayout l=new LinearLayout(this);l.setOrientation(0);return l;}
    void addButton(LinearLayout l,Button b){l.addView(b,new LinearLayout.LayoutParams(0,dp(49),1));}
    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        getWindow().setStatusBarColor(0xff16465c); getWindow().setNavigationBarColor(0xff16465c);
        LinearLayout root=new LinearLayout(this);root.setOrientation(1);root.setBackgroundColor(0xfff5f7f8);
        TextView title=text("FileCore  •  0.1",21);title.setTextColor(Color.WHITE);title.setBackgroundColor(0xff16465c);root.addView(title);
        LinearLayout first=bar();
        choose=button("저장소",v->pick()); up=button("상위",v->goUp()); refresh=button("새로고침",v->load());
        addButton(first,choose);addButton(first,up);addButton(first,refresh);root.addView(first);
        path=text("저장소를 선택하세요",14);path.setMaxLines(3);root.addView(path);
        filter=new EditText(this);filter.setSingleLine();filter.setTextSize(15);filter.setHint("현재 폴더 검색");root.addView(filter);
        filter.addTextChangedListener(new android.text.TextWatcher(){
            public void beforeTextChanged(CharSequence s,int st,int c,int a){}
            public void onTextChanged(CharSequence s,int st,int before,int count){render();}
            public void afterTextChanged(android.text.Editable e){}
        });
        ScrollView scroll=new ScrollView(this);rows=new LinearLayout(this);rows.setOrientation(1);scroll.addView(rows);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        status=text("파일을 길게 눌러 작업 메뉴를 엽니다.",13);root.addView(status);
        LinearLayout bottom=bar();folder=button("새 폴더",v->nameDialog("새 폴더","",n->run("폴더 생성",()->create(current().id,DIR,n))));
        paste=button("붙여넣기",v->paste());addButton(bottom,folder);addButton(bottom,paste);root.addView(bottom);
        setContentView(root);
        String saved=getPreferences(0).getString("tree",null);
        if(saved!=null){try{setTree(Uri.parse(saved));}catch(Exception e){tree=null;route.clear();}}
        controls();
    }
    void pick(){
        if(busy)return;
        Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION|Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        startActivityForResult(i,PICK);
    }
    @Override protected void onActivityResult(int req,int result,Intent data){
        super.onActivityResult(req,result,data);
        if(req!=PICK||result!=RESULT_OK||data==null||data.getData()==null)return;
        Uri u=data.getData();
        try{
            getContentResolver().takePersistableUriPermission(u,data.getFlags()&(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION));
            setTree(u);getPreferences(0).edit().putString("tree",u.toString()).apply();
        }catch(Exception e){message("저장소 권한 오류: "+e.getMessage());}
    }
    Uri uri(String id){return DocumentsContract.buildDocumentUriUsingTree(tree,id);}
    Entry current(){return route.get(route.size()-1);}
    void setTree(Uri u){
        String id=DocumentsContract.getTreeDocumentId(u);
        tree=u;route.clear();clipboard=null;cut=false;
        route.add(new Entry(id,id,DIR,0,0,0));load();
    }
    List<Entry> children(String id)throws IOException{
        ArrayList<Entry> out=new ArrayList<>();
        Uri u=DocumentsContract.buildChildDocumentsUriUsingTree(tree,id);
        String[] cols={Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,Document.COLUMN_MIME_TYPE,Document.COLUMN_SIZE,Document.COLUMN_LAST_MODIFIED,Document.COLUMN_FLAGS};
        try(Cursor c=getContentResolver().query(u,cols,null,null,null)){
            if(c==null)throw new IOException("폴더를 읽을 수 없습니다");
            while(c.moveToNext())out.add(new Entry(c.getString(0),c.getString(1),c.getString(2),c.getLong(3),c.getLong(4),c.getInt(5)));
        }
        Collections.sort(out,(a,b)->a.dir()!=b.dir()?(a.dir()?-1:1):a.name.compareToIgnoreCase(b.name));
        return out;
    }
    void controls(){
        boolean ready=tree!=null&&!route.isEmpty()&&!busy;
        choose.setEnabled(!busy); up.setEnabled(ready&&route.size()>1);
        refresh.setEnabled(ready);folder.setEnabled(ready);
        paste.setEnabled(ready&&clipboard!=null);filter.setEnabled(ready);
    }
    void load(){
        if(tree==null||route.isEmpty()||busy)return;
        busy=true;controls();status.setText("폴더 읽는 중...");
        String id=current().id;
        StringBuilder p=new StringBuilder();for(Entry e:route){if(p.length()>0)p.append(" / ");p.append(e.name);}
        path.setText(p.toString());items.clear();render();
        int v=++loadVersion;
        io.execute(()->{
            try{
                List<Entry> result=children(id);
                runOnUiThread(()->{if(v!=loadVersion)return;items=new ArrayList<>(result);busy=false;render();controls();showCount();});
            }catch(Exception e){runOnUiThread(()->{busy=false;controls();status.setText("읽기 실패: "+e.getMessage());});}
        });
    }
    void showCount(){status.setText(items.size()+"개 항목"+(clipboard==null?"":"  |  "+(cut?"이동: ":"복사: ")+clipboard.name));}
    void render(){
        if(rows==null)return;
        rows.removeAllViews();
        String q=filter.getText().toString().trim().toLowerCase(Locale.ROOT);
        for(Entry e:items){
            if(!e.name.toLowerCase(Locale.ROOT).contains(q))continue;
            LinearLayout row=new LinearLayout(this);row.setOrientation(0);row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(8),dp(5),dp(8),dp(5));
            TextView icon=text(e.dir()?"▣":"▤",26);icon.setTextColor(e.dir()?0xffd28b24:0xff426d85);row.addView(icon);
            LinearLayout info=new LinearLayout(this);info.setOrientation(1);
            TextView n=text(e.name,16);n.setPadding(0,0,0,0);info.addView(n);
            TextView meta=text(e.dir()?"폴더":formatSize(e.size),12);meta.setPadding(0,0,0,0);meta.setTextColor(0xff667780);info.addView(meta);
            row.addView(info,new LinearLayout.LayoutParams(0,-2,1));
            TextView more=text("⋮",22);row.addView(more);
            row.setOnClickListener(v->{if(busy)return;if(e.dir()){route.add(e);filter.setText("");load();}else open(e);});
            row.setOnLongClickListener(v->{if(!busy)menu(e);return true;});more.setOnClickListener(v->{if(!busy)menu(e);});
            rows.addView(row,new LinearLayout.LayoutParams(-1,-2));
            View line=new View(this);line.setBackgroundColor(0xffdbe3e7);rows.addView(line,new LinearLayout.LayoutParams(-1,dp(1)));
        }
    }
    static String formatSize(long s){
        if(s<1024)return s+" B";
        if(s<1048576)return String.format(Locale.ROOT,"%.1f KB",s/1024d);
        if(s<1073741824)return String.format(Locale.ROOT,"%.1f MB",s/1048576d);
        return String.format(Locale.ROOT,"%.1f GB",s/1073741824d);
    }
    void goUp(){if(!busy&&route.size()>1){route.remove(route.size()-1);filter.setText("");load();}}
    @Override public void onBackPressed(){if(busy)return;if(route.size()>1)goUp();else super.onBackPressed();}
    void open(Entry e){
        try{
            Intent i=new Intent(Intent.ACTION_VIEW);i.setDataAndType(uri(e.id),e.mime==null?"application/octet-stream":e.mime);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);startActivity(i);
        }catch(Exception ex){message("열 수 있는 앱이 없습니다.");}
    }
    void menu(Entry e){
        String[] options={"복사","이동","이름 변경","삭제","속성"};
        new AlertDialog.Builder(this).setTitle(e.name).setItems(options,(d,k)->{
            switch(k){
                case 0:clipboard=e;cut=false;controls();showCount();break;
                case 1:clipboard=e;cut=true;controls();showCount();break;
                case 2:nameDialog("이름 변경",e.name,n->run("이름 변경",()->{
                    if(n.equals(e.name))return;
                    requireAbsent(current().id,n);
                    if(DocumentsContract.renameDocument(getContentResolver(),uri(e.id),n)==null)throw new IOException("이름 변경 실패");
                    if(clipboard!=null&&clipboard.id.equals(e.id))clipboard=null;
                }));break;
                case 3:new AlertDialog.Builder(this).setTitle("영구 삭제").setMessage(e.name+"\n폴더의 하위 항목도 삭제될 수 있습니다.").setNegativeButton("취소",null).setPositiveButton("삭제",(x,y)->run("삭제",()->{
                    if(!DocumentsContract.deleteDocument(getContentResolver(),uri(e.id)))throw new IOException("삭제 실패");
                    if(clipboard!=null&&clipboard.id.equals(e.id))clipboard=null;
                })).show();break;
                case 4:new AlertDialog.Builder(this).setTitle(e.name).setMessage("형식: "+e.mime+"\n크기: "+formatSize(e.size)+"\n수정: "+(e.date>0?new Date(e.date).toString():"알 수 없음")).setPositiveButton("닫기",null).show();break;
            }
        }).show();
    }
    interface NameAction{void accept(String name);}
    void nameDialog(String title,String original,NameAction f){
        if(busy||route.isEmpty())return;
        EditText t=new EditText(this);t.setSingleLine();t.setText(original);t.selectAll();
        new AlertDialog.Builder(this).setTitle(title).setView(t).setNegativeButton("취소",null).setPositiveButton("확인",(d,k)->{
            String n=t.getText().toString();
            if(n.trim().isEmpty()||n.equals(".")||n.equals("..")||n.contains("/")||n.indexOf(0)>=0){message("올바른 이름을 입력하세요.");return;}
            f.accept(n);
        }).show();
    }
    void message(String s){new AlertDialog.Builder(this).setMessage(s).setPositiveButton("확인",null).show();}
    void run(String title,Work work){
        if(busy||route.isEmpty())return;
        busy=true;controls();status.setText(title+" 중...");
        io.execute(()->{
            String error=null;
            try{work.run();}catch(Exception e){error=e.getMessage()==null?e.getClass().getSimpleName():e.getMessage();}
            final String err=error;
            runOnUiThread(()->{busy=false;controls();load();if(err!=null)message(title+" 실패: "+err);else Toast.makeText(this,title+" 완료",Toast.LENGTH_SHORT).show();});
        });
    }
    void requireAbsent(String parent,String name)throws IOException{
        for(Entry e:children(parent))if(name.equals(e.name))throw new IOException("같은 이름이 있습니다. 덮어쓰지 않았습니다.");
    }
    Uri create(String parent,String mime,String name)throws IOException{
        requireAbsent(parent,name);
        Uri u=DocumentsContract.createDocument(getContentResolver(),uri(parent),mime==null?"application/octet-stream":mime,name);
        if(u==null)throw new IOException("생성 실패: "+name);
        return u;
    }
    void paste(){
        if(busy||clipboard==null||route.isEmpty())return;
        Entry src=clipboard;boolean move=cut;String dest=current().id;
        for(Entry ancestor:route)if(ancestor.id.equals(src.id)){message("자기 자신 또는 하위 폴더로 복사할 수 없습니다.");return;}
        run(move?"이동":"복사",()->{
            copy(src,dest,new HashSet<String>(),0);
            if(move){
                try{if(!DocumentsContract.deleteDocument(getContentResolver(),uri(src.id)))throw new IOException("삭제 실패");}
                catch(Exception ex){throw new IOException("복사는 완료됐으나 원본 삭제 실패. 양쪽 파일을 확인하세요.",ex);}
            }
            clipboard=null;cut=false;
        });
    }
    void copy(Entry src,String parent,Set<String> visiting,int depth)throws IOException{
        if(depth>128||!visiting.add(src.id))throw new IOException("순환 또는 깊은 폴더");
        Uri target=null;boolean ok=false;
        try{
            if(src.dir()){
                List<Entry> entries=children(src.id);
                target=create(parent,DIR,src.name);
                String id=DocumentsContract.getDocumentId(target);
                for(Entry e:entries)copy(e,id,visiting,depth+1);
            }else{
                target=create(parent,src.mime,src.name);
                long total=0;
                try(InputStream in=getContentResolver().openInputStream(uri(src.id));OutputStream out=getContentResolver().openOutputStream(target,"w")){
                    if(in==null||out==null)throw new IOException("스트림 열기 실패");
                    byte[] buffer=new byte[128*1024];int n;
                    while((n=in.read(buffer))!=-1){if(n==0)continue;out.write(buffer,0,n);total+=n;}
                    out.flush();
                }
                if(src.size>0&&src.size!=total)throw new IOException("복사한 크기가 원본 메타데이터와 다릅니다.");
            }
            ok=true;
        }finally{
            visiting.remove(src.id);
            if(!ok&&target!=null){try{DocumentsContract.deleteDocument(getContentResolver(),target);}catch(Exception ignored){}}
        }
    }
}
