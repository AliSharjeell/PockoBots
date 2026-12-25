package dev.pocket.agent;

import android.app.*;
import android.content.*;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.io.File;
import java.util.*;
import java.util.concurrent.*;

/** Modern native bot shell for chat, terminals, files, model settings and connectors. */
public class BotsActivity extends androidx.activity.ComponentActivity {
    static volatile boolean foreground;
    private final Handler main=new Handler(Looper.getMainLooper());private final ExecutorService io=Executors.newFixedThreadPool(3),inputs=Executors.newSingleThreadExecutor();
    private AgentApi api;private JSONObject state=new JSONObject(),detail,spaceDetail;private String selected="",selectedSpaceId="",screen="Chat",draft="",signature="";
    private LinearLayout page,body,thread,replyBanner,homeResults;private FrameLayout root,dockOverlay;private EditText composer;private ChatScrollView chatScroll;private SpaceCanvasView spaceCanvas;private int spaceSplitMode=0;private boolean visible,polling,follow=true;
    private String replyQuote="",homeSearchQuery="",pendingRead="";
    private final ArrayList<String> messageRows=new ArrayList<>();private View jumpToLatest;private MarketplaceUi marketplaceUi;private WorkingAvatarView headerAvatar;private AgentIcon composerAction;private boolean chatBusy;private JSONObject currentJob;
    private int pendingMotion=0,navigationEpoch=0;private boolean animatePage;private BotWorkspace workspace;private ChatMarkdown markdown;private final Runnable poll=()->refresh(false);
    /** Files picked for the next message, before it is sent. */
    private final ArrayList<PendingAttachment> pendingAttachments=new ArrayList<>();
    private LinearLayout attachmentStrip,slashMenu;private androidx.activity.result.ActivityResultLauncher<String[]> filePicker;
    private androidx.activity.result.ActivityResultLauncher<Intent> assistantRole;
    private androidx.activity.result.ActivityResultLauncher<Intent> screenshot;
    private androidx.activity.result.ActivityResultLauncher<Void> cameraPhoto;
    private androidx.activity.result.ActivityResultLauncher<String> micPermission;
    /** True when the message being sent came from the microphone, so its reply is spoken. */
    private boolean voiceTurn=false;
    private androidx.activity.result.ActivityResultLauncher<String[]> memoryImport;
    private androidx.activity.result.ActivityResultLauncher<String> memoryExport;
    private String memoryTarget="shared",memoryExportText="";
    private EditText privateMemoryField,sharedMemoryField;
    private androidx.activity.result.ActivityResultLauncher<String> backupSave;
    private androidx.activity.result.ActivityResultLauncher<String[]> backupPick;
    private androidx.activity.result.ActivityResultLauncher<Intent> unknownSources;
    private AppUpdater.ApkAsset pendingInstallAsset;
    private boolean pendingInstallMobileUse,updateCheckStarted;
    private String backupText="";
    /** The provider and model lists of the chat menu, kept so a tap on them shows something at once. */
    private JSONArray providerList;private JSONObject modelCatalogue;private String modelCatalogueProvider="";
    interface Result {void done(Object value)throws Exception;}
    void marketplaceRequest(String method,String path,JSONObject data,Result done,java.util.function.Consumer<String> failed){
        if(api==null)return;AgentApi connection=api;io.execute(()->{try{Object value=connection.request(method,path,data);main.post(()->{if(!isDestroyed())try{done.done(value);}catch(Exception e){failed.accept(e.getMessage());}});}catch(Exception e){main.post(()->{if(!isDestroyed())failed.accept(e.getMessage());});}});
    }
    private boolean oauthReturn(Intent intent){Uri data=intent.getData();return data!=null&&"pockobots".equals(data.getScheme())&&"oauth".equals(data.getHost())&&"/complete".equals(data.getPath());}

    int dp(int n){return AgentStyle.dp(this,n);}
    String getSelectedBotId(){return selected;}
    JSONObject json(Object...pairs){JSONObject value=new JSONObject();try{for(int i=0;i<pairs.length;i+=2)value.put((String)pairs[i],pairs[i+1]);}catch(Exception e){throw new IllegalArgumentException(e);}return value;}
    JSONObject currentState(){return state;}
    Handler mainHandler(){return main;}
    LinearLayout column(){LinearLayout v=new LinearLayout(this);v.setOrientation(LinearLayout.VERTICAL);return v;}
    LinearLayout row(){LinearLayout v=new LinearLayout(this);v.setGravity(Gravity.CENTER_VERTICAL);return v;}
    TextView text(String value,int size){TextView v=AgentStyle.text(this,value,size);v.setPadding(dp(8),dp(6),dp(8),dp(6));return v;}
    TextView muted(String value,int size){TextView v=text(value,size);v.setTextColor(AgentStyle.MUTED);return v;}
    Button button(LinearLayout parent,String title,Runnable action,boolean primary){Button v=new Button(this);v.setText(title);AgentStyle.button(v,primary);parent.addView(v);v.setOnClickListener(w->action.run());return v;}
    EditText field(LinearLayout parent,String label,String value,boolean secret){parent.addView(text(label,12));EditText v=new EditText(this);AgentStyle.input(v);v.setSingleLine(true);if(secret)v.setInputType(129);v.setText(value);parent.addView(v);return v;}
    void request(String method,String path,JSONObject data,Result done){requestQuiet(method,path,data,done,()->{} ,true);}
    void requestQuiet(String method,String path,JSONObject data,Result done,Runnable failed){requestQuiet(method,path,data,done,failed,false);}
    private void requestQuiet(String method,String path,JSONObject data,Result done,Runnable failed,boolean showError){if(api==null)return;AgentApi connection=api;io.execute(()->{try{Object value=connection.request(method,path,data);main.post(()->{if(!isDestroyed())try{done.done(value);}catch(Exception e){android.util.Log.e("POCKET_AGENT","done callback error",e);error(e);}});}catch(Exception e){android.util.Log.e("POCKET_AGENT","request error: "+method+" "+path,e);main.post(()->{if(!isDestroyed()){failed.run();if(showError)error(e);}});}});}
    void terminalInput(String id,JSONObject data){AgentApi connection=api;if(connection==null)return;inputs.execute(()->{try{connection.request("POST","/terminals/"+id+"/input",data);}catch(Exception e){android.util.Log.w("POCKET_AGENT","Terminal input unavailable; keeping the active shell view");}});}
    void error(Exception e){AgentSheet.message(this,"PockoBots",e.getMessage());}
    void openUrl(String url){try{Uri parsed=Uri.parse(url);if(!Arrays.asList("http","https").contains(parsed.getScheme()))throw new IllegalArgumentException("Use an HTTP or HTTPS link");
        Intent chromeIntent=new Intent(Intent.ACTION_VIEW,parsed);
        chromeIntent.setPackage("com.android.chrome");
        try{
            startActivity(chromeIntent);
        }catch(android.content.ActivityNotFoundException notChrome){
            startActivity(new Intent(Intent.ACTION_VIEW,parsed));
        }
    }catch(Exception e){error(e);}}
    private void showLoadingScreen(String subtitle){
        FrameLayout loading=new FrameLayout(this);
        loading.setBackgroundColor(AgentStyle.BACK);
        LinearLayout center=new LinearLayout(this);
        center.setOrientation(LinearLayout.VERTICAL);
        center.setGravity(Gravity.CENTER);
        center.setPadding(dp(32),dp(32),dp(32),dp(32));
        
        ImageView logo=new ImageView(this);
        logo.setImageResource(R.drawable.app_logo);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        center.addView(logo,new LinearLayout.LayoutParams(dp(96),dp(96)));
        
        TextView title=new TextView(this);
        title.setText("PockoBots");
        title.setTextColor(AgentStyle.TEXT);
        title.setTextSize(26);title.setLetterSpacing(-0.06f);
        title.setTypeface(AgentStyle.font(this),Typeface.BOLD);
        title.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tlp=new LinearLayout.LayoutParams(-2,-2);
        tlp.topMargin=dp(20);
        center.addView(title,tlp);
        
        TextView sub=new TextView(this);
        sub.setText(subtitle!=null&&!subtitle.isEmpty()?subtitle:"Starting your local bots...");
        sub.setTextColor(AgentStyle.MUTED);
        sub.setTextSize(14);sub.setLetterSpacing(-0.06f);
        sub.setTypeface(AgentStyle.font(this));
        sub.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams slp=new LinearLayout.LayoutParams(-2,-2);
        slp.topMargin=dp(6);
        slp.bottomMargin=dp(32);
        center.addView(sub,slp);
        

        loading.addView(center,new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER));
        setContentView(loading);
    }
    @Override public void onCreate(Bundle saved){
        // The owner picks any file: an image, a video, a recording, a PDF, a document, or a text file.
        filePicker=registerForActivityResult(new androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments(),this::addAttachments);
        assistantRole=registerForActivityResult(new androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult(),result->{});
        unknownSources=registerForActivityResult(new androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult(),result->{
            AppUpdater.ApkAsset queued=pendingInstallAsset;boolean mobileUse=pendingInstallMobileUse;
            pendingInstallAsset=null;pendingInstallMobileUse=false;
            if(queued==null)return;
            if(AppUpdater.canInstallPackages(this))downloadAndInstallApk(queued,mobileUse);
            else Toast.makeText(this,"Enable 'Allow from this source' for PockoBots, then tap install again.",Toast.LENGTH_LONG).show();
        });
        micPermission=registerForActivityResult(new androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),granted->{
            if(granted)startVoiceInput();else Toast.makeText(this,VoiceInput.MESSAGE_DENIED,Toast.LENGTH_LONG).show();
        });
        memoryImport=registerForActivityResult(new androidx.activity.result.contract.ActivityResultContracts.OpenDocument(),uri->{
            if(uri==null)return;
            try{
                String incoming;
                try(java.io.InputStream stream=getContentResolver().openInputStream(uri)){
                    incoming=readAll(stream);
                }
                EditText field=memoryField();
                if(field==null){Toast.makeText(this,"Open a bot first",Toast.LENGTH_SHORT).show();return;}
                String existing=field.getText().toString().trim(),extra=incoming.trim();
                if(extra.isEmpty()){Toast.makeText(this,"That file is empty",Toast.LENGTH_SHORT).show();return;}
                // An import adds to what is there; it never replaces it.
                int added=existing.contains(extra)?0:extra.length();
                if(added>0)field.setText(existing.isEmpty()?extra:existing+"\n\n"+extra);
                saveMemory(false);
                Toast.makeText(this,added==0?"That file is already in this memory":"Added "+added+" characters",Toast.LENGTH_SHORT).show();
            }catch(Exception error){Toast.makeText(this,"Couldn't read that file: "+error.getMessage(),Toast.LENGTH_LONG).show();}
        });
        memoryExport=registerForActivityResult(new androidx.activity.result.contract.ActivityResultContracts.CreateDocument("text/markdown"),uri->{
            if(uri==null)return;
            try{
                try(java.io.OutputStream stream=getContentResolver().openOutputStream(uri)){
                    if(stream==null)throw new java.io.IOException("no stream");
                    stream.write(memoryExportText.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                }
                Toast.makeText(this,"Memory written to the file",Toast.LENGTH_SHORT).show();
            }catch(Exception error){Toast.makeText(this,"Couldn't write that file: "+error.getMessage(),Toast.LENGTH_LONG).show();}
        });
        backupSave=registerForActivityResult(new androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/json"),uri->{
            if(uri==null)return;
            try{
                try(java.io.OutputStream stream=getContentResolver().openOutputStream(uri)){
                    if(stream==null)throw new java.io.IOException("no stream");
                    stream.write(backupText.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                }
                Toast.makeText(this,"Backup written to the file",Toast.LENGTH_SHORT).show();
            }catch(Exception error){Toast.makeText(this,"Couldn't write the backup: "+error.getMessage(),Toast.LENGTH_LONG).show();}
        });
        backupPick=registerForActivityResult(new androidx.activity.result.contract.ActivityResultContracts.OpenDocument(),uri->{
            if(uri==null)return;
            try{
                String body;
                try(java.io.InputStream stream=getContentResolver().openInputStream(uri)){
                    body=readAll(stream);
                }
                final JSONObject document=new JSONObject(body);
                new AlertDialog.Builder(this).setTitle("Restore this backup?").setMessage("It replaces the bots, memories and shared memory with what the file holds.")
                    .setPositiveButton("Restore",(dialog,which)->request("POST","/backup/restore",document,value->{refresh(true);Toast.makeText(this,((JSONObject)value).optString("message","Restored"),Toast.LENGTH_LONG).show();}))
                    .setNegativeButton("Cancel",null).show();
            }catch(Exception error){Toast.makeText(this,"Couldn't read that file: "+error.getMessage(),Toast.LENGTH_LONG).show();}
        });
        screenshot=registerForActivityResult(new androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult(),result->{
            if(ScreenshotPlan.afterConsent(result.getResultCode(),result.getData()!=null)!=ScreenshotPlan.CAPTURING){Toast.makeText(this,ScreenshotPlan.MESSAGE_DENIED,Toast.LENGTH_LONG).show();return;}
            ScreenCaptureService.startAndThen(this,()->ScreenGrabber.capture(this,result.getResultCode(),result.getData(),bitmap->{
                ScreenCaptureService.stop(this);
                if(bitmap==null){Toast.makeText(this,ScreenshotPlan.MESSAGE_FAILED,Toast.LENGTH_LONG).show();return;}
                io.execute(()->{
                    PendingAttachment picture;
                    try{picture=FileAttachments.fromBitmap(bitmap,"screenshot");}finally{bitmap.recycle();}
                    main.post(()->{
                        if(picture==null){Toast.makeText(this,ScreenshotPlan.MESSAGE_FAILED,Toast.LENGTH_LONG).show();return;}
                        pendingAttachments.add(picture);renderAttachmentChips();updateComposerAction();
                        Toast.makeText(this,"Screenshot attached",Toast.LENGTH_SHORT).show();
                    });
                });
            }));
        });
        cameraPhoto=registerForActivityResult(new androidx.activity.result.contract.ActivityResultContracts.TakePicturePreview(),bitmap->{
            if(bitmap==null)return;
            io.execute(()->{
                PendingAttachment picture;
                try{picture=FileAttachments.fromBitmap(bitmap,"photo");}finally{bitmap.recycle();}
                main.post(()->{
                    if(picture==null){Toast.makeText(this,"Couldn't attach photo",Toast.LENGTH_LONG).show();return;}
                    pendingAttachments.add(picture);renderAttachmentChips();updateComposerAction();
                    Toast.makeText(this,"Photo attached — tap Send to log it",Toast.LENGTH_SHORT).show();
                });
            });
        });
        super.onCreate(saved);androidx.core.view.WindowCompat.setDecorFitsSystemWindows(getWindow(),false);getWindow().setStatusBarColor(android.graphics.Color.TRANSPARENT);getWindow().setNavigationBarColor(android.graphics.Color.TRANSPARENT);if(Build.VERSION.SDK_INT>=29){getWindow().setNavigationBarContrastEnforced(false);getWindow().setStatusBarContrastEnforced(false);}AgentStyle.applyTheme(this);if(!AgentStyle.dark)setTheme(R.style.AppThemeLight);androidx.core.view.WindowInsetsControllerCompat bars=new androidx.core.view.WindowInsetsControllerCompat(getWindow(),getWindow().getDecorView());bars.setAppearanceLightStatusBars(!AgentStyle.dark);bars.setAppearanceLightNavigationBars(!AgentStyle.dark);workspace=new BotWorkspace(this);markdown=new ChatMarkdown(this);selected=getIntent().getStringExtra("botId");if(selected==null||!selected.matches("[0-9a-f-]{36}"))selected="";String launchSpace=getIntent().getStringExtra("spaceId");if(launchSpace!=null&&launchSpace.matches("[0-9a-f-]{36}")){selectedSpaceId=launchSpace;screen="Space";}if(saved!=null){selected=saved.getString("bot",selected);selectedSpaceId=saved.getString("spaceId",selectedSpaceId);screen=saved.getString("screen",screen);homeSearchQuery=saved.getString("homeSearch","");}if(!getSharedPreferences("bot-setup",0).getBoolean("seen-v2",false))screen="Settings";if(screen.equals("Setup"))screen="Settings";if(oauthReturn(getIntent())){selected="";selectedSpaceId="";screen="Marketplace";}
        // The assistant button opens the floating bot and not this screen, which is the last resort.
        if(saved==null&&Intent.ACTION_ASSIST.equals(getIntent().getAction())&&assistantOverlay()){finish();return;}
        askForAssistantRole();
        // One voice engine for the whole app, made once. It stays quiet until it is asked to speak.
        VoiceSpeaker.prepare(this);
        showLoadingScreen("Starting your local bots...");}
    @Override protected void onSaveInstanceState(Bundle out){out.putString("bot",selected);out.putString("spaceId",selectedSpaceId);out.putString("screen",screen);out.putString("homeSearch",homeSearchQuery);super.onSaveInstanceState(out);}
    @Override protected void onNewIntent(Intent intent){super.onNewIntent(intent);setIntent(intent);if(Intent.ACTION_ASSIST.equals(intent.getAction())&&assistantOverlay()){finish();return;}if(oauthReturn(intent)){selected="";selectedSpaceId="";screen="Marketplace";if(api!=null)showScreen("Marketplace");return;}String sid=intent.getStringExtra("spaceId");if(sid!=null&&sid.matches("[0-9a-f-]{36}")){if(api==null){selectedSpaceId=sid;screen="Space";}else openSpace(sid);return;}String id=intent.getStringExtra("botId");if(id!=null&&id.matches("[0-9a-f-]{36}")){if(api==null)selected=id;else open(id);}}
    @Override protected void onResume(){super.onResume();visible=true;foreground=true;if(BotLocationService.enabled(this)){if(BotLocationService.permitted(this))try{BotLocationService.enable(this);}catch(RuntimeException ignored){}else BotLocationService.disable(this);}getSharedPreferences("bot-runtime",0).edit().putBoolean("enabled",true).apply();startForegroundService(new Intent(this,RuntimeService.class).putExtra("botsEnabled",true));connect();}
    private void connect(){if(!visible)return;if(!RuntimeService.ready){showLoadingScreen(RuntimeService.status);main.postDelayed(this::connect,1000);return;}try{api=new AgentApi((String)new JSONTokener(Io.text(new File(getFilesDir(),"state/token.json"))).nextValue());refresh(true);
        // The subscriptions screen asks for the providers of every vendor, which takes a moment.
        // The list is asked for now, so the screen opens at once when it is opened.
        marketplaceRequest("GET","/providers",null,value->{},error->{});
        if(!updateCheckStarted&&AppUpdater.shouldAutoCheck(this)){updateCheckStarted=true;checkForUpdates(false);}
    }catch(Exception e){error(e);}}
    @Override protected void onPause(){saveDraft();visible=false;foreground=false;main.removeCallbacks(poll);workspace.stop();BotBrowserInstance.flushCookies();super.onPause();}
    @Override protected void onDestroy(){VoiceInput.release();VoiceSpeaker.stop();main.removeCallbacksAndMessages(null);workspace.stop();io.shutdownNow();inputs.shutdownNow();super.onDestroy();}
    private void saveDraft(){if(composer!=null)getSharedPreferences("bot-chats",0).edit().putString("draft-"+selected,composer.getText().toString()).apply();}
    private void refresh(boolean rebuild){if(!visible||api==null)return;if(polling){main.postDelayed(()->refresh(rebuild),100);return;}polling=true;String id=selected;String sid=selectedSpaceId;io.execute(()->{try{JSONObject next=api.get("/state");JSONObject nextSpace=sid.isEmpty()?null:api.get("/spaces/"+sid);JSONObject nextDetail=nextSpace!=null?nextSpace:(id.isEmpty()?null:api.get("/bots/"+id));main.post(()->{polling=false;if(!visible||!sid.equals(selectedSpaceId))return;if(sid.isEmpty()&&!id.equals(selected))return;state=next;if(nextSpace!=null){spaceDetail=nextSpace;selected=nextSpace.optString("botId",selected);detail=nextSpace;SpaceAppWidgetProvider.syncSpace(this,nextSpace);}else{detail=nextDetail;JSONObject bObj=nextDetail==null?null:nextDetail.optJSONObject("bot");String linkedSpace=bObj==null?"":bObj.optString("spaceId","");if(!linkedSpace.isEmpty()&&!isSpaceScreen()){openSpace(linkedSpace);return;}}if(!next.optBoolean("botEngineEnabled"))request("PUT","/bots/engine",json("enabled",true),v->{});String changed=(nextSpace!=null?nextSpace.toString():(id.isEmpty()?next.optJSONArray("bots"):nextDetail).toString())+next.optJSONArray("groups")+next.optJSONArray("spaces");if(rebuild||body==null){shell();signature="";}if(!signature.equals(changed)){signature=changed;if(screen.equals("Chat")){if(selected.isEmpty())inbox();else renderThread();}else if(screen.equals("Spaces")){renderSpacesGallery();}else if(isSpaceScreen()){if(spaceCanvas!=null&&spaceDetail!=null)spaceCanvas.bind(spaceDetail);renderThread();}}main.postDelayed(poll,1000);});}catch(Exception e){main.post(()->{polling=false;if(visible){main.postDelayed(poll,2000);if(rebuild)error(e);}});}});}
    private void toggleFloatingBot(){
        // The toggle sits in the bot list too, where no chat is open. The bot the owner used last is
        // the one the pill shows, so the toggle works from the list and from a chat.
        String target=selected.isEmpty()?MobileOverlayService.preferredBot(this):selected;
        if(!Settings.canDrawOverlays(this)){Toast.makeText(this,"Allow display over other apps, then choose Floating bot again.",Toast.LENGTH_LONG).show();startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,Uri.parse("package:"+getPackageName())));return;}
        if(target==null||!target.matches("[0-9a-f-]{36}")){Toast.makeText(this,"Open a bot once, then Floating bot shows it over other apps.",Toast.LENGTH_LONG).show();return;}
        boolean pinned=MobileOverlayService.pinnedFor(target);startForegroundService(pinned?new Intent(this,MobileOverlayService.class).setAction("close"):new Intent(this,MobileOverlayService.class).putExtra("botId",target).putExtra("expand",true));
        Toast.makeText(this,pinned?"Floating bot dismissed":"Your bot stays available over other apps",Toast.LENGTH_SHORT).show();
    }
    /**
     * Opens the floating bot for the Android voice-assistant button.
     *
     * The floating bot is what an assistant ask should show, so it opens first. Without the overlay
     * permission there is nowhere to show it: the permission is asked for and the app opens, which
     * is the last resort.
     */
    private boolean assistantOverlay(){
        if(!Settings.canDrawOverlays(this)){
            Toast.makeText(this,"Allow display over other apps to use the floating assistant, then press the assistant button again.",Toast.LENGTH_LONG).show();
            try{startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,Uri.parse("package:"+getPackageName())));}catch(ActivityNotFoundException ignored){}
            return false;
        }
        String target=MobileOverlayService.preferredBot(this);
        if(target==null||!target.matches("[0-9a-f-]{36}")){Toast.makeText(this,"Open a bot once, then the assistant button shows it over other apps.",Toast.LENGTH_LONG).show();return false;}
        try{startForegroundService(new Intent(this,MobileOverlayService.class).putExtra("botId",target).putExtra("expand",true));}catch(RuntimeException error){return false;}
        return true;
    }
    /**
     * Asks once, after this update, whether PockoBots becomes the default voice assistant.
     *
     * Android shows the owner its own dialog, and the owner can dismiss it. The question is asked
     * one time only, and Settings keeps the same choice for anyone who changes their mind.
     */
    private void askForAssistantRole(){
        if(Build.VERSION.SDK_INT<29||assistantRole==null)return;
        android.content.SharedPreferences setup=getSharedPreferences("bot-setup",0);
        if(setup.getBoolean("asked-assistant",false))return;
        try{
            android.app.role.RoleManager roles=getSystemService(android.app.role.RoleManager.class);
            if(roles==null||!roles.isRoleAvailable(android.app.role.RoleManager.ROLE_ASSISTANT)||roles.isRoleHeld(android.app.role.RoleManager.ROLE_ASSISTANT)){setup.edit().putBoolean("asked-assistant",true).apply();return;}
            // The flag is saved first, so a dismissed dialog is not asked again.
            setup.edit().putBoolean("asked-assistant",true).apply();
            assistantRole.launch(roles.createRequestRoleIntent(android.app.role.RoleManager.ROLE_ASSISTANT));
        }catch(Exception error){setup.edit().putBoolean("asked-assistant",true).apply();}
    }
    /** The models the providers already know, plus the app's default. */
    private interface ModelPicked{void pick(String model);}
    private void pickModel(ModelPicked done){
        marketplaceRequest("GET","/providers",null,value->{
            java.util.ArrayList<String> ids=new java.util.ArrayList<>(),names=new java.util.ArrayList<>();
            ids.add("");names.add("Default (the app's model)");
            if(value instanceof JSONArray){
                JSONArray list=(JSONArray)value;
                for(int i=0;i<list.length();i++){
                    JSONObject provider=list.optJSONObject(i);if(provider==null)continue;
                    JSONArray models=provider.optJSONArray("models");if(models==null)continue;
                    for(int j=0;j<models.length();j++){
                        JSONObject model=models.optJSONObject(j);if(model==null)continue;
                        String id=model.optString("id");if(id.isEmpty())continue;
                        ids.add(id);names.add(provider.optString("name","Provider")+" \u00b7 "+model.optString("name",id));
                    }
                }
            }
            new AlertDialog.Builder(this).setTitle("Model").setItems(names.toArray(new String[0]),(dialog,which)->done.pick(ids.get(which))).show();
        },error->Toast.makeText(this,"Couldn't list the models",Toast.LENGTH_SHORT).show());
    }
    /** The Memory screen: this bot's own notes, and the memory all bots share. */
    void memoryPage(LinearLayout content){
        content.setPadding(dp(4),dp(6),dp(4),dp(16));
        JSONObject bot=detail==null?null:detail.optJSONObject("bot");
        content.addView(text("Your bot's memory",15));
        privateMemoryField=memoryEditor(content,bot==null?"":bot.optString("memory",""),"private");
        content.addView(text("Shared memory",15));
        boolean isolated=bot!=null&&bot.optBoolean("isolatedMemory",false);
        if(isolated){
            sharedMemoryField=null;
            content.addView(muted("Shared memory is off for this bot. Turn it on in the bot's edit screen.",12));
        }else{
            sharedMemoryField=memoryEditor(content,state==null?"":state.optString("sharedMemory",""),"shared");
        }
    }
    private EditText memoryEditor(LinearLayout content,String value,String target){
        EditText editor=new EditText(this);
        editor.setText(value);editor.setMinLines(3);editor.setMaxLines(10);editor.setGravity(Gravity.TOP);editor.setTextSize(13);
        editor.setHint(target.equals("shared")?"What every bot should remember":"What this bot should remember");
        editor.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        content.addView(editor,new LinearLayout.LayoutParams(-1,-2));
        LinearLayout actions=row();
        actions.addView(memoryButton("Save",()->{if(target.equals(memoryTarget))memoryTarget=target;memoryTarget=target;saveMemory(true);}));
        actions.addView(memoryButton("Clear",()->{new AlertDialog.Builder(this).setTitle("Clear this memory?").setPositiveButton("Clear",(dialog,which)->{editor.setText("");memoryTarget=target;saveMemory(false);}).setNegativeButton("Cancel",null).show();}));
        actions.addView(memoryButton("Import",()->{memoryTarget=target;memoryImport.launch(new String[]{"text/plain","text/markdown","text/*"});}));
        actions.addView(memoryButton("Export",()->{memoryTarget=target;memoryExportText=editor.getText().toString();memoryExport.launch("pocko-memory.md");}));
        content.addView(actions,new LinearLayout.LayoutParams(-1,-2));
        return editor;
    }
    private TextView memoryButton(String label,Runnable action){
        TextView button=text(label,13);button.setPadding(dp(12),dp(8),dp(12),dp(8));
        button.setTypeface(AgentStyle.font(this),Typeface.BOLD);button.setTextColor(AgentStyle.BLUE);
        button.setBackground(AgentStyle.surface(this,AgentStyle.PANEL,14,false));
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(dp(0),-2,1f);params.rightMargin=dp(6);button.setLayoutParams(params);
        button.setOnClickListener(v->action.run());return button;
    }
    private EditText memoryField(){return memoryTarget.equals("shared")?sharedMemoryField:privateMemoryField;}
    private void saveMemory(boolean tell){
        EditText field=memoryField();if(field==null){Toast.makeText(this,"Open a bot first",Toast.LENGTH_SHORT).show();return;}
        String text=field.getText().toString();
        if(memoryTarget.equals("shared")){
            request("PUT","/memory/shared",json("text",text),saved->{state.put("sharedMemory",((JSONObject)saved).optString("text"));if(tell)Toast.makeText(this,"Shared memory saved",Toast.LENGTH_SHORT).show();});
        }else{
            if(selected.isEmpty()){Toast.makeText(this,"Open a bot to change its own memory",Toast.LENGTH_SHORT).show();return;}
            request("PUT","/bots/"+selected+"/memory",json("text",text),saved->{refresh(false);if(tell)Toast.makeText(this,"Bot memory saved",Toast.LENGTH_SHORT).show();});
        }
    }
    /** Reads a stream as UTF-8 text up to 10 MB, on every Android version this app supports. */
    private static String readAll(java.io.InputStream stream)throws java.io.IOException{
        if(stream==null)return "";
        java.io.ByteArrayOutputStream out=new java.io.ByteArrayOutputStream();
        byte[] buffer=new byte[8192];int count,total=0;
        while((count=stream.read(buffer))!=-1){
            total+=count;
            if(total>10*1024*1024)throw new java.io.IOException("File is larger than 10 MB");
            out.write(buffer,0,count);
        }
        return new String(out.toByteArray(),java.nio.charset.StandardCharsets.UTF_8);
    }
    /** One JSON file with the bots, the settings and the memories. */
    void exportBackup(){
        requestQuiet("GET","/backup",null,value->{
            backupText=String.valueOf(value);
            backupSave.launch("pockobots-backup.json");
        },()->Toast.makeText(this,"Couldn't prepare the backup",Toast.LENGTH_LONG).show(),true);
    }
    /** Restores a backup file after the owner confirms it. */
    void importBackup(){
        if(backupPick!=null)backupPick.launch(new String[]{"application/json","text/plain","*/*"});
    }
    /** The turns the app stopped, offered again with what they already did. */
    private void showCheckpoints(){
        if(thread==null||selected.isEmpty())return;
        requestQuiet("GET","/checkpoints",null,value->{
            if(!(value instanceof JSONArray)||thread==null)return;
            JSONArray list=(JSONArray)value;
            java.util.HashSet<String> dismissed=new java.util.HashSet<>(getSharedPreferences("bot-setup",0).getStringSet("dismissed-checkpoints",new java.util.HashSet<>()));
            for(int i=0;i<list.length();i++){
                JSONObject checkpoint=list.optJSONObject(i);if(checkpoint==null)continue;
                if(!selected.equals(checkpoint.optString("botId")))continue;
                String id=checkpoint.optString("id");if(id.isEmpty()||dismissed.contains(id))continue;
                String text=checkpoint.optString("text","").trim();
                LinearLayout card=column();card.setPadding(dp(14),dp(12),dp(14),dp(12));
                card.setBackground(AgentStyle.surface(this,AgentStyle.PANEL,18,true));
                TextView title=text("Interrupted: "+(text.length()>60?text.substring(0,60)+"\u2026":text),13);title.setTextColor(AgentStyle.TEXT);card.addView(title);
                LinearLayout actions=row();
                TextView resume=memoryButton("Resume",()->requestQuiet("POST","/checkpoints/"+id+"/resume",null,v->refresh(true),()->Toast.makeText(this,"Couldn't resume this turn",Toast.LENGTH_LONG).show(),true));
                TextView dismiss=memoryButton("Dismiss",()->{
                    java.util.HashSet<String> next=new java.util.HashSet<>(getSharedPreferences("bot-setup",0).getStringSet("dismissed-checkpoints",new java.util.HashSet<>()));
                    next.add(id);getSharedPreferences("bot-setup",0).edit().putStringSet("dismissed-checkpoints",next).apply();refresh(true);
                });
                actions.addView(resume);actions.addView(dismiss);card.addView(actions);
                thread.addView(card,new LinearLayout.LayoutParams(-1,-2));
            }
        },()->{},false);
    }
    /** One explanation of battery optimization, before the first turn, and never again. */
    private void askBatteryOnce(){
        android.content.SharedPreferences setup=getSharedPreferences("bot-setup",0);
        if(setup.getBoolean("battery-asked",false))return;
        android.os.PowerManager power=getSystemService(android.os.PowerManager.class);
        if(power==null||power.isIgnoringBatteryOptimizations(getPackageName())){setup.edit().putBoolean("battery-asked",true).apply();return;}
        setup.edit().putBoolean("battery-asked",true).apply();
        new AlertDialog.Builder(this).setTitle("Keep bots working in the background")
            .setMessage("Android can stop a long task when the screen is off. Allow PockoBots to ignore battery optimization so a bot can finish its work.")
            .setPositiveButton("Open settings",(dialog,which)->{try{startActivity(new Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));}catch(Exception ignored){}})
            .setNegativeButton("Not now",null).show();
    }
    /** The microphone button: asks for the microphone once, then listens for one message. */
    void askVoiceInput(){
        if(checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)==android.content.pm.PackageManager.PERMISSION_GRANTED){startVoiceInput();return;}
        if(micPermission!=null)micPermission.launch(android.Manifest.permission.RECORD_AUDIO);
    }
    private void startVoiceInput(){
        if(!VoiceInput.available(this)){Toast.makeText(this,VoiceInput.MESSAGE_UNAVAILABLE,Toast.LENGTH_LONG).show();return;}
        Toast.makeText(this,"Listening\u2026",Toast.LENGTH_SHORT).show();
        VoiceInput.listen(this,VoicePlan.recognizerLanguage(java.util.Locale.getDefault().getLanguage()),(text,error)->{
            if(text==null){Toast.makeText(this,error==null?VoiceInput.MESSAGE_NOT_HEARD:error,Toast.LENGTH_LONG).show();return;}
            if(composer==null)return;
            composer.setText(text);composer.setSelection(text.length());
            // The owner still presses send; the reply to this turn is spoken.
            voiceTurn=true;
        });
    }
    /** The Voice section of Settings: language, rate and mute. */
    void askVoiceSettings(){
        android.content.SharedPreferences prefs=getSharedPreferences(VoiceSpeaker.PREFS,0);
        LinearLayout form=column();form.setPadding(dp(16),dp(8),dp(16),0);
        CheckBox mute=new CheckBox(this);mute.setText("Mute the voice");mute.setTextColor(AgentStyle.TEXT);mute.setChecked(prefs.getBoolean(VoiceSpeaker.KEY_MUTE,false));form.addView(mute);
        TextView languageLabel=text("Language",13);form.addView(languageLabel);
        String[] codes={VoicePlan.AUTOMATIC,VoicePlan.ARABIC,VoicePlan.ENGLISH,VoicePlan.FRENCH};
        String[] names={"Automatic (follow the text)","Arabic","English","French"};
        String current=prefs.getString(VoiceSpeaker.KEY_LANGUAGE,VoicePlan.AUTOMATIC);
        android.widget.RadioGroup group=new android.widget.RadioGroup(this);
        for(int i=0;i<codes.length;i++){android.widget.RadioButton choice=new android.widget.RadioButton(this);choice.setId(i+1);choice.setText(names[i]);choice.setTextColor(AgentStyle.TEXT);choice.setChecked(codes[i].equals(current));group.addView(choice);}
        form.addView(group);
        EditText rate=field(form,"Speech rate (0.5 to 2.0)",String.format(java.util.Locale.US,"%.1f",prefs.getFloat(VoiceSpeaker.KEY_RATE,1f)),false);
        TextView hint=muted("The voice uses the phone's own offline voices. A missing voice is named when it is needed.",12);hint.setPadding(dp(2),0,dp(2),dp(6));form.addView(hint);
        new AlertDialog.Builder(this).setTitle("Voice").setView(form).setPositiveButton("Save",(dialog,which)->{
            float value=1f;try{value=Float.parseFloat(rate.getText().toString().trim());}catch(Exception ignored){}
            int chosen=group.getCheckedRadioButtonId();
            String code=chosen>=1&&chosen<=codes.length?codes[chosen-1]:VoicePlan.AUTOMATIC;
            prefs.edit().putBoolean(VoiceSpeaker.KEY_MUTE,mute.isChecked()).putString(VoiceSpeaker.KEY_LANGUAGE,code).putFloat(VoiceSpeaker.KEY_RATE,VoicePlan.speechRate(value)).apply();
            Toast.makeText(this,"Voice settings saved",Toast.LENGTH_SHORT).show();
        }).setNegativeButton("Cancel",null).show();
    }
    /** Asks the owner to allow one picture of the screen, then attaches it to the next message. */
    void takeScreenshot(){
        if(screenshot==null)return;
        try{screenshot.launch(ScreenGrabber.requestIntent(this));}
        catch(Exception error){Toast.makeText(this,"This phone does not allow screenshots",Toast.LENGTH_LONG).show();}
    }
    /** Optional name or title bots use to address the owner. */
    void askOwnerName(){
        JSONObject settings=state==null?null:state.optJSONObject("settings");
        String current=settings==null?"":settings.optString("addressAs","");
        LinearLayout form=column();form.setPadding(dp(16),dp(8),dp(16),0);
        EditText input=field(form,"Preferred name (optional)",current,false);
        TextView hint=muted("Leave blank for default neutral address, or enter a name or title you want bots to use.",12);
        hint.setPadding(dp(2),0,dp(2),dp(6));form.addView(hint);
        new AlertDialog.Builder(this).setTitle("Your name").setView(form).setPositiveButton("Save",(dialog,which)->{
            String chosen=input.getText().toString().trim();
            request("PUT","/settings",json("addressAs",chosen),saved->{state.put("settings",saved);refresh(false);Toast.makeText(this,chosen.isEmpty()?"Cleared preferred name":"Saved: "+chosen,Toast.LENGTH_SHORT).show();});
        }).setNegativeButton("Cancel",null).show();
    }
    private void chatOptions(View anchor){
        if(detail==null||detail.optJSONObject("bot")==null)return;JSONObject bot=detail.optJSONObject("bot");String botId=selected;
        LinearLayout menu=column();menu.setPadding(dp(10),dp(10),dp(10),dp(10));
        View glass=GlassControls.wrap(menu,22f,false);menu.setLayoutParams(new FrameLayout.LayoutParams(-1,-2));GlassControls.bindPopup(glass,this);
        PopupWindow popup=new PopupWindow(glass,dp(280),-2,true);popup.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));popup.setOutsideTouchable(true);popup.setElevation(dp(8));
        TextView summarise=text("Summarize now",14);summarise.setPadding(dp(10),dp(14),dp(10),dp(14));menu.addView(summarise);
        summarise.setOnClickListener(v->{popup.dismiss();requestQuiet("POST","/bots/"+botId+"/summarize",null,value->{refresh(false);Toast.makeText(this,"The conversation is summarized",Toast.LENGTH_SHORT).show();},()->Toast.makeText(this,"Couldn't summarize this conversation",Toast.LENGTH_LONG).show(),true);});
        TextView memory=text("Memory",14);memory.setPadding(dp(10),dp(14),dp(10),dp(14));menu.addView(memory);memory.setOnClickListener(v->{popup.dismiss();showScreen("Memory");});
        TextView floating=text(MobileOverlayService.pinnedFor(selected)?"Dismiss floating bot":"Floating bot",14);floating.setPadding(dp(10),dp(14),dp(10),dp(14));menu.addView(floating);floating.setOnClickListener(v->{popup.dismiss();toggleFloatingBot();});
        View divider=new View(this);divider.setBackgroundColor(AgentStyle.BORDER);menu.addView(divider,new LinearLayout.LayoutParams(-1,dp(1)));
        JSONObject settings=state.optJSONObject("settings");String currentProvider=settings==null?"byok":settings.optString("executionProvider","byok"),currentModel=settings==null?"default":settings.optString("providerModel","default");
        // The state carries the names the provider and the model are shown by, so the menu never has
        // to show a raw identifier while it waits for the provider list.
        JSONObject selection=state.optJSONObject("selection");String providerTitle=selection==null?"":selection.optString("providerName"),modelTitle=selection==null?"":selection.optString("modelName");
        LinearLayout providerChoices=column();providerChoices.setVisibility(View.GONE);
        LinearLayout providerRow=row();providerRow.setPadding(dp(10),dp(12),dp(10),dp(12));
        TextView providerLabel=text("Provider:",14);providerLabel.setPadding(0,0,dp(8),0);providerRow.addView(providerLabel);
        ImageView providerMark=new ImageView(this);providerMark.setColorFilter(AgentStyle.MUTED);providerMark.setImageResource(MarketplaceIcons.provider(currentProvider));providerRow.addView(providerMark,new LinearLayout.LayoutParams(dp(19),dp(19)));
        TextView providerName=text(currentProvider.equals("byok")?"your own key":(providerTitle.isEmpty()?currentProvider:providerTitle)+"  \u2304",14);providerName.setPadding(dp(6),0,dp(0),0);providerRow.addView(providerName,new LinearLayout.LayoutParams(0,-2,1));
        menu.addView(providerRow);menu.addView(providerChoices);
        LinearLayout modelChoices=column();modelChoices.setVisibility(View.GONE);
        LinearLayout modelRow=row();modelRow.setPadding(dp(10),dp(12),dp(10),dp(12));
        TextView modelLabel=text("Model:",14);modelLabel.setPadding(0,0,dp(8),0);modelRow.addView(modelLabel);
        TextView modelName=text((modelTitle.isEmpty()?currentModel:modelTitle)+"  \u2304",14);modelName.setPadding(dp(6),0,dp(0),0);modelName.setSingleLine(true);modelName.setEllipsize(android.text.TextUtils.TruncateAt.END);modelRow.addView(modelName,new LinearLayout.LayoutParams(0,-2,1));
        menu.addView(modelRow);menu.addView(modelChoices);
        View divider2=new View(this);divider2.setBackgroundColor(AgentStyle.BORDER);menu.addView(divider2,new LinearLayout.LayoutParams(-1,dp(1)));
        String current=bot.optString("effort","high");TextView effort=text("Effort: "+current+"  \u2304",14);effort.setPadding(dp(10),dp(14),dp(10),dp(14));menu.addView(effort);
        LinearLayout choices=column();choices.setVisibility(View.GONE);menu.addView(choices);String[] levels={"low","medium","high","xhigh","max"},labels={"Low","Medium","High","Extra high","Max"};
        for(int i=0;i<levels.length;i++){String level=levels[i];TextView item=text(labels[i]+(level.equals(current)?"  \u2713":""),14);item.setPadding(dp(14),dp(10),dp(14),dp(10));item.setTextColor(level.equals(current)?AgentStyle.BLUE:AgentStyle.TEXT);choices.addView(item);item.setOnClickListener(v->{popup.dismiss();request("PUT","/bots/"+botId,json("effort",level),value->{if(selected.equals(botId)){detail.put("bot",value);refresh(false);}Toast.makeText(this,"Effort saved for new tasks",Toast.LENGTH_SHORT).show();});});}
        TextView hint=muted("New tasks; model/provider support varies.",10);hint.setPadding(dp(10),dp(2),dp(10),dp(8));menu.addView(hint);
        effort.setOnClickListener(v->{choices.setVisibility(choices.getVisibility()==View.VISIBLE?View.GONE:View.VISIBLE);popup.update(dp(280),-2);});
        providerRow.setOnClickListener(v->{providerChoices.setVisibility(providerChoices.getVisibility()==View.VISIBLE?View.GONE:View.VISIBLE);modelChoices.setVisibility(View.GONE);popup.update(dp(280),-2);});
        modelRow.setOnClickListener(v->{modelChoices.setVisibility(modelChoices.getVisibility()==View.VISIBLE?View.GONE:View.VISIBLE);providerChoices.setVisibility(View.GONE);popup.update(dp(280),-2);});
        popup.showAsDropDown(anchor,0,dp(8),Gravity.END);
        // The lists are asked for while the menu opens, so a tap on one of the rows shows what is
        // in it right away instead of waiting for a round trip.
        fillProviderChoices(providerChoices,popup,currentProvider,providerMark,providerName);
        fillModelChoices(modelChoices,popup,currentProvider,currentModel,modelTitle,modelName);
    }
    /** The provider list of the chat menu. It is asked for once and kept until it changes. */
    private void fillProviderChoices(LinearLayout choices,PopupWindow popup,String currentProvider,ImageView mark,TextView title){
        JSONArray providers=providerList;
        if(providers==null){
            marketplaceRequest("GET","/providers",null,value->{if(!(value instanceof JSONArray))return;providerList=(JSONArray)value;fillProviderChoices(choices,popup,currentProvider,mark,title);},error->{});
            return;
        }
        choices.removeAllViews();
        // Your own key is a provider too: the one connection you made yourself.
        boolean byokActive=currentProvider.equals("byok");
        LinearLayout byokRow=row();byokRow.setPadding(dp(6),dp(6),dp(6),dp(6));ImageView byokMark=new ImageView(this);byokMark.setImageResource(MarketplaceIcons.provider("byok"));byokMark.setColorFilter(byokActive?AgentStyle.BLUE:AgentStyle.MUTED);byokRow.addView(byokMark,new LinearLayout.LayoutParams(dp(20),dp(20)));
        TextView byokLabel=text("Your own key"+(byokActive?"  ✓":""),14);byokLabel.setPadding(dp(10),0,dp(0),0);byokLabel.setTextColor(byokActive?AgentStyle.BLUE:AgentStyle.TEXT);byokRow.addView(byokLabel,new LinearLayout.LayoutParams(0,-2,1));
        LinearLayout.LayoutParams byokParams=new LinearLayout.LayoutParams(-1,-2);byokParams.setMargins(dp(4),dp(2),0,dp(2));choices.addView(byokRow,byokParams);
        byokRow.setOnClickListener(v->{popup.dismiss();requestQuiet("PUT","/settings",json("executionProvider","byok"),saved->{state.put("settings",saved);providerList=null;modelCatalogue=null;refresh(false);Toast.makeText(this,"Your own key is now the model",Toast.LENGTH_SHORT).show();},()->Toast.makeText(this,"Couldn't change the provider",Toast.LENGTH_SHORT).show());});
        for(int i=0;i<providers.length();i++){JSONObject entry=providers.optJSONObject(i);String id=entry.optString("id");if(!entry.optBoolean("supported"))continue;boolean active=id.equals(currentProvider),installed=entry.optBoolean("installed");
            LinearLayout row=row();row.setPadding(dp(6),dp(6),dp(6),dp(6));ImageView rowMark=new ImageView(this);rowMark.setImageResource(MarketplaceIcons.provider(id));rowMark.setColorFilter(active?AgentStyle.BLUE:AgentStyle.MUTED);row.addView(rowMark,new LinearLayout.LayoutParams(dp(20),dp(20)));
            TextView label=text(entry.optString("name")+(installed?"":"  · not installed")+(active?"  ✓":""),14);label.setPadding(dp(10),0,dp(0),0);label.setTextColor(active?AgentStyle.BLUE:installed?AgentStyle.TEXT:AgentStyle.MUTED);row.addView(label,new LinearLayout.LayoutParams(0,-2,1));
            LinearLayout.LayoutParams rowParams=new LinearLayout.LayoutParams(-1,-2);rowParams.setMargins(dp(4),dp(2),0,dp(2));choices.addView(row,rowParams);row.setOnClickListener(v->{popup.dismiss();requestQuiet("PUT","/settings",json("executionProvider",id,"providerModel","default"),saved->{state.put("settings",saved);providerList=null;modelCatalogue=null;refresh(false);Toast.makeText(this,"Provider set to "+entry.optString("name"),Toast.LENGTH_SHORT).show();},()->Toast.makeText(this,"Couldn't change the provider",Toast.LENGTH_SHORT).show());});
            if(active){mark.setImageResource(MarketplaceIcons.provider(id));mark.setVisibility(View.VISIBLE);title.setText(entry.optString("name")+"  ⌄");}}
        choices.setPadding(dp(4),dp(2),0,dp(4));popup.update(dp(280),-2);
    }
    /** The model list of the chat menu, asked of the same place the subscriptions screen asks. */
    private void fillModelChoices(LinearLayout choices,PopupWindow popup,String currentProvider,String currentModel,String modelTitle,TextView title){
        if(currentProvider.equals("byok")){title.setText(modelTitle.isEmpty()?"Your own key  ⌄":modelTitle+"  ⌄");choices.removeAllViews();TextView hint=muted("Your own key's model is set in Settings",12);hint.setPadding(dp(10),dp(8),dp(6),dp(8));choices.addView(hint);choices.setPadding(dp(4),dp(2),0,dp(4));popup.update(dp(280),-2);return;}
        JSONObject catalogue=modelCatalogue;
        if(catalogue==null||!currentProvider.equals(modelCatalogueProvider)){
            marketplaceRequest("GET","/providers/"+currentProvider+"/models",null,value->{if(!(value instanceof JSONObject))return;modelCatalogue=(JSONObject)value;modelCatalogueProvider=currentProvider;fillModelChoices(choices,popup,currentProvider,currentModel,modelTitle,title);},error->{});
            return;
        }
        choices.removeAllViews();JSONArray models=catalogue.optJSONArray("models");String modelText=modelTitle.isEmpty()?currentModel:modelTitle;
        if(models!=null)for(int j=0;j<models.length();j++){JSONObject model=models.optJSONObject(j);String modelId=model.optString("id");boolean modelActive=modelId.equals(currentModel);if(modelActive)modelText=model.optString("name",modelId);
            TextView modelItem=text(model.optString("name",modelId)+(modelActive?"  ✓":""),14);modelItem.setPadding(dp(10),dp(8),dp(6),dp(8));modelItem.setTextColor(modelActive?AgentStyle.BLUE:AgentStyle.TEXT);
            LinearLayout.LayoutParams modelParams=new LinearLayout.LayoutParams(-1,-2);modelParams.setMargins(dp(4),dp(2),0,dp(2));choices.addView(modelItem,modelParams);modelItem.setOnClickListener(v->{popup.dismiss();requestQuiet("PUT","/settings",json("providerModel",modelId),saved->{state.put("settings",saved);refresh(false);Toast.makeText(this,"Model set to "+model.optString("name",modelId),Toast.LENGTH_SHORT).show();},()->Toast.makeText(this,"Couldn't change the model",Toast.LENGTH_SHORT).show());});}
        title.setText(modelText+"  ⌄");choices.setPadding(dp(4),dp(2),0,dp(4));popup.update(dp(280),-2);
    }
    private boolean isSpaceScreen(){return screen.equals("Space")||screen.equals("SpaceWidget");}
    private boolean isChatLikeScreen(){return screen.equals("Chat")||isSpaceScreen();}
    private void takeCameraPhoto(){try{cameraPhoto.launch(null);}catch(Exception e){Toast.makeText(this,"Camera unavailable — picking from gallery instead",Toast.LENGTH_SHORT).show();pickFiles();}}
    private void open(String id){animatePage=false;int epoch=++navigationEpoch;if(spaceCanvas!=null){spaceCanvas.destroyWebView();spaceCanvas=null;}selectedSpaceId="";spaceDetail=null;main.postDelayed(()->{if(epoch==navigationEpoch&&detail==null&&!selected.isEmpty()&&root!=null){LoadingSkeleton placeholder=new LoadingSkeleton(this,"chat",6);placeholder.setBackgroundColor(AgentStyle.BACK);root.addView(placeholder,new FrameLayout.LayoutParams(-1,-1));}},160);        workspace.resetDirectory();saveDraft();follow=true;replyQuote="";selected=id;if(!id.isEmpty())getSharedPreferences("bot-chats",0).edit().putString("last-bot",id).apply();screen="Chat";draft=getSharedPreferences("bot-chats",0).getString("draft-"+id,"");detail=null;signature="";composer=null;workspace.stop();main.removeCallbacks(poll);refresh(true);}
    private void openSpace(String spaceId){
        animatePage=false;navigationEpoch++;
        if(spaceCanvas!=null){spaceCanvas.destroyWebView();spaceCanvas=null;}
        workspace.resetDirectory();saveDraft();follow=true;replyQuote="";
        selectedSpaceId=spaceId;spaceDetail=null;detail=null;signature="";composer=null;
        screen="Space";spaceSplitMode=0;
        workspace.stop();main.removeCallbacks(poll);refresh(true);
    }
    private void createSpaceDialog(String starterId){
        if(starterId!=null&&!starterId.isEmpty()&&!starterId.equals("blank")){
            request("POST","/spaces",json("starter",starterId,"autoRunStarter",true),value->{
                String id=((JSONObject)value).optString("id");
                if(!id.isEmpty())openSpace(id);
            });
            return;
        }
        AgentSheet sheet=new AgentSheet(this,"Create a Space");
        LinearLayout form=sheet.content;
        form.addView(muted("A Space is a live mini-app + widget you build and control by chatting.",12));
        EditText name=field(form,"Space name","",false);
        name.setHint("e.g. Calorie Tracker, Namaz Times, Cut Countdown");
        EditText prompt=field(form,"What should it do? (optional — or describe in chat)","",false);
        prompt.setHint("e.g. Track my daily calories from meal photos & add a home widget");
        sheet.action("Create Space",()->{
            String n=name.getText().toString().trim();
            String p=prompt.getText().toString().trim();
            sheet.dialog.dismiss();
            JSONObject body=json("name",n.isEmpty()?"New Space":n,"starter","blank");
            if(!p.isEmpty()){try{body.put("prompt",p);}catch(Exception ignored){}}
            request("POST","/spaces",body,value->{
                String id=((JSONObject)value).optString("id");
                if(!id.isEmpty())openSpace(id);
            });
        },true);
        sheet.action("Cancel",sheet.dialog::dismiss,false);
        sheet.show();
    }
    private void deleteSpaceConfirm(String spaceId){
        new AlertDialog.Builder(this).setTitle("Delete Space?").setMessage("This removes the Space, its app, widget, and chat history.")
            .setPositiveButton("Delete",(d,w)->request("DELETE","/spaces/"+spaceId,json(),v->{
                if(spaceId.equals(selectedSpaceId)){selectedSpaceId="";spaceDetail=null;selected="";detail=null;showScreen("Spaces");}
                else refresh(false);
            })).setNegativeButton("Cancel",null).show();
    }
    private void renderSpacesGallery(){
        if(body==null||!screen.equals("Spaces"))return;
        body.removeAllViews();
        body.addView(ModernSpaces.createGallery(
            this,
            state.optJSONArray("spaces"),
            AgentStyle.dark,
            ()->createSpaceDialog("blank"),
            this::createSpaceDialog,
            this::openSpace,
            this::deleteSpaceConfirm
        ),new LinearLayout.LayoutParams(-1,-1));
    }
    private void spaceOptions(View anchor){
        if(spaceDetail==null)return;
        String sid=selectedSpaceId;
        LinearLayout menu=column();menu.setPadding(dp(10),dp(10),dp(10),dp(10));
        View glass=GlassControls.wrap(menu,22f,false);menu.setLayoutParams(new FrameLayout.LayoutParams(-1,-2));GlassControls.bindPopup(glass,this);
        PopupWindow popup=new PopupWindow(glass,dp(260),-2,true);popup.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));popup.setOutsideTouchable(true);popup.setElevation(dp(8));
        TextView pin=text("Pin widget to Home Screen",14);pin.setPadding(dp(10),dp(13),dp(10),dp(13));menu.addView(pin);
        pin.setOnClickListener(v->{popup.dismiss();SpaceAppWidgetProvider.requestPin(this,spaceDetail);});
        TextView rename=text("Rename Space",14);rename.setPadding(dp(10),dp(13),dp(10),dp(13));menu.addView(rename);
        rename.setOnClickListener(v->{
            popup.dismiss();
            AgentSheet sheet=new AgentSheet(this,"Rename Space");
            EditText name=field(sheet.content,"Space name",spaceDetail.optString("name","Space"),false);
            EditText icon=field(sheet.content,"Emoji icon",spaceDetail.optString("icon","✨"),false);
            sheet.action("Save",()->{
                sheet.dialog.dismiss();
                request("PUT","/spaces/"+sid,json("name",name.getText().toString().trim(),"icon",icon.getText().toString().trim()),res->refresh(true));
            },true);
            sheet.action("Cancel",sheet.dialog::dismiss,false);
            sheet.show();
        });
        TextView modelOpts=text("Model & effort options",14);modelOpts.setPadding(dp(10),dp(13),dp(10),dp(13));menu.addView(modelOpts);
        modelOpts.setOnClickListener(v->{popup.dismiss();chatOptions(anchor);});
        TextView clear=text("Clear Space chat",14);clear.setPadding(dp(10),dp(13),dp(10),dp(13));menu.addView(clear);
        clear.setOnClickListener(v->{popup.dismiss();request("DELETE","/bots/"+selected+"/messages",json(),r->refresh(false));});
        View div=new View(this);div.setBackgroundColor(AgentStyle.BORDER);menu.addView(div,new LinearLayout.LayoutParams(-1,dp(1)));
        TextView del=text("Delete Space",14);del.setTextColor(0xffF43F5E);del.setPadding(dp(10),dp(13),dp(10),dp(13));menu.addView(del);
        del.setOnClickListener(v->{popup.dismiss();deleteSpaceConfirm(sid);});
        popup.showAsDropDown(anchor,0,dp(8),Gravity.END);
    }
    void showSetup(){showScreen("Permissions");}
    void showSettingsPage(String name){showScreen(name);}
    void completeSetup(){getSharedPreferences("bot-setup",0).edit().putBoolean("seen-v2",true).apply();open("");}
    void showAdvancedConnections(){connections();}
    private boolean settingsChild(){return Arrays.asList("BYOK","Subscriptions","Gmail","Permissions","Connections","Servers","Webhooks","Connect","Memory").contains(screen);}
    private void toggleAppearance(){saveDraft();getSharedPreferences("appearance",0).edit().putString("theme",AgentStyle.dark?"light":"dark").apply();AgentStyle.applyTheme(this);setTheme(AgentStyle.dark?R.style.AppTheme:R.style.AppThemeLight);androidx.core.view.WindowInsetsControllerCompat bars=new androidx.core.view.WindowInsetsControllerCompat(getWindow(),getWindow().getDecorView());bars.setAppearanceLightStatusBars(!AgentStyle.dark);bars.setAppearanceLightNavigationBars(!AgentStyle.dark);pendingMotion=0;animatePage=true;shell();if(screen.equals("Chat")){if(selected.isEmpty())inbox();else renderThread();}}

    void showScreen(String next){pendingMotion=0;animatePage=!(next.equals("Chat")&&selected.isEmpty());if(page!=null){View current=root==null?page:root;getSystemService(android.view.inputmethod.InputMethodManager.class).hideSoftInputFromWindow(current.getWindowToken(),0);current.clearFocus();}saveDraft();if(!next.equals("Space")&&!next.equals("SpaceWidget")){if(spaceCanvas!=null){spaceCanvas.destroyWebView();spaceCanvas=null;}selectedSpaceId="";spaceDetail=null;}screen=next;signature="";shell();if(screen.equals("Chat")){if(selected.isEmpty())inbox();else renderThread();}else if(screen.equals("Spaces")){renderSpacesGallery();}else if(isSpaceScreen()){renderThread();}}
    private void shell(){
        navigationEpoch++;if(animatePage){UiMotion.change(findViewById(android.R.id.content),pendingMotion);animatePage=false;}
        workspace.stop();messageRows.clear();jumpToLatest=null;dockOverlay=null;headerAvatar=null;composerAction=null;chatBusy=false;currentJob=null;page=column();page.setBackgroundColor(AgentStyle.BACK);page.setPadding(dp(12),dp(8),dp(12),0);
        page.setOnApplyWindowInsetsListener((v,insets)->{int navigation=Build.VERSION.SDK_INT>=30?insets.getInsets(WindowInsets.Type.navigationBars()).bottom:insets.getStableInsetBottom();int bottom=(selected.isEmpty()&&!isSpaceScreen())?Math.max(0,insets.getSystemWindowInsetBottom()-navigation):dp(8)+insets.getSystemWindowInsetBottom();v.setPadding(dp(12)+insets.getSystemWindowInsetLeft(),dp(8)+insets.getSystemWindowInsetTop(),dp(12)+insets.getSystemWindowInsetRight(),bottom);positionDock(navigation);return insets.consumeSystemWindowInsets();});
        
        FrameLayout header=new FrameLayout(this);
        boolean spaceHeader=isSpaceScreen();
        boolean botHeader=!spaceHeader&&!selected.isEmpty()&&Arrays.asList("Chat","Browser","Terminal","Files").contains(screen)&&detail!=null&&detail.optJSONObject("bot")!=null;
        if(spaceHeader||!selected.isEmpty()||settingsChild()){
            AgentIcon back=new AgentIcon(this,"back",spaceHeader?"Back to Spaces":settingsChild()?"Back to Settings":"Back to messages",()->{if(spaceHeader){selected="";detail=null;showScreen("Spaces");}else if(settingsChild())showScreen("Settings");else open("");});
            header.addView(GlassControls.wrap(back,28f,false),new FrameLayout.LayoutParams(dp(42),dp(42),Gravity.START|Gravity.CENTER_VERTICAL));
        }
        if(spaceHeader){
            LinearLayout identity=row();identity.setPadding(dp(12),dp(7),dp(12),dp(7));
            identity.setBackground(AgentStyle.surface(this,AgentStyle.PANEL,24,true));
            String sIcon=spaceDetail!=null?spaceDetail.optString("icon","✨"):"✨";
            String sName=spaceDetail!=null?spaceDetail.optString("name","Space"):"Space";
            TextView iconView=text(sIcon,17);iconView.setPadding(0,0,dp(6),0);identity.addView(iconView);
            TextView name=text(sName,16);name.setTextColor(AgentStyle.TEXT);name.setTypeface(AgentStyle.font(this),Typeface.BOLD);name.setPadding(0,0,0,0);
            name.setSingleLine(true);name.setMaxWidth(Math.max(dp(90),getResources().getDisplayMetrics().widthPixels-dp(180)));name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            identity.addView(name);
            header.addView(GlassControls.wrap(identity,24f,false),new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER));
            AgentIcon menu=new AgentIcon(this,"chatmenu","Space options",()->{});menu.setOnClickListener(this::spaceOptions);
            header.addView(GlassControls.wrap(menu,28f,false),new FrameLayout.LayoutParams(dp(42),dp(42),Gravity.END|Gravity.CENTER_VERTICAL));
        }else if(botHeader){
            JSONObject bot=detail.optJSONObject("bot");
            LinearLayout identity=row();identity.setClipChildren(false);identity.setClipToPadding(false);identity.setPadding(dp(12),dp(7),dp(12),dp(7));
            identity.setBackground(AgentStyle.surface(this,AgentStyle.PANEL,24,true));
            identity.setContentDescription("Edit bot name and appearance");identity.setMinimumHeight(dp(48));identity.setFocusable(true);identity.setOnClickListener(v->editBot(bot));
            headerAvatar=new WorkingAvatarView(this,bot,13);View avatar=headerAvatar;
            identity.addView(avatar,new LinearLayout.LayoutParams(dp(28),dp(28)));
            TextView name=text(bot.optString("name"),17);name.setTextColor(AgentStyle.TEXT);name.setTypeface(AgentStyle.font(this),Typeface.BOLD);
            name.setSingleLine(true);name.setMaxWidth(Math.max(dp(60),getResources().getDisplayMetrics().widthPixels-dp(180)));name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            identity.addView(name);
            // The model this bot uses and how full its conversation is.
            JSONObject context=detail.optJSONObject("context");
            String model=bot.optString("model","");
            TextView meta=text((model.isEmpty()?"Default":model)+(context==null?"":"  "+context.optString("label")),11);
            meta.setTextColor(AgentStyle.MUTED);identity.addView(meta);
            header.addView(GlassControls.wrap(identity,24f,false),new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER));
            AgentIcon menu=new AgentIcon(this,"chatmenu","Bot options",()->{});menu.setOnClickListener(this::chatOptions);
            header.addView(GlassControls.wrap(menu,28f,false),new FrameLayout.LayoutParams(dp(42),dp(42),Gravity.END|Gravity.CENTER_VERTICAL));
        }else{
            String title=screen.equals("Chat")?"PockoBots":screen.equals("Spaces")?"Spaces":screen.equals("Setup")?"Settings":screen.equals("Servers")?"Servers & sharing":screen.equals("Terminal")?"Terminal":screen.equals("Permissions")?"Permissions & background":screen.equals("BYOK")?"Bring your own key":screen.equals("Subscriptions")?"Bring your own subscription":screen.equals("Gmail")?"Gmail accounts":screen.equals("Connections")?"Connections & sharing":screen.equals("Webhooks")?"External webhooks":screen;
            TextView name=text(title,settingsChild()?22:28);
            name.setTypeface(Build.VERSION.SDK_INT>=28?Typeface.create(AgentStyle.font(this),800,false):Typeface.create(AgentStyle.font(this),Typeface.BOLD));
            FrameLayout.LayoutParams titlePosition=new FrameLayout.LayoutParams(-2,-2,Gravity.START|Gravity.CENTER_VERTICAL);
            titlePosition.leftMargin=selected.isEmpty()&&!settingsChild()?dp(4):dp(50);header.addView(name,titlePosition);
            if(screen.equals("Settings")){AgentIcon appearance=new AgentIcon(this,AgentStyle.dark?"sun":"moon",AgentStyle.dark?"Use light mode":"Use dark mode",this::toggleAppearance);header.addView(GlassControls.wrap(appearance,28f,false),new FrameLayout.LayoutParams(dp(42),dp(42),Gravity.END|Gravity.CENTER_VERTICAL));}
            if(selected.isEmpty()&&screen.equals("Chat")){
                AgentIcon create=new AgentIcon(this,"plus","New conversation",this::newConversation);
                header.addView(GlassControls.wrap(create,28f,true),new FrameLayout.LayoutParams(dp(42),dp(42),Gravity.END|Gravity.CENTER_VERTICAL));
            }
            if(screen.equals("Spaces")){
                AgentIcon create=new AgentIcon(this,"plus","Create Space",()->createSpaceDialog("blank"));
                header.addView(GlassControls.wrap(create,28f,true),new FrameLayout.LayoutParams(dp(42),dp(42),Gravity.END|Gravity.CENTER_VERTICAL));
            }
        }
        page.addView(header,new LinearLayout.LayoutParams(-1,dp(52)));

        View workspaceTabs=null;
        if(spaceHeader){
            workspaceTabs=GlassDock.createSpaceMode(this,AgentStyle.dark,screen.equals("SpaceWidget")?1:0,index->{
                screen=index==1?"SpaceWidget":"Space";
                if(spaceCanvas!=null)spaceCanvas.setWidgetMode(index==1);
            });
            page.addView(workspaceTabs,new LinearLayout.LayoutParams(-1,dp(50)));
        }else if(!selected.isEmpty()&&Arrays.asList("Chat","Browser","Terminal","Files").contains(screen)){
            String[] tabs={"Chat","Browser","Terminal","Files"};
            workspaceTabs=GlassDock.createWorkspace(this,AgentStyle.dark,Arrays.asList(tabs).indexOf(screen),index->showScreen(tabs[index]));page.addView(workspaceTabs,new LinearLayout.LayoutParams(-1,dp(60)));
        }

        body=column();page.addView(body,new LinearLayout.LayoutParams(-1,0,1));composer=null;thread=null;root=new FrameLayout(this);
        FrameLayout hiddenStage=new FrameLayout(this);hiddenStage.setAlpha(0.01f);root.addView(hiddenStage,0,new FrameLayout.LayoutParams(1080,1920));BotBrowserManager.get().setHiddenStage(hiddenStage);
        root.addView(page);setContentView(root);
        if(screen.equals("Spaces")){renderSpacesGallery();dock();return;}
        if(!isChatLikeScreen()){if(screen.equals("Marketplace"))marketplace();else workspace.show(body,screen,"");if(selected.isEmpty())dock();return;}
        if(!spaceHeader&&selected.isEmpty()){inbox();dock();return;}

        if(spaceHeader){
            buildSpaceSplitUi();
            return;
        }
        
        chatScroll=new ChatScrollView(this,atEnd->{follow=atEnd;if(jumpToLatest!=null)jumpToLatest.setVisibility(atEnd?View.GONE:View.VISIBLE);if(atEnd)markChatRead();});thread=column();thread.setPadding(0,dp(4),0,dp(8));chatScroll.addView(thread);body.addView(chatScroll,new LinearLayout.LayoutParams(-1,0,1));

        
        // Cupertino Telegram ChatBottomBar matching 6xingyv/compound
        LinearLayout bottomBarContainer=column();
        bottomBarContainer.setPadding(0,dp(2),0,dp(4));

        replyBanner=row();replyBanner.setVisibility(View.GONE);
        replyBanner.setPadding(dp(12),dp(6),dp(12),dp(6));
        replyBanner.setBackground(AgentStyle.surface(this,AgentStyle.PANEL,16,true));
        bottomBarContainer.addView(replyBanner,new LinearLayout.LayoutParams(-1,-2));

        // Interactive slash-command popup (appears when the user types '/').
        slashMenu=column();
        slashMenu.setVisibility(View.GONE);
        slashMenu.setPadding(dp(8),dp(6),dp(8),dp(6));
        slashMenu.setBackground(AgentStyle.surface(this,AgentStyle.PANEL,18,true));
        LinearLayout.LayoutParams slashParams=new LinearLayout.LayoutParams(-1,-2);
        slashParams.bottomMargin=dp(4);
        bottomBarContainer.addView(slashMenu,slashParams);

        // The files of the message that is being written, each with a way to remove it.
        attachmentStrip=row();
        attachmentStrip.setVisibility(View.GONE);
        attachmentStrip.setPadding(dp(6),dp(4),dp(6),dp(4));
        bottomBarContainer.addView(attachmentStrip,new LinearLayout.LayoutParams(-1,-2));
        renderAttachmentChips();

        LinearLayout bottomRow=row();
        bottomRow.setGravity(Gravity.CENTER_VERTICAL);
        bottomRow.setPadding(0,dp(4),0,dp(2));

        // Left: Cupertino frosted '+' action button
        AgentIcon attach=new AgentIcon(this,"plus","Conversation actions",()->{
            CompoundMessaging.showAttachmentSheet(this,this::pickFiles,prompt->{
                if(composer!=null)composer.setText(prompt);
            },this::selectConnections,()->{
                new AlertDialog.Builder(this).setTitle("Clear messages").setMessage("Clear message history for this bot?").setPositiveButton("Clear",(d,w)->{
                    request("DELETE","/bots/"+selected+"/messages",json(),r->refresh(false));
                }).setNegativeButton("Cancel",null).show();
            });
        });
        bottomRow.addView(GlassControls.wrap(attach,22f,false),new LinearLayout.LayoutParams(dp(42),dp(42)));
        // One picture of the screen, attached to the next message like any other image.
        AgentIcon shot=new AgentIcon(this,"camera","Take a screenshot",this::takeScreenshot);
        LinearLayout.LayoutParams shotParams=new LinearLayout.LayoutParams(dp(42),dp(42));shotParams.leftMargin=dp(6);
        bottomRow.addView(GlassControls.wrap(shot,22f,false),shotParams);
        // One spoken message: the words go into the input, and the reply is read aloud.
        AgentIcon mic=new AgentIcon(this,"mic","Speak your message",this::askVoiceInput);
        LinearLayout.LayoutParams micParams=new LinearLayout.LayoutParams(dp(42),dp(42));micParams.leftMargin=dp(6);
        bottomRow.addView(GlassControls.wrap(mic,22f,false),micParams);

        View space1=new View(this);
        bottomRow.addView(space1,new LinearLayout.LayoutParams(dp(8),dp(1)));

        // Center: Smooth Cupertino Capsule Container
        LinearLayout inputCapsule=row();
        inputCapsule.setGravity(Gravity.CENTER_VERTICAL);
        inputCapsule.setPadding(dp(14),dp(4),dp(12),dp(4));
        inputCapsule.setBackground(AgentStyle.surface(this,AgentStyle.PANEL,24,true));

        composer=new EditText(this);
        AgentStyle.input(composer);
        composer.setBackgroundColor(android.graphics.Color.TRANSPARENT);composer.setTextColor(AgentStyle.TEXT);composer.setHintTextColor(AgentStyle.MUTED);
        String botHint=detail!=null&&detail.optJSONObject("bot")!=null?detail.optJSONObject("bot").optString("name"):"bot";
        composer.setHint("Message "+botHint+"... or type /");
        composer.setMaxLines(5);
        composer.setText(getSharedPreferences("bot-chats",0).getString("draft-"+selected,draft));
        inputCapsule.addView(composer,new LinearLayout.LayoutParams(0,-2,1));
        bottomRow.addView(GlassControls.wrap(inputCapsule,24f,false),new LinearLayout.LayoutParams(0,-2,1));

        View space2=new View(this);
        bottomRow.addView(space2,new LinearLayout.LayoutParams(dp(8),dp(1)));

        // Right: Cupertino Telegram Send Button
        AgentIcon send=new AgentIcon(this,"send","Send to bot",this::handleComposerAction);composerAction=send;
        composer.addTextChangedListener(new android.text.TextWatcher(){public void beforeTextChanged(CharSequence s,int a,int c,int f){}public void onTextChanged(CharSequence s,int a,int b,int c){updateComposerAction();renderSlashMenu();}public void afterTextChanged(android.text.Editable text){}});
        bottomRow.addView(GlassControls.wrap(send,22f,true),new LinearLayout.LayoutParams(dp(42),dp(42)));

        bottomBarContainer.addView(bottomRow,new LinearLayout.LayoutParams(-1,-2));
        floatChatControls(header,workspaceTabs,bottomBarContainer);
    }
    private android.graphics.drawable.GradientDrawable edgeFade(boolean top){
        int color=AgentStyle.BACK&0x00ffffff;
        int[] colors=top?new int[]{color|0x99000000,color|0x44000000,color}:new int[]{color,color|0x33000000,color|0x88000000};
        return new android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,colors);
    }
    private void floatChatControls(View header,View tabs,LinearLayout input){
        page.removeView(header);if(tabs!=null)page.removeView(tabs);page.removeView(body);root.removeView(page);root.setBackgroundColor(AgentStyle.BACK);
        FrameLayout viewport=new FrameLayout(this);root.addView(viewport,new FrameLayout.LayoutParams(-1,-1));viewport.addView(body,new FrameLayout.LayoutParams(-1,-1));
        int controlsHeight=dp(tabs==null?56:116);ScrollView scroll=chatScroll;scroll.setClipToPadding(false);
        FrameLayout top=new FrameLayout(this);top.setBackground(edgeFade(true));LinearLayout controls=column();controls.addView(header,new LinearLayout.LayoutParams(-1,dp(56)));if(tabs!=null)controls.addView(tabs,new LinearLayout.LayoutParams(-1,dp(60)));top.addView(controls,new FrameLayout.LayoutParams(-1,-2));viewport.addView(top,new FrameLayout.LayoutParams(-1,controlsHeight+dp(24),Gravity.TOP));
        LinearLayout bottomShade=column();bottomShade.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);View feather=new View(this);feather.setBackground(edgeFade(false));bottomShade.addView(feather,new LinearLayout.LayoutParams(-1,0));View below=new View(this);below.setBackgroundColor((AgentStyle.BACK&0x00ffffff)|0x88000000);bottomShade.addView(below,new LinearLayout.LayoutParams(-1,0));viewport.addView(bottomShade,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));
        input.setPadding(dp(12),dp(16),dp(12),dp(4));input.setBackground(null);viewport.addView(input,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));
        AgentIcon down=new AgentIcon(this,"down","Jump to latest message",()->chatScroll.latest());View jump=GlassControls.wrap(down,24f,false);jumpToLatest=jump;jump.setVisibility(follow?View.GONE:View.VISIBLE);FrameLayout.LayoutParams jumpPosition=new FrameLayout.LayoutParams(dp(44),dp(44),Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);viewport.addView(jump,jumpPosition);
        int[] safe={controlsHeight+dp(8),0};
        Runnable updatePadding=()->{if(feather.getLayoutParams().height!=input.getHeight())feather.setLayoutParams(new LinearLayout.LayoutParams(-1,input.getHeight()));if(below.getLayoutParams().height!=safe[1])below.setLayoutParams(new LinearLayout.LayoutParams(-1,safe[1]));int bottom=input.getHeight()+safe[1]+dp(8);FrameLayout.LayoutParams jumpParams=(FrameLayout.LayoutParams)jump.getLayoutParams();if(jumpParams.bottomMargin!=bottom+dp(8)){jumpParams.bottomMargin=bottom+dp(8);jump.setLayoutParams(jumpParams);}if(scroll.getPaddingTop()!=safe[0]||scroll.getPaddingBottom()!=bottom){boolean atEnd=follow;scroll.setPadding(0,safe[0],0,bottom);if(atEnd)scroll.requestLayout();}};
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(viewport,(view,insets)->{
            androidx.core.graphics.Insets bars=insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars()|androidx.core.view.WindowInsetsCompat.Type.displayCutout());int bottom=Math.max(bars.bottom,insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime()).bottom);
            FrameLayout.LayoutParams position=(FrameLayout.LayoutParams)controls.getLayoutParams();position.leftMargin=dp(12)+bars.left;position.rightMargin=dp(12)+bars.right;position.topMargin=bars.top+dp(8);controls.setLayoutParams(position);
            FrameLayout.LayoutParams topPosition=(FrameLayout.LayoutParams)top.getLayoutParams();topPosition.height=position.topMargin+controlsHeight+dp(16);top.setLayoutParams(topPosition);
            FrameLayout.LayoutParams inputPosition=(FrameLayout.LayoutParams)input.getLayoutParams();inputPosition.bottomMargin=bottom;input.setLayoutParams(inputPosition);input.setPadding(dp(12)+bars.left,dp(16),dp(12)+bars.right,dp(4));
            safe[0]=position.topMargin+controlsHeight;safe[1]=bottom;updatePadding.run();return androidx.core.view.WindowInsetsCompat.CONSUMED;
        });
        input.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->updatePadding.run());
        viewport.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{if(follow&&b-t!=ob-ot)scroll.requestLayout();});androidx.core.view.ViewCompat.requestApplyInsets(viewport);
    }
    private void buildSpaceSplitUi(){
        final String sid=selectedSpaceId;
        spaceCanvas=new SpaceCanvasView(
            this,
            AgentStyle.dark,
            rawJson->{
                if(sid.isEmpty())return;
                try{
                    JSONObject parsed=new JSONObject(rawJson);
                    requestQuiet("PUT","/spaces/"+sid+"/data",json("data",parsed,"mode","replace"),res->{
                        if(res instanceof JSONObject)SpaceAppWidgetProvider.syncSpace(this,(JSONObject)res);
                    },()->{});
                }catch(Exception ignored){}
            },
            prompt->{
                if(composer!=null){composer.setText(prompt);send();}
            },
            this::takeCameraPhoto,
            spaceObj->SpaceAppWidgetProvider.requestPin(this,spaceObj)
        );
        spaceCanvas.setWidgetMode(screen.equals("SpaceWidget"));
        if(spaceDetail!=null)spaceCanvas.bind(spaceDetail);

        float topWeight=spaceSplitMode==1?1.8f:spaceSplitMode==2?0.48f:1.05f;
        float bottomWeight=spaceSplitMode==1?0.65f:spaceSplitMode==2?1.52f:0.95f;
        LinearLayout.LayoutParams topLp=new LinearLayout.LayoutParams(-1,0,topWeight);
        body.addView(spaceCanvas,topLp);

        // Sleek interactive split ratio divider
        LinearLayout dividerBar=row();dividerBar.setGravity(Gravity.CENTER);dividerBar.setPadding(0,dp(5),0,dp(5));
        TextView handle=text(spaceSplitMode==0?"50 / 50  ·  tap to resize":spaceSplitMode==1?"App focus  ·  tap to resize":"Chat focus  ·  tap to resize",10);
        handle.setTextColor(AgentStyle.MUTED);
        handle.setBackground(AgentStyle.surface(this,AgentStyle.PANEL,12,true));
        handle.setPadding(dp(12),dp(3),dp(12),dp(3));
        dividerBar.addView(handle);
        dividerBar.setOnClickListener(v->{
            spaceSplitMode=(spaceSplitMode+1)%3;
            float nextTop=spaceSplitMode==1?1.8f:spaceSplitMode==2?0.48f:1.05f;
            float nextBottom=spaceSplitMode==1?0.65f:spaceSplitMode==2?1.52f:0.95f;
            ((LinearLayout.LayoutParams)spaceCanvas.getLayoutParams()).weight=nextTop;
            View bottomPane=body.getChildAt(2);
            if(bottomPane!=null)((LinearLayout.LayoutParams)bottomPane.getLayoutParams()).weight=nextBottom;
            handle.setText(spaceSplitMode==0?"50 / 50  ·  tap to resize":spaceSplitMode==1?"App focus  ·  tap to resize":"Chat focus  ·  tap to resize");
            body.requestLayout();
        });
        body.addView(dividerBar,new LinearLayout.LayoutParams(-1,-2));

        // Bottom 50%: Space Chat + Camera/Photo/Voice/Text composer
        LinearLayout bottomPane=column();
        chatScroll=new ChatScrollView(this,atEnd->{follow=atEnd;if(atEnd)markChatRead();});
        thread=column();thread.setPadding(0,dp(2),0,dp(8));
        chatScroll.addView(thread);
        bottomPane.addView(chatScroll,new LinearLayout.LayoutParams(-1,0,1));

        LinearLayout bottomBarContainer=column();bottomBarContainer.setPadding(0,dp(2),0,dp(2));
        replyBanner=row();replyBanner.setVisibility(View.GONE);replyBanner.setPadding(dp(12),dp(6),dp(12),dp(6));replyBanner.setBackground(AgentStyle.surface(this,AgentStyle.PANEL,16,true));
        bottomBarContainer.addView(replyBanner,new LinearLayout.LayoutParams(-1,-2));
        slashMenu=column();slashMenu.setVisibility(View.GONE);slashMenu.setPadding(dp(8),dp(6),dp(8),dp(6));slashMenu.setBackground(AgentStyle.surface(this,AgentStyle.PANEL,18,true));
        bottomBarContainer.addView(slashMenu,new LinearLayout.LayoutParams(-1,-2));
        attachmentStrip=row();attachmentStrip.setVisibility(View.GONE);attachmentStrip.setPadding(dp(6),dp(4),dp(6),dp(4));
        bottomBarContainer.addView(attachmentStrip,new LinearLayout.LayoutParams(-1,-2));
        renderAttachmentChips();

        LinearLayout bottomRow=row();bottomRow.setGravity(Gravity.CENTER_VERTICAL);bottomRow.setPadding(0,dp(2),0,dp(2));
        AgentIcon attach=new AgentIcon(this,"plus","Attach photo or file",this::pickFiles);
        bottomRow.addView(GlassControls.wrap(attach,22f,false),new LinearLayout.LayoutParams(dp(40),dp(40)));
        AgentIcon cam=new AgentIcon(this,"camera","Take photo for Space",this::takeCameraPhoto);
        LinearLayout.LayoutParams camLp=new LinearLayout.LayoutParams(dp(40),dp(40));camLp.leftMargin=dp(6);
        bottomRow.addView(GlassControls.wrap(cam,22f,false),camLp);
        AgentIcon mic=new AgentIcon(this,"mic","Speak to Space",this::askVoiceInput);
        LinearLayout.LayoutParams micLp=new LinearLayout.LayoutParams(dp(40),dp(40));micLp.leftMargin=dp(6);
        bottomRow.addView(GlassControls.wrap(mic,22f,false),micLp);

        View sp1=new View(this);bottomRow.addView(sp1,new LinearLayout.LayoutParams(dp(6),dp(1)));
        LinearLayout inputCapsule=row();inputCapsule.setGravity(Gravity.CENTER_VERTICAL);inputCapsule.setPadding(dp(12),dp(3),dp(10),dp(3));
        inputCapsule.setBackground(AgentStyle.surface(this,AgentStyle.PANEL,22,true));
        composer=new EditText(this);AgentStyle.input(composer);composer.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        composer.setTextColor(AgentStyle.TEXT);composer.setHintTextColor(AgentStyle.MUTED);
        composer.setHint("Edit app, log photo, or control Space…");composer.setMaxLines(4);
        composer.setText(getSharedPreferences("bot-chats",0).getString("draft-"+selected,draft));
        inputCapsule.addView(composer,new LinearLayout.LayoutParams(0,-2,1));
        bottomRow.addView(GlassControls.wrap(inputCapsule,22f,false),new LinearLayout.LayoutParams(0,-2,1));

        View sp2=new View(this);bottomRow.addView(sp2,new LinearLayout.LayoutParams(dp(6),dp(1)));
        AgentIcon sendBtn=new AgentIcon(this,"send","Send to Space",this::handleComposerAction);composerAction=sendBtn;
        composer.addTextChangedListener(new android.text.TextWatcher(){public void beforeTextChanged(CharSequence s,int a,int c,int f){}public void onTextChanged(CharSequence s,int a,int b,int c){updateComposerAction();renderSlashMenu();}public void afterTextChanged(android.text.Editable text){}});
        bottomRow.addView(GlassControls.wrap(sendBtn,22f,true),new LinearLayout.LayoutParams(dp(40),dp(40)));
        bottomBarContainer.addView(bottomRow,new LinearLayout.LayoutParams(-1,-2));
        bottomPane.addView(bottomBarContainer,new LinearLayout.LayoutParams(-1,-2));
        body.addView(bottomPane,new LinearLayout.LayoutParams(-1,0,bottomWeight));
        renderThread();
    }
    private void dock(){
        int tab=screen.equals("Spaces")?1:screen.equals("Marketplace")?2:screen.equals("Browser")&&selected.isEmpty()?3:screen.equals("Terminal")&&selected.isEmpty()?4:(screen.equals("Settings")||settingsChild())?5:0;
        dockOverlay=new FrameLayout(this);View fade=new View(this);fade.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        fade.setBackground(new android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,new int[]{AgentStyle.BACK&0x00ffffff,(AgentStyle.BACK&0x00ffffff)|0x33000000,(AgentStyle.BACK&0x00ffffff)|0x66000000}));dockOverlay.addView(fade,new FrameLayout.LayoutParams(-1,-1));
        dockOverlay.addView(GlassDock.create(this,AgentStyle.dark,tab,index->{
            if(index==0)open("");
            if(index==1){saveDraft();composer=null;selected="";detail=null;showScreen("Spaces");}
            if(index==2)showScreen("Marketplace");
            if(index==3){saveDraft();composer=null;selected="";detail=null;showScreen("Browser");}
            if(index==4){saveDraft();composer=null;selected="";detail=null;showScreen("Terminal");}
            if(index==5)showScreen("Settings");
        }),new FrameLayout.LayoutParams(-1,dp(78),Gravity.BOTTOM));
        FrameLayout.LayoutParams position=new FrameLayout.LayoutParams(-1,dp(112),Gravity.BOTTOM);root.addView(dockOverlay,position);WindowInsets insets=root.getRootWindowInsets();if(insets!=null)positionDock(Build.VERSION.SDK_INT>=30?insets.getInsets(WindowInsets.Type.navigationBars()).bottom:insets.getStableInsetBottom());
    }
    private void positionDock(int navigation){
        if(dockOverlay==null||dockOverlay.getLayoutParams()==null)return;
        FrameLayout.LayoutParams frame=(FrameLayout.LayoutParams)dockOverlay.getLayoutParams();frame.height=dp(112)+navigation;frame.bottomMargin=0;dockOverlay.setLayoutParams(frame);
        View bar=dockOverlay.getChildAt(1);if(bar!=null){FrameLayout.LayoutParams position=(FrameLayout.LayoutParams)bar.getLayoutParams();position.bottomMargin=navigation;bar.setLayoutParams(position);}
    }
    private void newConversation(){
        ModernSheet.newConversation(this,()->editBot(null),this::createGroup,()->createSpaceDialog("blank"));
    }
    void settingsConnections(LinearLayout content){
        content.addView(text("Connections & sharing",20));
        button(content,"MCP connections",this::connections,false);
        button(content,"Servers & sharing",()->showScreen("Servers"),false);
    }
    void chooseAppearance(){appearance();}
    void openMainTerminal(){saveDraft();composer=null;selected="";detail=null;showScreen("Terminal");}
    private void appearance(){
        String[] choices={"System","Light","Dark"};
        new AlertDialog.Builder(this).setTitle("Appearance").setSingleChoiceItems(choices,Arrays.asList("system","light","dark").indexOf(getSharedPreferences("appearance",0).getString("theme","system")),(d,n)->{
            getSharedPreferences("appearance",0).edit().putString("theme",choices[n].toLowerCase(Locale.ROOT)).apply();
            d.dismiss();recreate();
        }).setNegativeButton("Cancel",null).show();
    }
    private void marketplace(){if(marketplaceUi==null)marketplaceUi=new MarketplaceUi(this);marketplaceUi.show(body);}
    private void createGroup(){
        AgentSheet sheet=new AgentSheet(this,"Create group");LinearLayout form=sheet.content;EditText name=field(form,"Group name","",false);form.addView(muted("Choose the bots to include.",13));
        JSONArray bots=state.optJSONArray("bots");Map<String,CheckBox> selectedBots=new LinkedHashMap<>();
        if(bots!=null)for(int i=0;i<bots.length();i++){JSONObject bot=bots.optJSONObject(i);CheckBox check=new CheckBox(this);check.setText(bot.optString("name"));check.setTextColor(AgentStyle.TEXT);check.setTypeface(AgentStyle.font(this));check.setLetterSpacing(-0.06f);form.addView(check);selectedBots.put(bot.optString("id"),check);}
        sheet.action("Create group",()->{if(name.getText().toString().trim().isEmpty()){name.setError("Enter a group name");return;}JSONArray ids=new JSONArray();for(Map.Entry<String,CheckBox> entry:selectedBots.entrySet())if(entry.getValue().isChecked())ids.put(entry.getKey());marketplaceRequest("POST","/groups",json("name",name.getText().toString().trim(),"botIds",ids),value->{sheet.dialog.dismiss();openGroup(((JSONObject)value).optString("id"));},error->AgentSheet.message(this,"Couldn't create group",error));},true);sheet.action("Cancel",sheet.dialog::dismiss,false);sheet.show();
    }
    private void openGroup(String id){
        request("GET","/groups/"+id,null,v->{
            JSONObject group=(JSONObject)v;LinearLayout contents=column();
            ScrollView scroll=new ScrollView(this);LinearLayout messages=column();scroll.addView(messages);
            contents.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
            JSONArray history=group.optJSONArray("messages");
            if(history!=null)for(int i=0;i<history.length();i++){
                JSONObject m=history.optJSONObject(i);
                messages.addView(text(m.optString("botName",m.optString("role"))+"\n"+m.optString("text"),14));
            }
            EditText input=new EditText(this);AgentStyle.input(input);input.setHint("Message the group...");
            contents.addView(input);
            AlertDialog dialog=new AlertDialog.Builder(this).setTitle(group.optJSONObject("group").optString("name","Bot group")).setView(contents).setPositiveButton("Send",null).setNegativeButton("Close",null).create();
            dialog.setOnShowListener(d->{
                dialog.getWindow().setLayout(-1,(int)(getResources().getDisplayMetrics().heightPixels*.8));
                Button closeBtn=dialog.getButton(DialogInterface.BUTTON_NEGATIVE);
                if(closeBtn!=null){
                    closeBtn.setAllCaps(false);
                    closeBtn.setText("Close");
                    closeBtn.setContentDescription("Close");
                }
                dialog.getButton(-1).setOnClickListener(w->request("POST","/groups/"+id+"/messages",json("text",input.getText().toString()),r->{dialog.dismiss();openGroup(id);}));
            });
            dialog.show();
            final Runnable[] pollGroup={null};
            pollGroup[0]=()->{
                if(!dialog.isShowing()||!visible)return;
                requestQuiet("GET","/groups/"+id,null,next->{
                    if(!dialog.isShowing())return;
                    messages.removeAllViews();JSONArray entries=((JSONObject)next).optJSONArray("messages");
                    if(entries!=null)for(int k=0;k<entries.length();k++){
                        JSONObject message=entries.optJSONObject(k);messages.addView(muted(message.optString("botName",message.optString("role")),11));
                        TextView text=text("",14);markdown.set(text,message.optString("text"));messages.addView(text);
                    }
                    main.postDelayed(pollGroup[0],1000);
                },()->{});
            };main.postDelayed(pollGroup[0],1000);
        });
    }
    private void inbox(){
        // The first-run setup says what it made, or why it stopped.
        if(state!=null){
            String setup=state.optString("setup","");
            if(!setup.isEmpty())body.addView(muted(setup,12));
        }
        if(homeResults!=null&&homeResults.isAttachedToWindow()){renderInbox(homeResults);return;}
        body.removeAllViews();LinearLayout list=column();homeResults=list;
        body.addView(new AgentSearchBar(this,"Search bots and groups",homeSearchQuery,value->{homeSearchQuery=value;renderInbox(list);}));
        ScrollView scroll=new ScrollView(this);scroll.setClipToPadding(false);scroll.setPadding(0,0,0,dp(96));scroll.addView(list);body.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));renderInbox(list);
    }
    private void renderInbox(LinearLayout list){
        list.removeAllViews();String query=homeSearchQuery.trim().toLowerCase(Locale.ROOT);int shown=0;
        JSONArray groups=state.optJSONArray("groups");
        if(groups!=null)for(int n=0;n<groups.length();n++){
            JSONObject group=groups.optJSONObject(n);if(!group.optString("name").toLowerCase(Locale.ROOT).contains(query))continue;
            button(list,"Group: "+group.optString("name"),()->openGroup(group.optString("id")),false);shown++;
        }
        JSONArray bots=state.optJSONArray("bots");
        if(bots==null||bots.length()==0){
            if(!query.isEmpty()){list.addView(muted("No conversations found",14));return;}
            LinearLayout hero=column();AgentStyle.card(hero);hero.setPadding(dp(18),dp(20),dp(18),dp(20));
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.setMargins(0,dp(12),0,dp(12));hero.setLayoutParams(lp);
            hero.addView(text("Meet your local bots",22));
            hero.addView(muted("Give a bot a name and instructions. Every bot can code, browse and use your phone directly on this device.",14));
            hero.addView(muted("Tap + to create a bot or group.",13));
            list.addView(hero);
            return;
        }

        // Newest conversation first, independent of whether its latest sender was the owner or bot.
        // Space bots live in the Spaces tab so Home stays focused on regular bots & groups.
        ArrayList<JSONObject> orderedBots=new ArrayList<>();for(int i=0;i<bots.length();i++){JSONObject b=bots.optJSONObject(i);if(b!=null&&b.optString("spaceId","").isEmpty())orderedBots.add(b);}orderedBots.sort(Comparator.comparingLong((JSONObject bot)->{JSONObject recent=bot.optJSONObject("lastMessage");return recent==null?bot.optLong("created"):recent.optLong("time",bot.optLong("created"));}).reversed());
        for(JSONObject bot:orderedBots){
            JSONObject recent=bot.optJSONObject("lastMessage");
            String terms=bot.optString("name")+" "+bot.optString("role")+" "+(recent==null?"":recent.optString("text"));if(!terms.toLowerCase(Locale.ROOT).contains(query))continue;shown++;
            LinearLayout card=column();
            card.setPadding(dp(8),dp(18),0,dp(18));
            card.setLayoutParams(new LinearLayout.LayoutParams(-1,-2));
            android.util.TypedValue ripple=new android.util.TypedValue();getTheme().resolveAttribute(android.R.attr.selectableItemBackground,ripple,true);card.setBackgroundResource(ripple.resourceId);
            
            LinearLayout item=row();
            WorkingAvatarView avatarView=new WorkingAvatarView(this,bot,20);avatarView.setWorking(bot.optJSONObject("active")!=null);
            item.addView(avatarView,new LinearLayout.LayoutParams(dp(60),dp(60)));
            
            LinearLayout copy=column();copy.setPadding(dp(12),0,dp(8),0);
            LinearLayout title=row();
            TextView name=text(bot.optString("name"),20);name.setTypeface(AgentStyle.font(this),Typeface.BOLD);name.setSingleLine(true);name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            title.addView(name,new LinearLayout.LayoutParams(0,-2,1));
            
            copy.addView(title);
            
            JSONObject last=bot.optJSONObject("lastMessage");
            JSONObject progress=bot.optJSONObject("progress");String snippet=last==null?bot.optString("role"):last.optString("text");if(bot.optJSONObject("active")!=null&&progress!=null){if(!progress.optString("text").isEmpty())snippet=progress.optString("text");else if(!progress.optString("tool").isEmpty())snippet="Using "+progress.optString("tool").replace('_',' ');}
            TextView preview=muted(snippet.replaceAll("\\s+"," ").trim(),12);
            preview.setSingleLine(true);preview.setEllipsize(android.text.TextUtils.TruncateAt.END);
            copy.addView(preview);
            item.addView(copy,new LinearLayout.LayoutParams(0,-2,1));
            LinearLayout metadata=column();metadata.setGravity(Gravity.END);metadata.setPadding(0,dp(4),0,0);
            if(last!=null&&last.optLong("time")>0){long timestamp=last.optLong("time");String format=android.text.format.DateUtils.isToday(timestamp)?"h:mm a":"MMM d";TextView time=muted(new java.text.SimpleDateFormat(format,Locale.getDefault()).format(new Date(timestamp)),10);time.setPadding(0,0,0,dp(7));time.setGravity(Gravity.END);time.setSingleLine(true);metadata.addView(time);}
            LinearLayout indicators=row();indicators.setGravity(Gravity.END);
            int unread=bot.optInt("unreadCount");if(unread>0){TextView badge=text(unread>99?"99+":String.valueOf(unread),11);badge.setTypeface(AgentStyle.font(this),Typeface.BOLD);badge.setTextColor(0xffffffff);badge.setGravity(Gravity.CENTER);badge.setPadding(dp(6),0,dp(6),0);badge.setMinWidth(dp(22));badge.setBackground(AgentStyle.surface(this,AgentStyle.BLUE,12,false));badge.setContentDescription(unread+" unread messages");indicators.addView(badge,new LinearLayout.LayoutParams(-2,dp(22)));}
            metadata.addView(indicators,new LinearLayout.LayoutParams(-1,dp(24)));item.addView(metadata,new LinearLayout.LayoutParams(dp(62),-2));
            card.addView(item);
            card.setTag("bot-row-"+bot.optString("id"));card.setOnClickListener(v->open(bot.optString("id")));card.setOnLongClickListener(v->{botLongPress(bot);return true;});
            list.addView(card);
            View divider=new View(this);divider.setBackgroundColor(AgentStyle.BORDER);
            LinearLayout.LayoutParams rule=new LinearLayout.LayoutParams(-1,dp(1));rule.setMargins(dp(8),0,dp(8),0);list.addView(divider,rule);
        }
        if(shown==0)list.addView(muted("No conversations found",14));
    }
    public void copyConversation(){
        if(detail==null)return;JSONArray messages=detail.optJSONArray("messages");StringBuilder text=new StringBuilder();if(messages!=null)for(int i=0;i<messages.length();i++){JSONObject message=messages.optJSONObject(i);if(message!=null)text.append(message.optString("role")).append(": ").append(message.optString("text")).append("\n\n");}
        getSystemService(android.content.ClipboardManager.class).setPrimaryClip(android.content.ClipData.newPlainText("Bot conversation",text.toString()));Toast.makeText(this,"Conversation copied",Toast.LENGTH_SHORT).show();
    }
    private void send(){
        String value=composer.getText().toString().trim();if(value.isEmpty()&&pendingAttachments.isEmpty())return;
        if(pendingAttachments.isEmpty()&&value.startsWith("/")){
            String expanded=handleSlashCommand(value);
            if(expanded==null){
                if(composer!=null)composer.setText("");
                if(slashMenu!=null)slashMenu.setVisibility(View.GONE);
                return;
            }
            value=expanded;
        }
        JSONObject settings=state.optJSONObject("settings");
        boolean byok=settings==null||settings.optString("executionProvider","byok").equals("byok");
        boolean ready=settings!=null&&(settings.optBoolean("hasActiveKey")||settings.optBoolean("hasKey")||settings.optBoolean("localEndpoint"));
        if(byok&&!ready){
            new AlertDialog.Builder(this).setTitle("Connect your model").setMessage("Save your BYOK or local model connection before sending tasks. Your draft will be kept.").setPositiveButton("Open settings",(d,n)->showScreen("Settings")).setNegativeButton("Cancel",null).show();
            return;
        }
        String id=selected;
        JSONObject payload=json("text",replyQuote.isEmpty()?value:replyQuote+"\n\n"+value);
        try{if(!pendingAttachments.isEmpty())payload.put("attachments",FileAttachments.toJson(pendingAttachments));}catch(Exception e){error(e);return;}
        request("POST","/bots/"+id+"/messages",payload,v->{
            replyQuote="";if(replyBanner!=null){replyBanner.setVisibility(View.GONE);replyBanner.removeAllViews();}
            if(slashMenu!=null)slashMenu.setVisibility(View.GONE);
            pendingAttachments.clear();renderAttachmentChips();
            if(id.equals(selected)&&composer!=null){composer.setText("");if(chatScroll!=null)chatScroll.latest();}
            draft="";getSharedPreferences("bot-chats",0).edit().remove("draft-"+id).apply();
            request("POST","/bots/"+id+"/resume",json(),r->refresh(false));
        });
    }
    /** Renders live slash-command suggestions for built-ins, MCPs, Custom APIs, and skills. */
    private void renderSlashMenu(){
        if(slashMenu==null||composer==null)return;
        String raw=composer.getText().toString();
        if(!raw.startsWith("/")||raw.contains("\n")){slashMenu.setVisibility(View.GONE);slashMenu.removeAllViews();return;}
        String query=raw.toLowerCase(java.util.Locale.US).trim();
        slashMenu.removeAllViews();
        java.util.ArrayList<String[]> items=new java.util.ArrayList<>();
        items.add(new String[]{"/mcp","Manage Custom MCPs & REST APIs","run"});
        items.add(new String[]{"/mcp add","Add a new MCP server or REST API","run"});
        items.add(new String[]{"/api","Add a Custom REST API connection","run"});
        items.add(new String[]{"/skills","Browse & create reusable / skills","run"});
        items.add(new String[]{"/skill new","Create a custom slash-command skill","run"});
        items.add(new String[]{"/model","Switch model for this bot","run"});
        items.add(new String[]{"/memory","Open bot & shared memory","run"});
        items.add(new String[]{"/summarize","Compact & summarize this chat","run"});
        items.add(new String[]{"/clear","Clear chat messages","run"});
        items.add(new String[]{"/backup","Export app backup","run"});
        items.add(new String[]{"/update","Check GitHub Releases for updates","run"});
        if(!AppUpdater.isMobileUseBuild(this))items.add(new String[]{"/mobileuse","One-click sideload Mobile Use edition","run"});
        items.add(new String[]{"/help","Show all slash commands, MCPs & skills","run"});
        JSONArray skills=state.optJSONArray("skills");
        if(skills!=null)for(int i=0;i<skills.length();i++){
            JSONObject s=skills.optJSONObject(i);if(s==null)continue;
            String slug=s.optString("slug");if(slug.isEmpty())continue;
            String desc=s.optString("description",s.optString("name"));
            items.add(new String[]{"/"+slug,desc,"insert"});
        }
        JSONArray conns=state.optJSONArray("connectors");
        if(conns!=null)for(int i=0;i<conns.length();i++){
            JSONObject c=conns.optJSONObject(i);if(c==null||!c.optBoolean("enabled",true))continue;
            String cname=c.optString("name");if(cname.isEmpty())continue;
            items.add(new String[]{"/use "+cname,"Use "+cname+" integration in this message","insert"});
        }
        int shown=0;
        for(String[] entry:items){
            if(!entry[0].toLowerCase(java.util.Locale.US).startsWith(query)&&!entry[1].toLowerCase(java.util.Locale.US).contains(query.substring(1)))continue;
            LinearLayout item=row();item.setPadding(dp(10),dp(8),dp(10),dp(8));item.setGravity(Gravity.CENTER_VERTICAL);
            TextView cmd=text(entry[0],13);cmd.setTypeface(AgentStyle.font(this),Typeface.BOLD);cmd.setTextColor(AgentStyle.BLUE);
            TextView desc=muted("  "+entry[1],12);desc.setSingleLine(true);desc.setEllipsize(android.text.TextUtils.TruncateAt.END);
            item.addView(cmd);item.addView(desc,new LinearLayout.LayoutParams(0,-2,1));
            final String chosenCmd=entry[0],mode=entry[2];
            item.setOnClickListener(v->{
                if(mode.equals("run")){
                    composer.setText("");slashMenu.setVisibility(View.GONE);
                    handleSlashCommand(chosenCmd);
                }else{
                    composer.setText(chosenCmd+" ");composer.setSelection(composer.getText().length());
                    slashMenu.setVisibility(View.GONE);
                }
            });
            slashMenu.addView(item,new LinearLayout.LayoutParams(-1,-2));
            if(++shown>=6)break;
        }
        slashMenu.setVisibility(shown>0?View.VISIBLE:View.GONE);
    }
    /** Runs a UI slash command (returns null) or expands a skill / MCP command into a prompt to send. */
    private String handleSlashCommand(String raw){
        String trimmed=raw.trim();
        String lower=trimmed.toLowerCase(java.util.Locale.US);
        if(lower.equals("/mcp")||lower.equals("/mcps")){openCustomConnections();return null;}
        if(lower.equals("/mcp add")){connectionForm(null,"http");return null;}
        if(lower.equals("/api")||lower.equals("/api add")){connectionForm(null,"rest");return null;}
        if(lower.equals("/skills")||lower.equals("/skill")){openSkillsSheet();return null;}
        if(lower.equals("/skill new")||lower.equals("/skills new")){skillForm(null);return null;}
        if(lower.equals("/memory")){showScreen("Memory");return null;}
        if(lower.equals("/backup")){exportBackup();return null;}
        if(lower.equals("/update")||lower.equals("/updates")){checkForUpdates(true);return null;}
        if(lower.equals("/mobileuse")){sideloadMobileUse();return null;}
        if(lower.equals("/summarize")){
            if(!selected.isEmpty())requestQuiet("POST","/bots/"+selected+"/summarize",null,v->{refresh(false);Toast.makeText(this,"Conversation summarized",Toast.LENGTH_SHORT).show();},()->Toast.makeText(this,"Couldn't summarize this conversation",Toast.LENGTH_LONG).show(),true);
            return null;
        }
        if(lower.equals("/clear")){
            if(!selected.isEmpty())new AlertDialog.Builder(this).setTitle("Clear messages").setMessage("Clear message history for this bot?").setPositiveButton("Clear",(d,w)->request("DELETE","/bots/"+selected+"/messages",json(),r->refresh(false))).setNegativeButton("Cancel",null).show();
            return null;
        }
        if(lower.equals("/model")){
            if(!selected.isEmpty())pickModel(picked->request("PUT","/bots/"+selected,json("model",picked),v->{refresh(false);Toast.makeText(this,"Bot model: "+(picked.isEmpty()?"Default":picked),Toast.LENGTH_SHORT).show();}));
            return null;
        }
        if(lower.equals("/help")){showSlashHelp();return null;}
        if(lower.startsWith("/use ")){
            String rest=trimmed.substring(5).trim();
            return "Use the installed integration ("+rest+") via list_integrations / integration_tools / call_integration_tool for this request: "+rest;
        }
        int space=trimmed.indexOf(' ');
        String slug=(space>0?trimmed.substring(1,space):trimmed.substring(1)).toLowerCase(java.util.Locale.US);
        String args=space>0?trimmed.substring(space+1).trim():"";
        JSONArray skills=state.optJSONArray("skills");
        if(skills!=null)for(int i=0;i<skills.length();i++){
            JSONObject s=skills.optJSONObject(i);if(s==null)continue;
            if(slug.equals(s.optString("slug").toLowerCase(java.util.Locale.US))){
                return "[Skill: "+s.optString("name")+"]\n"+s.optString("prompt")+(args.isEmpty()?"":"\n\nRequest: "+args);
            }
        }
        Toast.makeText(this,"Unknown command /"+slug+". Type /help to see commands.",Toast.LENGTH_SHORT).show();
        return null;
    }
    private void showSlashHelp(){
        AgentSheet sheet=new AgentSheet(this,"Slash commands");
        sheet.content.addView(muted("/mcp — Manage Custom MCPs & REST APIs\n/mcp add — Add an MCP server\n/api — Connect a Custom REST API\n/skills — Browse & create reusable skills\n/skill new — Create a custom /command skill\n/use <name> <task> — Call an installed integration\n/model — Switch this bot's model\n/memory — Open bot & shared memory\n/summarize — Compact this conversation\n/clear — Clear chat history\n/backup — Export backup",13));
        JSONArray skills=state.optJSONArray("skills");
        if(skills!=null&&skills.length()>0){
            StringBuilder sb=new StringBuilder("Installed skills:\n");
            for(int i=0;i<skills.length();i++){JSONObject s=skills.optJSONObject(i);if(s!=null)sb.append("/").append(s.optString("slug")).append(" — ").append(s.optString("name")).append("\n");}
            sheet.content.addView(muted(sb.toString().trim(),12));
        }
        sheet.action("Done",sheet.dialog::dismiss,true);sheet.show();
    }
    private void setReplyQuote(String author, String snippet){
        if(replyBanner==null)return;
        replyQuote="> "+author+": "+snippet.substring(0,Math.min(800,snippet.length())).replace("\n","\n> ");
        replyBanner.removeAllViews();
        replyBanner.setVisibility(View.VISIBLE);
        View bar=new View(this);bar.setBackgroundColor(0xFF007AFF);
        replyBanner.addView(bar,new LinearLayout.LayoutParams(dp(3),-1));
        LinearLayout textCol=column();textCol.setPadding(dp(8),0,dp(8),0);
        TextView title=text("Replying to "+author,12);title.setTypeface(AgentStyle.font(this),Typeface.BOLD);
        textCol.addView(title);
        TextView quote=muted(snippet.replace("\n"," "),11);quote.setMaxLines(1);
        textCol.addView(quote);
        replyBanner.addView(textCol,new LinearLayout.LayoutParams(0,-2,1));
        AgentIcon close=new AgentIcon(this,"close","Cancel reply",()->{
            replyQuote="";replyBanner.setVisibility(View.GONE);
            replyBanner.removeAllViews();
        });
        replyBanner.addView(close,new LinearLayout.LayoutParams(dp(28),dp(28)));
    }
    private void bubble(String value,boolean user){
        bubble(value,user,true,true);
    }
    private void bubble(String value,boolean user,boolean isFirst,boolean isLast){bubble(value,user,isFirst,isLast,System.currentTimeMillis());}
    private void bubble(String value,boolean user,boolean isFirst,boolean isLast,long time){bubble(value,user,isFirst,isLast,time,null);}
    private void bubble(String value,boolean user,boolean isFirst,boolean isLast,long time,JSONArray attachments){
        // A turn the owner sent by voice gets its answer spoken, once.
        if(!user&&voiceTurn&&value!=null&&!value.trim().isEmpty()){voiceTurn=false;VoiceSpeaker.speak(this,value);}
        String botName=detail!=null&&detail.optJSONObject("bot")!=null?detail.optJSONObject("bot").optString("name"):"";
        String botAvatar=detail!=null&&detail.optJSONObject("bot")!=null?detail.optJSONObject("bot").optString("avatar",""):"";
        String botAccent=detail!=null&&detail.optJSONObject("bot")!=null?detail.optJSONObject("bot").optString("accent","#007AFF"):"#007AFF";
        CompoundMessaging.renderBubble(this,thread,value,user,isFirst,isLast,botName,botAvatar,botAccent,markdown,time,attachments,(author,snippet)->{
            setReplyQuote(author,snippet);
        });
    }
    private void renderThread(){
        // A stopped turn is offered again at the top of the chat.
        main.postDelayed(this::showCheckpoints,400);
        askBatteryOnce();
        if(thread==null||detail==null||!isChatLikeScreen())return;
        chatScroll.beginUpdate();
        JSONObject bot=detail.optJSONObject("bot");JSONArray messages=detail.optJSONArray("messages");
        ArrayList<String> nextRows=new ArrayList<>();for(int i=0;i<messages.length();i++)nextRows.add(messages.optJSONObject(i).toString()+"|"+(i>0?messages.optJSONObject(i-1).optString("role"):"")+"|"+(i+1<messages.length()?messages.optJSONObject(i+1).optString("role"):"")+"|"+bot.optString("avatar")+"|"+bot.optString("accent"));
        int stable=0;while(stable<messageRows.size()&&stable<nextRows.size()&&stable<thread.getChildCount()&&messageRows.get(stable).equals(nextRows.get(stable)))stable++;if(thread.getChildCount()>stable)thread.removeViews(stable,thread.getChildCount()-stable);messageRows.clear();messageRows.addAll(nextRows);
        for(int i=stable;i<messages.length();i++){
            JSONObject message=messages.optJSONObject(i);
            boolean welcome=i==0&&message.optString("role").equals("system")&&message.optString("jobId").isEmpty();
            if(message.optString("role").equals("system")&&!welcome){
                bubble(message.optString("text"),false,true,true,message.optLong("time"));
            }else{
                boolean isUser=message.optString("role").equals("user");
                boolean isFirst=i==0||!messages.optJSONObject(i-1).optString("role").equals(message.optString("role"));
                boolean isLast=i==messages.length()-1||!messages.optJSONObject(i+1).optString("role").equals(message.optString("role"));
                bubble(message.optString("text"),isUser,isFirst,isLast,message.optLong("time"),message.optJSONArray("attachments"));
            }
        }
        JSONObject session=detail.optJSONObject("session");
        if(session!=null){
            JSONObject streaming=session.optJSONObject("streaming");
            if(streaming!=null){
                StringBuilder output=new StringBuilder();JSONArray parts=streaming.optJSONArray("content");
                if(parts!=null)for(int i=0;i<parts.length();i++)if(parts.optJSONObject(i).optString("type").equals("text"))output.append(parts.optJSONObject(i).optString("text"));
                if(output.length()>0)bubble(output.toString(),false,true,true);
            }
            JSONArray history=session.optJSONArray("progressHistory");if(history!=null&&history.length()>0){TextView earlier=muted("Earlier activity ("+history.length()+" runs)",12);earlier.setOnClickListener(v->{AgentSheet sheet=new AgentSheet(this,"Activity history");for(int i=history.length()-1;i>=0;i--){JSONObject run=history.optJSONObject(i);JSONArray calls=run.optJSONArray("tools");Button item=button(sheet.content,run.optString("status")+" - "+(calls==null?0:calls.length())+" tools",()->showRunDetails(run),false);}sheet.show();});thread.addView(earlier);}renderRunActivity(session.optJSONObject("progress"));
            JSONArray approvals=session.optJSONArray("approvals");
            if(approvals!=null)for(int i=0;i<approvals.length();i++){
                JSONObject approval=approvals.optJSONObject(i);
                thread.addView(text("Allow "+approval.optString("tool")+"?\n"+approval.opt("args"),12));
                LinearLayout actions=row();thread.addView(actions);
                for(boolean allow:new boolean[]{true,false})button(actions,allow?"Allow":"Deny",()->request("POST","/approvals/"+approval.optString("id"),json("allow",allow),v->refresh(false)),allow);
            }
        }
        JSONObject phone=detail.optJSONObject("mobileTask");
        if(phone!=null&&phone.optJSONObject("question")!=null){
            JSONObject question=phone.optJSONObject("question");bubble(question.optString("text"),false,true,true);
            EditText reply=new EditText(this);AgentStyle.input(reply);reply.setHint("Reply to your bot...");thread.addView(reply);
            button(thread,"Send reply",()->{
                String answer=reply.getText().toString().trim();if(answer.isEmpty())return;
                startForegroundService(new Intent(this,MobileOverlayService.class).putExtra("taskId",phone.optString("id")).putExtra("expand",true));
                main.postDelayed(()->request("POST","/mobile/tasks/"+phone.optString("id")+"/answer",json("questionId",question.optString("id"),"text",answer),v->refresh(false)),400);
            },true);
        }
        BotBrowserInstance botBrowser = BotBrowserManager.get().get(selected);
        if(botBrowser!=null&&botBrowser.isWaitingForHuman()){
            LinearLayout handoff=column();
            handoff.setPadding(dp(14),dp(12),dp(14),dp(12));
            handoff.setBackground(AgentStyle.surface(this,0x28FF9500,16,true));
            LinearLayout.LayoutParams hlp=new LinearLayout.LayoutParams(-1,-2);hlp.setMargins(0,dp(6),0,dp(6));
            handoff.setLayoutParams(hlp);
            TextView title=text("⚠️ Bot needs your help in Browser",13);title.setTypeface(AgentStyle.font(this),Typeface.BOLD);handoff.addView(title);
            TextView reason=muted(botBrowser.getHumanRequestReason(),12);reason.setPadding(dp(8),0,dp(8),dp(6));handoff.addView(reason);
            Button takeControl=button(handoff,"Open Browser & Take Control",()->showScreen("Browser"),true);
            takeControl.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0xFFFF9500));
            thread.addView(handoff);
        }
        JSONArray jobs=detail.optJSONArray("jobs");boolean busy=false,paused=false,needsPhoneAccess=false;currentJob=null;
        if(jobs!=null)for(int i=0;i<jobs.length();i++){
            JSONObject job=jobs.optJSONObject(i);String status=job.optString("status");
            if(Arrays.asList("completed","cancelled","failed").contains(status))continue;
            busy|=Arrays.asList("running","arming","waiting").contains(status);if(currentJob==null&&Arrays.asList("running","arming","waiting").contains(status))currentJob=job;paused|=status.equals("paused");
            needsPhoneAccess|=job.optBoolean("phoneArming");
        }
        chatBusy=busy;updateComposerAction();if(headerAvatar!=null)headerAvatar.setWorking(busy);
        // The card says which page the bot is on, so it only belongs there while the bot is working.
        if(botBrowser!=null&&busy&&!botBrowser.getCurrentUrl().equals("about:blank")){
            LinearLayout liveChip=row();
            liveChip.setPadding(dp(14),dp(8),dp(10),dp(8));
            String pageTitle=botBrowser.getCurrentTitle();
            if(pageTitle==null||pageTitle.trim().isEmpty())pageTitle=botBrowser.getCurrentUrl();
            TextView liveText=text(pageTitle,12);
            liveText.setMaxWidth(dp(200));liveText.setSingleLine(true);liveText.setEllipsize(android.text.TextUtils.TruncateAt.END);
            liveChip.addView(liveText);
            Button viewBtn=button(liveChip,"View live",()->showScreen("Browser"),false);
            viewBtn.setTextSize(11);
            // The same liquid glass the activity card wears.
            View livePanel=GlassControls.wrap(liveChip,20f,false);
            LinearLayout.LayoutParams clp=new LinearLayout.LayoutParams(-2,-2);clp.setMargins(0,dp(4),0,dp(4));clp.gravity=Gravity.CENTER_HORIZONTAL;
            thread.addView(livePanel,clp);
        }
        if(needsPhoneAccess){thread.addView(muted("Enable phone permissions and unlock your device to continue.",12));button(thread,"Open Settings",this::showSetup,false);}
        if(busy){
            LinearLayout thinking=row();thinking.setClipChildren(false);thinking.setClipToPadding(false);WorkingAvatarView avatar=new WorkingAvatarView(this,bot,13);avatar.setWorking(true);
            thinking.addView(avatar,new LinearLayout.LayoutParams(dp(30),dp(30)));
            ShimmerTextView work=new ShimmerTextView(this,"Working");work.active(true);work.setPadding(dp(10),0,dp(10),0);thinking.addView(work);JSONObject progress=session==null?null:session.optJSONObject("progress");long started=progress==null?currentJob.optLong("created"):progress.optLong("started",currentJob.optLong("created"));thinking.addView(new ElapsedTimeView(this,started,System.currentTimeMillis(),true));
            thread.addView(thinking);
        }
        if(paused||!bot.optBoolean("enabled")){
            LinearLayout controls=row();thread.addView(controls);
            button(controls,"Resume bot",()->request("POST","/bots/"+selected+"/resume",json(),v->refresh(false)),false);
            if(paused)button(controls,"Settings",this::showSetup,false);
        }
        if(bot.optInt("intervalMinutes")>0)button(thread,"Run routine now",()->request("POST","/bots/"+selected+"/routine/run",json(),v->refresh(false)),false);
        chatScroll.finishUpdate();
    }
    String terminalScope(){return selected.isEmpty()?"root":selected;}
    String workspaceFilesTitle(){JSONObject bot=detail==null?null:detail.optJSONObject("bot");return (bot==null?"Workspace":bot.optString("name","Bot"))+" files";}
    private String toolLabel(JSONObject tool){
        String name=tool.optString("name").replace('_',' '),detail="";try{JSONObject args=new JSONObject(tool.optString("input","{}"));detail=args.optString("command",args.optString("path",args.optString("query",args.optString("url",""))));}catch(Exception ignored){}return detail.isEmpty()?name:detail.replaceAll("\\s+"," ").trim();
    }
    private void showFileChange(JSONObject change){
        AgentSheet sheet=new AgentSheet(this,change.optString("path"));TextView counts=text("+"+change.optInt("added")+" added  /  -"+change.optInt("removed")+" removed",13);sheet.content.addView(counts);
        String patch=change.optString("diff");android.text.SpannableString colored=new android.text.SpannableString(patch);int offset=0;for(String line:patch.split("\\n",-1)){int color=line.startsWith("+")? (AgentStyle.dark?0xff6ee7a0:0xff15783e):line.startsWith("-")?(AgentStyle.dark?0xfffda4af:0xffb42338):AgentStyle.TEXT;if(offset+line.length()<=colored.length())colored.setSpan(new android.text.style.ForegroundColorSpan(color),offset,offset+line.length(),0);offset+=line.length()+1;}
        TextView diff=text("",12);diff.setTypeface(Typeface.MONOSPACE);diff.setLetterSpacing(0);diff.setText(colored);diff.setTextIsSelectable(true);HorizontalScrollView scroll=new HorizontalScrollView(this);scroll.addView(diff);sheet.content.addView(scroll);if(change.optBoolean("truncated"))sheet.content.addView(muted("Patch preview shortened. Line counts cover the full edit.",12));sheet.action("Done",sheet.dialog::dismiss,false);sheet.show();
    }
    private void addFileChanges(LinearLayout parent,JSONObject tool){
        JSONArray changes=tool.optJSONArray("changes");if(changes==null)return;for(int i=0;i<changes.length();i++){JSONObject change=changes.optJSONObject(i);LinearLayout file=row();file.setPadding(0,dp(8),0,dp(8));TextView path=text(change.optString("path"),12);path.setSingleLine(true);path.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);file.addView(path,new LinearLayout.LayoutParams(0,-2,1));TextView added=text("+"+change.optInt("added"),12);added.setTextColor(AgentStyle.dark?0xff6ee7a0:0xff15783e);added.setPadding(dp(8),0,dp(8),0);file.addView(added);TextView removed=text("-"+change.optInt("removed"),12);removed.setTextColor(AgentStyle.dark?0xfffda4af:0xffb42338);file.addView(removed);file.setContentDescription(change.optString("path")+", "+change.optInt("added")+" lines added, "+change.optInt("removed")+" removed. Open diff");file.setOnClickListener(v->showFileChange(change));parent.addView(file);}
    }
    private void showToolDetails(JSONObject tool){
        AgentSheet sheet=new AgentSheet(this,tool.optString("name"));sheet.content.addView(muted(tool.optString("status"),12));addFileChanges(sheet.content,tool);for(String field:new String[]{"input","output"})if(!tool.optString(field).isEmpty()){sheet.content.addView(text(field.equals("input")?"Input":"Output",14));TextView value=text(tool.optString(field),12);value.setTextIsSelectable(true);sheet.content.addView(value);}sheet.action("Done",sheet.dialog::dismiss,false);sheet.show();
    }
    private void showRunDetails(JSONObject progress){
        AgentSheet sheet=new AgentSheet(this,"Activity details");if(!progress.optString("thinking").isEmpty()){sheet.content.addView(text("Thinking",15));TextView thoughts=text(progress.optString("thinking"),12);thoughts.setTextIsSelectable(true);sheet.content.addView(thoughts);}JSONArray tools=progress.optJSONArray("tools");if(tools!=null)for(int i=0;i<tools.length();i++){JSONObject tool=tools.optJSONObject(i);Button call=button(sheet.content,toolLabel(tool)+" - "+tool.optString("status"),()->showToolDetails(tool),false);call.setMaxLines(2);}sheet.action("Done",sheet.dialog::dismiss,false);sheet.show();
    }
    private void renderRunActivity(JSONObject progress){
        if(progress==null)return;JSONArray tools=progress.optJSONArray("tools");String thinking=progress.optString("thinking");int count=tools==null?0:tools.length();if(count==0&&thinking.isEmpty())return;
        String key="activity-"+progress.optString("id");boolean working=progress.optString("status").equals("working"),expanded=working||getSharedPreferences("bot-activity",0).getBoolean(key,false);
        LinearLayout activity=column();activity.setPadding(dp(14),dp(12),dp(14),dp(12));LinearLayout header=row();ShimmerTextView heading=new ShimmerTextView(this,working?(thinking.isEmpty()?"Working":"Thinking"):"Activity");heading.active(working);heading.setTypeface(AgentStyle.font(this),Typeface.BOLD);heading.setTextSize(13);header.addView(heading,new LinearLayout.LayoutParams(0,-2,1));long started=progress.optLong("started",progress.optLong("updated"));header.addView(new ElapsedTimeView(this,started,progress.optLong("updated"),working));activity.addView(header);View.OnClickListener toggle=v->{if(working)showRunDetails(progress);else{getSharedPreferences("bot-activity",0).edit().putBoolean(key,!expanded).apply();renderThread();}};header.setOnClickListener(toggle);activity.setOnClickListener(toggle);
        if(expanded){
            if(!thinking.isEmpty()){TextView stream=muted(working?thinking.substring(Math.max(0,thinking.length()-1000)):thinking,12);stream.setPadding(0,dp(10),0,dp(6));stream.setMaxLines(4);stream.setEllipsize(android.text.TextUtils.TruncateAt.END);activity.addView(stream);stream.setOnClickListener(v->showRunDetails(progress));}
            int start=Math.max(0,count-4);if(start>0){TextView earlier=muted(start+" earlier tool calls",11);earlier.setPadding(0,dp(8),0,dp(6));earlier.setOnClickListener(v->showRunDetails(progress));activity.addView(earlier);}
            if(tools!=null)for(int i=start;i<count;i++){
                JSONObject tool=tools.optJSONObject(i);boolean running=tool.optString("status").equals("running");LinearLayout call=row();call.setPadding(0,dp(7),0,dp(7));if(running){ProgressBar pulse=new ProgressBar(this,null,android.R.attr.progressBarStyleSmall);pulse.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(AgentStyle.BLUE));call.addView(pulse,new LinearLayout.LayoutParams(dp(16),dp(16)));}else{TextView mark=muted(tool.optString("status").equals("error")?"!":"\u2022",12);mark.setPadding(0,0,0,0);mark.setGravity(Gravity.CENTER);call.addView(mark,new LinearLayout.LayoutParams(dp(16),dp(16)));}
                TextView label=running?new ShimmerTextView(this,toolLabel(tool)):muted(toolLabel(tool),12);if(label instanceof ShimmerTextView)((ShimmerTextView)label).active(true);label.setPadding(dp(10),0,dp(6),0);label.setSingleLine(true);label.setEllipsize(android.text.TextUtils.TruncateAt.END);call.addView(label,new LinearLayout.LayoutParams(0,-2,1));TextView state=muted(running?"Running":tool.optString("status").equals("done")?"Done":tool.optString("status"),10);state.setPadding(dp(4),0,0,0);call.addView(state);call.setOnClickListener(v->showToolDetails(tool));activity.addView(call);
            }
        }else activity.addView(muted(count>0?count+" tool calls - tap to expand":"Thinking saved - tap to expand",11));
        if(expanded&&tools!=null)for(int i=Math.max(0,count-8);i<count;i++)addFileChanges(activity,tools.optJSONObject(i));
        View panel=GlassControls.wrap(activity,20f,false);LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(!working&&!expanded?Math.min(dp(280),getResources().getDisplayMetrics().widthPixels-dp(72)):-1,-2);size.gravity=Gravity.CENTER_HORIZONTAL;size.setMargins(dp(12),dp(6),dp(12),dp(10));thread.addView(panel,size);
    }
    private void updateComposerAction(){
        if(composerAction==null||composer==null)return;boolean text=!composer.getText().toString().trim().isEmpty()||!pendingAttachments.isEmpty(),stop=chatBusy&&!text;composerAction.setSymbol(stop?"stop":"send");composerAction.setContentDescription(stop?"Stop current task":"Send to bot");composerAction.setEnabled(stop||text);
    }
    /** Opens the phone's own document and photo picker. */
    private void pickFiles(){
        try{
            filePicker.launch(FileAttachments.pickerTypes());
        }catch(Exception e){error(e);}
    }

    /** Reads the picked files, shrinks images, and shows what will be sent. */
    private void addAttachments(List<Uri> uris){
        if(uris==null||uris.isEmpty())return;
        io.execute(()->{
            ArrayList<PendingAttachment> fresh=new ArrayList<>();final String[] failure={null};
            for(Uri uri:uris){
                if(pendingAttachments.size()+fresh.size()>=FileAttachments.MAX_FILES){failure[0]="Attach at most "+FileAttachments.MAX_FILES+" files to one message";break;}
                try{fresh.add(FileAttachments.read(this,uri));}
                catch(IllegalArgumentException e){failure[0]=e.getMessage();}
                catch(Exception e){failure[0]="That file could not be read";}
            }
            main.post(()->{
                pendingAttachments.addAll(fresh);
                renderAttachmentChips();
                updateComposerAction();
                if(failure[0]!=null)Toast.makeText(this,failure[0],Toast.LENGTH_LONG).show();
                else if(!fresh.isEmpty())Toast.makeText(this,fresh.size()+(fresh.size()==1?" file attached":" files attached"),Toast.LENGTH_SHORT).show();
            });
        });
    }

    /** Draws the chips of the files that will travel with the next message. */
    private void renderAttachmentChips(){
        if(attachmentStrip==null)return;
        attachmentStrip.removeAllViews();
        attachmentStrip.setVisibility(pendingAttachments.isEmpty()?View.GONE:View.VISIBLE);
        HorizontalScrollView scroll=new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout chips=row();
        scroll.addView(chips);
        attachmentStrip.addView(scroll,new LinearLayout.LayoutParams(-1,-2));
        for(int i=0;i<pendingAttachments.size();i++){
            PendingAttachment file=pendingAttachments.get(i);
            LinearLayout chip=row();
            chip.setGravity(Gravity.CENTER_VERTICAL);
            chip.setPadding(dp(10),dp(6),dp(6),dp(6));
            chip.setBackground(AgentStyle.surface(this,AgentStyle.PANEL,16,true));
            TextView label=text((file.getKind().equals("image")?"🖼 ":"📎 ")+file.getName(),12);
            label.setSingleLine(true);label.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);label.setMaxWidth(dp(190));
            chip.addView(label);
            TextView remove=text("✕",13);remove.setContentDescription("Remove "+file.getName());remove.setPadding(dp(8),0,dp(6),0);
            chip.addView(remove);
            LinearLayout.LayoutParams chipParams=new LinearLayout.LayoutParams(-2,-2);
            chipParams.setMargins(0,0,dp(6),0);
            chips.addView(chip,chipParams);
            int index=i;
            remove.setOnClickListener(v->{pendingAttachments.remove(index);renderAttachmentChips();updateComposerAction();});
        }
    }

    private void handleComposerAction(){
        if(chatBusy&&composer!=null&&composer.getText().toString().trim().isEmpty()&&pendingAttachments.isEmpty()){if(currentJob!=null)request("POST","/bots/"+selected+"/jobs/"+currentJob.optString("id")+"/cancel",json(),value->refresh(false));}else send();
    }
    private void markChatRead(){
        if(!visible||!isChatLikeScreen()||selected.isEmpty()||detail==null||!follow||!pendingRead.isEmpty())return;
        JSONArray messages=detail.optJSONArray("messages");JSONObject bot=detail.optJSONObject("bot");if(messages==null||messages.length()==0||bot==null)return;
        String id=messages.optJSONObject(messages.length()-1).optString("id");if(id.isEmpty()||id.equals(bot.optString("lastReadMessageId")))return;
        pendingRead=id;requestQuiet("POST","/bots/"+selected+"/read",json("messageId",id),value->pendingRead="",()->pendingRead="");
    }
    private int accent(String value){try{return android.graphics.Color.parseColor(value);}catch(Exception e){return 0xff007AFF;}}
    private void editBot(JSONObject bot){
        boolean create=bot==null;

        AgentSheet sheet=new AgentSheet(this,create?"Create a bot":"Bot profile");
        LinearLayout form=sheet.content;
        final boolean[] appearanceChanged={create};

        final String[] selectedShape={create?"cat":"cercle"};
        final String[] selectedColor={create?"#ff6a1a":bot.optString("accent","#3b82f6")};
        final String[] selectedExpression={create?"heureux":"neutre"};
        final String[] selectedMaterial={create?"fluffy":"flat"};
        final int[] selectedDepth={7};

        if(!create&&bot.optString("avatar").startsWith("bloub:")){
            String[] parts=bot.optString("avatar").split(":");
            if(parts.length>1&&!parts[1].isEmpty())selectedShape[0]=parts[1];
            if(parts.length>2&&!parts[2].isEmpty())selectedExpression[0]=parts[2];
            if(parts.length>3&&!parts[3].isEmpty())selectedMaterial[0]=parts[3];
            if(parts.length>4){try{selectedDepth[0]=Math.max(0,Math.min(14,Integer.parseInt(parts[4])));}catch(Exception ignored){}}
            selectedColor[0]=bot.optString("accent","#3b82f6");
        }

        // Live Hero Avatar Preview Stage + Randomize button (BuaBot style)
        FrameLayout previewBox=new FrameLayout(this);
        previewBox.setBackground(AgentStyle.surface(this,AgentStyle.PANEL,20,true));
        previewBox.setPadding(dp(12),dp(12),dp(12),dp(12));
        BloubView bloubPreview=new BloubView(this);
        bloubPreview.setShapeId(selectedShape[0]);
        bloubPreview.setColorHex(selectedColor[0]);
        bloubPreview.setExpressionId(selectedExpression[0]);
        bloubPreview.setMaterialId(selectedMaterial[0]);
        bloubPreview.setDepthLevel(selectedDepth[0]);
        previewBox.addView(bloubPreview,new FrameLayout.LayoutParams(dp(108),dp(108),Gravity.CENTER));

        TextView randomBtn=text("Random",11);
        randomBtn.setPadding(dp(10),dp(5),dp(10),dp(5));
        randomBtn.setTypeface(AgentStyle.font(this),Typeface.BOLD);
        randomBtn.setTextColor(AgentStyle.TEXT);
        randomBtn.setBackground(AgentStyle.surface(this,AgentStyle.BACK,12,true));
        previewBox.addView(randomBtn,new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.END));

        LinearLayout.LayoutParams previewParams=new LinearLayout.LayoutParams(-1,dp(136));
        previewParams.bottomMargin=dp(10);
        form.addView(previewBox,previewParams);

        // References for UI sync callbacks
        List<LinearLayout> shapeCards=new ArrayList<>();
        List<BloubView> shapeThumbs=new ArrayList<>();
        List<TextView> matChips=new ArrayList<>();
        List<FrameLayout> colorDots=new ArrayList<>();
        List<TextView> expChips=new ArrayList<>();
        final TextView[] depthLabelRef={null};
        final SeekBar[] depthBarRef={null};

        Runnable syncVisualUi=()->{
            bloubPreview.setShapeId(selectedShape[0]);
            bloubPreview.setColorHex(selectedColor[0]);
            bloubPreview.setExpressionId(selectedExpression[0]);
            bloubPreview.setMaterialId(selectedMaterial[0]);
            bloubPreview.setDepthLevel(selectedDepth[0]);

            List<BloubView.Companion.ShapeOption> shapes=BloubView.Companion.getSHAPES();
            for(int i=0;i<shapeCards.size()&&i<shapes.size();i++){
                boolean sel=shapes.get(i).getId().equals(selectedShape[0]);
                shapeCards.get(i).setBackground(AgentStyle.surface(this,sel?0x333B82F6:AgentStyle.PANEL,14,sel));
                shapeThumbs.get(i).setColorHex(selectedColor[0]);
                shapeThumbs.get(i).setMaterialId(selectedMaterial[0]);
                shapeThumbs.get(i).setDepthLevel(selectedDepth[0]);
            }
            List<BloubView.Companion.MaterialOption> mats=BloubView.Companion.getMATERIALS();
            for(int i=0;i<matChips.size()&&i<mats.size();i++){
                boolean sel=mats.get(i).getId().equals(selectedMaterial[0]);
                matChips.get(i).setBackground(AgentStyle.surface(this,sel?AgentStyle.BLUE:AgentStyle.PANEL,14,false));
                matChips.get(i).setTextColor(sel?0xFFFFFFFF:AgentStyle.MUTED);
            }
            List<BloubView.Companion.ColorOption> cols=BloubView.Companion.getCOLORS();
            for(int i=0;i<colorDots.size()&&i<cols.size();i++){
                boolean sel=cols.get(i).getHex().equalsIgnoreCase(selectedColor[0]);
                colorDots.get(i).setBackground(AgentStyle.surface(this,sel?0xFFFFFFFF:0x00000000,18,false));
            }
            List<BloubView.Companion.ExpressionOption> exps=BloubView.Companion.getEXPRESSIONS();
            for(int i=0;i<expChips.size()&&i<exps.size();i++){
                boolean sel=exps.get(i).getId().equals(selectedExpression[0]);
                expChips.get(i).setBackground(AgentStyle.surface(this,sel?AgentStyle.BLUE:AgentStyle.PANEL,14,false));
                expChips.get(i).setTextColor(sel?0xFFFFFFFF:AgentStyle.MUTED);
            }
            if(depthLabelRef[0]!=null)depthLabelRef[0].setText("3D Depth ("+selectedDepth[0]+")");
            if(depthBarRef[0]!=null&&depthBarRef[0].getProgress()!=selectedDepth[0])depthBarRef[0].setProgress(selectedDepth[0]);
        };

        randomBtn.setOnClickListener(v->{
            java.util.Random rng=new java.util.Random();
            List<BloubView.Companion.ShapeOption> shapes=BloubView.Companion.getSHAPES();
            List<BloubView.Companion.ColorOption> cols=BloubView.Companion.getCOLORS();
            List<BloubView.Companion.MaterialOption> mats=BloubView.Companion.getMATERIALS();
            List<BloubView.Companion.ExpressionOption> exps=BloubView.Companion.getEXPRESSIONS();
            appearanceChanged[0]=true;
            selectedShape[0]=shapes.get(rng.nextInt(shapes.size())).getId();
            selectedColor[0]=cols.get(rng.nextInt(cols.size())).getHex();
            selectedMaterial[0]=mats.get(rng.nextInt(mats.size())).getId();
            selectedExpression[0]=exps.get(rng.nextInt(Math.min(6,exps.size()))).getId();
            selectedDepth[0]=5+rng.nextInt(7);
            syncVisualUi.run();
        });

        EditText name=field(form,"Name",create?"":bot.optString("name"),false);

        // Material selector: Fluffy / Glass / Flat
        form.addView(text("Material",13));
        LinearLayout matRow=row();
        matRow.setPadding(0,dp(4),0,dp(8));
        form.addView(matRow);
        for(BloubView.Companion.MaterialOption mat:BloubView.Companion.getMATERIALS()){
            TextView chip=text(mat.getLabel(),12);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(dp(10),dp(8),dp(10),dp(8));
            chip.setTypeface(AgentStyle.font(this),Typeface.BOLD);
            boolean sel=selectedMaterial[0].equals(mat.getId());
            chip.setBackground(AgentStyle.surface(this,sel?AgentStyle.BLUE:AgentStyle.PANEL,14,false));
            chip.setTextColor(sel?0xFFFFFFFF:AgentStyle.MUTED);
            chip.setOnClickListener(v->{
                appearanceChanged[0]=true;
                selectedMaterial[0]=mat.getId();
                syncVisualUi.run();
            });
            matChips.add(chip);
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1);
            lp.setMargins(dp(3),0,dp(3),0);
            matRow.addView(chip,lp);
        }

        // 3D Depth slider (0..14)
        TextView depthLabel=text("3D Depth ("+selectedDepth[0]+")",13);
        depthLabelRef[0]=depthLabel;
        form.addView(depthLabel);
        SeekBar depthBar=new SeekBar(this);
        depthBar.setMax(14);
        depthBar.setProgress(selectedDepth[0]);
        depthBarRef[0]=depthBar;
        depthBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar bar,int progress,boolean fromUser){
                if(fromUser){
                    appearanceChanged[0]=true;
                    selectedDepth[0]=progress;
                    depthLabel.setText("3D Depth ("+progress+")");
                    bloubPreview.setDepthLevel(progress);
                }
            }
            public void onStartTrackingTouch(SeekBar bar){}
            public void onStopTrackingTouch(SeekBar bar){syncVisualUi.run();}
        });
        LinearLayout.LayoutParams depthParams=new LinearLayout.LayoutParams(-1,-2);
        depthParams.bottomMargin=dp(6);
        form.addView(depthBar,depthParams);

        // Avatar Shapes Gallery (all 21 BuaBot open-bot-avatar characters + 7 classic Bloub shapes in a compact 2-row carousel)
        List<BloubView.Companion.ShapeOption> allShapes=BloubView.Companion.getSHAPES();
        form.addView(text("Avatar Shapes ("+allShapes.size()+")",13));
        HorizontalScrollView shapeScroll=new HorizontalScrollView(this);
        shapeScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout shapeRowsWrap=column();
        shapeRowsWrap.setPadding(dp(2),dp(4),dp(2),dp(8));
        LinearLayout topShapeRow=row();
        LinearLayout botShapeRow=row();
        shapeRowsWrap.addView(topShapeRow);
        shapeRowsWrap.addView(botShapeRow);
        shapeScroll.addView(shapeRowsWrap);
        form.addView(shapeScroll);

        int half=(allShapes.size()+1)/2;
        for(int idx=0;idx<allShapes.size();idx++){
            BloubView.Companion.ShapeOption opt=allShapes.get(idx);
            LinearLayout card=column();
            card.setGravity(Gravity.CENTER_HORIZONTAL);
            card.setPadding(dp(6),dp(6),dp(6),dp(5));
            boolean sel=selectedShape[0].equals(opt.getId());
            card.setBackground(AgentStyle.surface(this,sel?0x333B82F6:AgentStyle.PANEL,14,sel));

            BloubView thumb=new BloubView(this);
            thumb.setShapeId(opt.getId());
            thumb.setColorHex(selectedColor[0]);
            thumb.setExpressionId("heureux");
            thumb.setMaterialId(selectedMaterial[0]);
            thumb.setDepthLevel(selectedDepth[0]);
            card.addView(thumb,new LinearLayout.LayoutParams(dp(40),dp(40)));

            TextView label=text(opt.getLabel(),10);
            label.setSingleLine(true);
            label.setEllipsize(TextUtils.TruncateAt.END);
            label.setGravity(Gravity.CENTER);
            label.setTextColor(AgentStyle.TEXT);
            card.addView(label,new LinearLayout.LayoutParams(dp(64),-2));

            card.setOnClickListener(v->{
                appearanceChanged[0]=true;
                selectedShape[0]=opt.getId();
                syncVisualUi.run();
            });
            shapeCards.add(card);
            shapeThumbs.add(thumb);
            LinearLayout.LayoutParams cardLp=new LinearLayout.LayoutParams(dp(74),-2);
            cardLp.setMargins(dp(3),dp(3),dp(3),dp(3));
            (idx<half?topShapeRow:botShapeRow).addView(card,cardLp);
        }

        // Body Color Swatches (BuaBot palette + Ink)
        form.addView(text("Body Color",13));
        HorizontalScrollView colorScroll=new HorizontalScrollView(this);
        colorScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout colorRow=row();
        colorRow.setPadding(dp(2),dp(4),dp(2),dp(8));
        colorScroll.addView(colorRow);
        form.addView(colorScroll);

        for(BloubView.Companion.ColorOption opt:BloubView.Companion.getCOLORS()){
            FrameLayout dotContainer=new FrameLayout(this);
            int parsed;
            try{parsed=android.graphics.Color.parseColor(opt.getHex());}catch(Exception e){parsed=0xFF3B82F6;}
            dotContainer.setBackground(AgentStyle.surface(this,selectedColor[0].equalsIgnoreCase(opt.getHex())?0xFFFFFFFF:0x00000000,18,false));
            dotContainer.setPadding(dp(3),dp(3),dp(3),dp(3));

            View innerDot=new View(this);
            innerDot.setBackground(AgentStyle.surface(this,parsed,15,false));
            dotContainer.addView(innerDot,new FrameLayout.LayoutParams(dp(28),dp(28),Gravity.CENTER));

            dotContainer.setOnClickListener(v->{
                appearanceChanged[0]=true;
                selectedColor[0]=opt.getHex();
                syncVisualUi.run();
            });
            colorDots.add(dotContainer);
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(dp(36),dp(36));
            lp.rightMargin=dp(6);
            colorRow.addView(dotContainer,lp);
        }

        // Expression / Mood
        form.addView(text("Expression",13));
        HorizontalScrollView expScroll=new HorizontalScrollView(this);
        expScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout expRow=row();
        expRow.setPadding(dp(2),dp(4),dp(2),dp(8));
        expScroll.addView(expRow);
        form.addView(expScroll);

        for(BloubView.Companion.ExpressionOption opt:BloubView.Companion.getEXPRESSIONS()){
            TextView chip=text(opt.getLabel(),12);
            chip.setPadding(dp(12),dp(6),dp(12),dp(6));
            chip.setTypeface(AgentStyle.font(this),Typeface.BOLD);
            boolean sel=selectedExpression[0].equals(opt.getId());
            chip.setBackground(AgentStyle.surface(this,sel?AgentStyle.BLUE:AgentStyle.PANEL,14,false));
            chip.setTextColor(sel?0xFFFFFFFF:AgentStyle.MUTED);
            chip.setOnClickListener(v->{
                appearanceChanged[0]=true;
                selectedExpression[0]=opt.getId();
                syncVisualUi.run();
            });
            expChips.add(chip);
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-2,-2);
            lp.rightMargin=dp(6);
            expRow.addView(chip,lp);
        }

        // The model this bot runs on, and the owner's own instructions for it.
        final String[] chosenModel={bot==null?"":bot.optString("model","")};
        TextView modelRow=text("Model: "+(chosenModel[0].isEmpty()?"Default":chosenModel[0]),14);
        modelRow.setPadding(dp(10),dp(10),dp(10),dp(10));form.addView(modelRow);
        modelRow.setOnClickListener(v->pickModel(picked->{chosenModel[0]=picked;modelRow.setText("Model: "+(picked.isEmpty()?"Default":picked));}));
        EditText role=field(form,"Instructions",create?"":bot.optString("role"),false);
        role.setSingleLine(false);
        role.setMinLines(3);
        role.setGravity(Gravity.TOP);
        role.setHint("What should this bot help you with?");
        EditText custom=field(form,"Custom instructions",create?"":bot.optString("systemPrompt",""),false);
        custom.setSingleLine(false);custom.setMinLines(2);custom.setGravity(Gravity.TOP);
        TextView customHint=muted("Added after the built-in instructions, before memory.",12);customHint.setPadding(dp(2),0,dp(2),dp(6));form.addView(customHint);
        // Shared memory: on by default, so every bot knows what the others were told.
        CheckBox sharedMemorySwitch=new CheckBox(this);sharedMemorySwitch.setText("Shared memory");sharedMemorySwitch.setTextColor(AgentStyle.TEXT);sharedMemorySwitch.setChecked(!(bot!=null&&bot.optBoolean("isolatedMemory",false)));form.addView(sharedMemorySwitch);
        TextView sharedHint=muted("Shares facts across all bots. Turn it off to keep this bot's memory private.",12);sharedHint.setPadding(dp(2),0,dp(2),dp(6));form.addView(sharedHint);

        if(create){
            form.addView(text("Start from a template",13));
            HorizontalScrollView tplScroll=new HorizontalScrollView(this);
            tplScroll.setHorizontalScrollBarEnabled(false);
            LinearLayout presets=row();presets.setPadding(0,dp(2),0,dp(8));
            tplScroll.addView(presets);
            form.addView(tplScroll);
            marketplaceRequest("GET","/bots/templates",null,value->{
                if(!(value instanceof JSONArray))return;JSONArray templates=(JSONArray)value;
                for(int i=0;i<templates.length();i++){JSONObject template=templates.optJSONObject(i);if(template==null)continue;
                    TextView chip=text(template.optString("name"),12);chip.setPadding(dp(12),dp(6),dp(12),dp(6));chip.setTypeface(AgentStyle.font(this),Typeface.BOLD);
                    chip.setBackground(AgentStyle.surface(this,AgentStyle.PANEL,14,false));chip.setTextColor(AgentStyle.MUTED);
                    chip.setOnClickListener(v->{
                        name.setText(template.optString("name"));
                        role.setText(template.optString("role"));
                        String tplAvatar=template.optString("avatar","");
                        String tplAccent=template.optString("accent","");
                        if(tplAvatar.startsWith("bloub:")){
                            String[] parts=tplAvatar.split(":");
                            appearanceChanged[0]=true;
                            if(parts.length>1&&!parts[1].isEmpty())selectedShape[0]=parts[1];
                            if(parts.length>2&&!parts[2].isEmpty())selectedExpression[0]=parts[2];
                            if(parts.length>3&&!parts[3].isEmpty())selectedMaterial[0]=parts[3];
                            if(parts.length>4){try{selectedDepth[0]=Math.max(0,Math.min(14,Integer.parseInt(parts[4])));}catch(Exception ignored){}}
                        }
                        if(!tplAccent.isEmpty())selectedColor[0]=tplAccent;
                        syncVisualUi.run();
                        for(int c=0;c<presets.getChildCount();c++){View other=presets.getChildAt(c);if(other instanceof TextView){((TextView)other).setBackground(AgentStyle.surface(this,other==chip?AgentStyle.BLUE:AgentStyle.PANEL,14,false));((TextView)other).setTextColor(other==chip?0xFFFFFFFF:AgentStyle.MUTED);}}
                    });
                    LinearLayout.LayoutParams chipParams=new LinearLayout.LayoutParams(-2,-2);chipParams.rightMargin=dp(6);presets.addView(chip,chipParams);}
            },error->{});
        }

        final boolean[] submitted={false};
        final Dialog[] dialogRef={sheet.dialog};

        final Runnable submit=()->{
            if(submitted[0])return;
            if(name.getText().toString().trim().isEmpty()){name.setError("Enter a bot name");return;}
            submitted[0]=true;
            String avatarStr=!create&&!appearanceChanged[0]
                ?bot.optString("avatar")
                :BloubView.encodeAvatarSpec(selectedShape[0],selectedExpression[0],selectedMaterial[0],selectedDepth[0]);
            String accentStr=selectedColor[0];

            marketplaceRequest(create?"POST":"PUT",create?"/bots":"/bots/"+bot.optString("id"),
                json("name",name.getText().toString().trim(),
                     "role",role.getText().toString().trim(),
                     "avatar",avatarStr,
                     "accent",accentStr,
                     "kind","unified",
                     "allowShell",create||bot.optBoolean("allowShell",true),
                     "allowUrgent",create||bot.optBoolean("allowUrgent",true),
                     "isolatedMemory",!sharedMemorySwitch.isChecked(),
                     "model",chosenModel[0],
                     "systemPrompt",custom.getText().toString().trim(),
                     "dailyLimit",create?0:bot.optInt("dailyLimit",0)),
                result->{
                    if(dialogRef[0]!=null)try{dialogRef[0].dismiss();}catch(Exception ignored){}
                    open(((JSONObject)result).optString("id"));
                },error->{submitted[0]=false;AgentSheet.message(this,"Couldn't save bot",error);});
        };

        sheet.action(create?"Create bot":"Save",submit,true);sheet.action("Cancel",sheet.dialog::dismiss,false);sheet.show();
    }
    /** A long press on a bot pins it over other apps, opens it, or changes its preferences. */
    private void botLongPress(JSONObject bot){
        String id=bot.optString("id"),name=bot.optString("name");boolean pinned=MobileOverlayService.pinnedFor(id);
        String[] actions={pinned?"Dismiss floating bot":"Pin as floating bot","Open chat","Bot preferences"};
        new AlertDialog.Builder(this).setTitle(name).setItems(actions,(dialog,which)->{
            if(which==0){
                if(pinned){startForegroundService(new Intent(this,MobileOverlayService.class).setAction("close"));Toast.makeText(this,"Floating bot dismissed",Toast.LENGTH_SHORT).show();return;}
                if(!Settings.canDrawOverlays(this)){Toast.makeText(this,"Allow display over other apps, then pin again.",Toast.LENGTH_LONG).show();startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,Uri.parse("package:"+getPackageName())));return;}
                startForegroundService(new Intent(this,MobileOverlayService.class).putExtra("botId",id));
                Toast.makeText(this,name+" stays available over other apps",Toast.LENGTH_SHORT).show();
            }else if(which==1)open(id);
            else editBot(bot);
        }).show();
    }
    private void botOptions(JSONObject bot){
        LinearLayout form=column();form.setPadding(dp(16),dp(12),dp(16),dp(16));
        CheckBox shell=new CheckBox(this);shell.setText("Allow shell commands without asking");shell.setTextColor(AgentStyle.TEXT);shell.setChecked(bot.optBoolean("allowShell",true));form.addView(shell);
        CheckBox urgent=new CheckBox(this);urgent.setText("Allow ringing priority alerts");urgent.setTextColor(AgentStyle.TEXT);urgent.setChecked(bot.optBoolean("allowUrgent",true));form.addView(urgent);
        EditText interval=field(form,"Routine interval in minutes - 0 = off",bot.optString("intervalMinutes","0"),false),routine=field(form,"Routine task",bot.optString("heartbeat"),false);
        routine.setSingleLine(false);
        button(form,"Remove bot",()->new AlertDialog.Builder(this).setTitle("Remove this bot?").setMessage("Its workspace files will be kept.").setPositiveButton("Remove",(d,n)->request("DELETE","/bots/"+bot.optString("id"),null,v->open(""))).setNegativeButton("Cancel",null).show(),false);
        new AlertDialog.Builder(this).setTitle("Bot preferences").setView(form).setPositiveButton("Save",(d,n)->{
            try{request("PUT","/bots/"+bot.optString("id"),json("allowShell",shell.isChecked(),"allowUrgent",urgent.isChecked(),"dailyLimit",0,"intervalMinutes",Integer.parseInt(interval.getText().toString()),"heartbeat",routine.getText().toString()),v->refresh(false));}catch(Exception e){error(e);}
        }).setNegativeButton("Cancel",null).show();
    }
    private void selectConnections(){
        if(detail==null)return;JSONObject bot=detail.optJSONObject("bot");
        JSONArray all=state.optJSONArray("connectors"),current=bot.optJSONArray("connectors");
        LinearLayout form=column();Map<String,CheckBox> choices=new LinkedHashMap<>();
        if(all!=null)for(int i=0;i<all.length();i++){
            JSONObject connection=all.optJSONObject(i);CheckBox check=new CheckBox(this);check.setText(connection.optString("name"));check.setTextColor(AgentStyle.TEXT);check.setChecked(current!=null&&current.toString().contains(connection.optString("id")));form.addView(check);choices.put(connection.optString("id"),check);
        }
        button(form,"Manage MCP connections",this::connections,false);
        new AlertDialog.Builder(this).setTitle("Tools for "+bot.optString("name")).setView(form).setPositiveButton("Save",(d,n)->{
            JSONArray ids=new JSONArray();for(Map.Entry<String,CheckBox> entry:choices.entrySet())if(entry.getValue().isChecked())ids.put(entry.getKey());
            request("PUT","/bots/"+bot.optString("id"),json("connectors",ids),v->refresh(false));
        }).setNegativeButton("Cancel",null).show();
    }
    private boolean accessibility(){return com.artemis.helper.ArtemisAccessibilityService.getInstance()!=null;}
    private void permissionRow(LinearLayout content,String title,String status,Runnable action,int icon){
        LinearLayout item=row();item.setPadding(dp(8),dp(18),dp(8),dp(18));
        if(icon!=0){ImageView glyph=new ImageView(this);glyph.setImageResource(icon);glyph.setColorFilter(AgentStyle.MUTED);glyph.setPadding(dp(3),dp(3),dp(3),dp(3));item.addView(glyph,new LinearLayout.LayoutParams(dp(32),dp(32)));}
        LinearLayout labels=column();labels.addView(text(title,16));
        TextView state=muted(status,12);
        if(status.startsWith("Allowed")||status.equals("Unrestricted"))state.setTextColor(AgentStyle.GREEN);
        else if(status.startsWith("Not ")||status.contains("Restricted"))state.setTextColor(AgentStyle.RED);
        labels.addView(state);
        item.addView(labels,new LinearLayout.LayoutParams(0,-2,1));if(action!=null){item.addView(muted(">",20));item.setOnClickListener(v->action.run());}content.addView(item);View line=new View(this);line.setBackgroundColor(AgentStyle.BORDER);content.addView(line,new LinearLayout.LayoutParams(-1,dp(1)));
    }
    void permissionSettings(LinearLayout content){
        content.addView(muted("Android permissions apply to all bots. Phone actions need an unlocked screen. Shell and priority alerts are enabled by default in new bots.",13));
        boolean notifications=getSystemService(NotificationManager.class).areNotificationsEnabled();
        permissionRow(content,"Notifications & replies",notifications?"Allowed":"Not allowed",()->{if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED)requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},1);else startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE,getPackageName()));},R.drawable.lucide_bell);
        if(Build.VERSION.SDK_INT>=34)permissionRow(content,"Full-screen priority alerts",getSystemService(NotificationManager.class).canUseFullScreenIntent()?"Allowed":"Not allowed",()->startActivity(new Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,Uri.parse("package:"+getPackageName()))),R.drawable.lucide_picture_in_picture);
        permissionRow(content,"Phone accessibility",accessibility()?"Allowed":"Not allowed",()->startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)),R.drawable.lucide_accessibility);
        permissionRow(content,"Floating island",Settings.canDrawOverlays(this)?"Allowed":"Not allowed",()->startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,Uri.parse("package:"+getPackageName()))),R.drawable.lucide_layers);
        boolean unrestricted=getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName());permissionRow(content,"Background battery access",unrestricted?"Unrestricted":"Restricted by Android",()->startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)),R.drawable.lucide_battery);
        permissionRow(content,"Approximate location",BotLocationService.enabled(this)&&BotLocationService.permitted(this)?"Allowed - shared for nearby requests":"Not enabled",()->{if(BotLocationService.enabled(this)){BotLocationService.disable(this);showSettingsPage("Permissions");}else if(BotLocationService.permitted(this)){BotLocationService.enable(this);showSettingsPage("Permissions");}else requestPermissions(new String[]{android.Manifest.permission.ACCESS_COARSE_LOCATION},61);},R.drawable.lucide_map_pin);
        content.addView(muted("Location is optional. When enabled, a bot can share your approximate position with your selected model for local questions. No background location permission is requested.",12));
        permissionRow(content,"Android voice data","Manage installed offline voices",()->{try{startActivity(new Intent(android.speech.tts.TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA));}catch(ActivityNotFoundException e){Toast.makeText(this,"Install an offline voice in Android text-to-speech settings",Toast.LENGTH_LONG).show();}},R.drawable.lucide_volume_2);
        content.addView(muted("Bots continue outside the app. Android can stop tasks after force-stop, shutdown or battery restrictions.",12));
        if(!getSharedPreferences("bot-setup",0).getBoolean("seen-v2",false))button(content,"Continue to Home",this::completeSetup,true);
    }
    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] results){super.onRequestPermissionsResult(request,permissions,results);if(request==61&&BotLocationService.permitted(this))BotLocationService.enable(this);if(screen.equals("Permissions"))showScreen("Permissions");}
    @Override public void onBackPressed(){if(isSpaceScreen()){selected="";detail=null;showScreen("Spaces");return;}if(settingsChild()){showScreen("Settings");return;}if(!screen.equals("Chat")){showScreen("Chat");return;}if(!selected.isEmpty())open("");else super.onBackPressed();}
    void checkForUpdates(boolean manual){
        if(manual)Toast.makeText(this,"Checking GitHub Releases…",Toast.LENGTH_SHORT).show();
        io.execute(()->{
            try{
                AppUpdater.ReleaseInfo release=AppUpdater.fetchLatestRelease();
                AppUpdater.markChecked(this);
                boolean mobileUse=AppUpdater.isMobileUseBuild(this);
                String current=AppUpdater.currentVersion(this);
                boolean newer=AppUpdater.isNewerVersion(current,release.getTagName());
                if(!manual&&(!newer||AppUpdater.isTagDismissed(this,release.getTagName())))return;
                main.post(()->{
                    if(!visible||isFinishing())return;
                    showUpdateSheet(release,current,mobileUse,newer);
                });
            }catch(Exception error){
                if(manual)main.post(()->Toast.makeText(this,"Couldn't check for updates: "+error.getMessage(),Toast.LENGTH_LONG).show());
            }
        });
    }
    private void showUpdateSheet(AppUpdater.ReleaseInfo release,String current,boolean mobileUse,boolean newer){
        String edition=mobileUse?"Mobile Use":"Standard";
        AgentSheet sheet=new AgentSheet(this,newer?"Update available: "+release.getTagName():"PockoBots is up to date");
        sheet.content.addView(muted("Installed: v"+current+" ("+edition+")\nLatest release: "+release.getTitle(),13));
        String notes=release.getNotes();
        if(!notes.isEmpty()){
            String trimmed=notes.length()>700?notes.substring(0,700)+"…":notes;
            TextView bodyView=muted(trimmed,12);bodyView.setPadding(0,dp(8),0,dp(8));sheet.content.addView(bodyView);
        }
        AppUpdater.ApkAsset matching=release.assetFor(mobileUse);
        if(matching!=null){
            String size=AppUpdater.formatSize(matching.getSizeBytes());
            String label=(newer?"Download & Install ":"Reinstall ")+release.getTagName()+(size.isEmpty()?"":" ("+size+")");
            sheet.action(label,()->{sheet.dialog.dismiss();startApkInstall(matching,mobileUse);},true);
        }else{
            sheet.content.addView(muted("No "+edition+" APK asset was found on this release.",12));
        }
        if(!mobileUse&&release.getMobileUseAsset()!=null){
            String mSize=AppUpdater.formatSize(release.getMobileUseAsset().getSizeBytes());
            sheet.action("Switch to Mobile Use edition"+(mSize.isEmpty()?"":" ("+mSize+")"),()->{
                sheet.dialog.dismiss();
                confirmMobileUseSideload(release,release.getMobileUseAsset());
            },false);
        }
        sheet.action("Open release on GitHub",()->{sheet.dialog.dismiss();openUrl(release.getHtmlUrl());},false);
        sheet.action(newer?"Later":"Close",()->{
            if(newer)AppUpdater.dismissTag(this,release.getTagName());
            sheet.dialog.dismiss();
        },false);
        sheet.show();
    }
    /** One-click flow for Standard users to download and sideload the Mobile Use edition in-place. */
    void sideloadMobileUse(){
        if(AppUpdater.isMobileUseBuild(this)){
            Toast.makeText(this,"You are already running the Mobile Use edition.",Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(this,"Fetching latest Mobile Use release…",Toast.LENGTH_SHORT).show();
        io.execute(()->{
            try{
                AppUpdater.ReleaseInfo release=AppUpdater.fetchLatestRelease();
                AppUpdater.ApkAsset mobileAsset=release.getMobileUseAsset();
                main.post(()->{
                    if(!visible||isFinishing())return;
                    if(mobileAsset==null){
                        AgentSheet.message(this,"Mobile Use APK unavailable","The latest GitHub release ("+release.getTagName()+") does not include a Mobile Use APK asset yet.");
                        return;
                    }
                    confirmMobileUseSideload(release,mobileAsset);
                });
            }catch(Exception error){
                main.post(()->Toast.makeText(this,"Couldn't fetch Mobile Use release: "+error.getMessage(),Toast.LENGTH_LONG).show());
            }
        });
    }
    private void confirmMobileUseSideload(AppUpdater.ReleaseInfo release,AppUpdater.ApkAsset mobileAsset){
        String size=AppUpdater.formatSize(mobileAsset.getSizeBytes());
        AgentSheet sheet=new AgentSheet(this,"Install Mobile Use edition");
        sheet.content.addView(muted("Downloads "+mobileAsset.getName()+(size.isEmpty()?"":" ("+size+")")+" directly from GitHub release "+release.getTagName()+" and upgrades in place — keeping all your bots, chats, projects, and settings.",13));
        TextView note=muted("Play Protect note: Mobile Use includes the on-device accessibility controller for phone automation. If Google Play Protect pauses the install, tap More details → Install anyway.",12);
        note.setPadding(0,dp(8),0,dp(8));sheet.content.addView(note);
        sheet.action("Download & Install Mobile Use",()->{sheet.dialog.dismiss();startApkInstall(mobileAsset,true);},true);
        sheet.action("Open release on GitHub",()->{sheet.dialog.dismiss();openUrl(release.getHtmlUrl());},false);
        sheet.action("Cancel",sheet.dialog::dismiss,false);
        sheet.show();
    }
    private void startApkInstall(AppUpdater.ApkAsset asset,boolean mobileUse){
        if(!AppUpdater.canInstallPackages(this)){
            pendingInstallAsset=asset;pendingInstallMobileUse=mobileUse;
            new AlertDialog.Builder(this)
                .setTitle("Allow app installs")
                .setMessage("Android needs permission for PockoBots to install APK updates. Turn on 'Allow from this source' and return here — the download will start automatically.")
                .setPositiveButton("Open settings",(d,w)->{
                    try{unknownSources.launch(AppUpdater.unknownSourcesIntent(this));}
                    catch(Exception e){Toast.makeText(this,"Open Android Settings > Install unknown apps for PockoBots",Toast.LENGTH_LONG).show();}
                })
                .setNegativeButton("Cancel",(d,w)->{pendingInstallAsset=null;})
                .show();
            return;
        }
        downloadAndInstallApk(asset,mobileUse);
    }
    private void downloadAndInstallApk(AppUpdater.ApkAsset asset,boolean mobileUse){
        java.util.concurrent.atomic.AtomicBoolean cancelled=new java.util.concurrent.atomic.AtomicBoolean(false);
        LinearLayout box=column();box.setPadding(dp(20),dp(14),dp(20),dp(8));
        TextView status=text("Downloading "+asset.getName()+"…",14);box.addView(status);
        android.widget.ProgressBar bar=new android.widget.ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);bar.setIndeterminate(asset.getSizeBytes()<=0);
        LinearLayout.LayoutParams barLp=new LinearLayout.LayoutParams(-1,-2);barLp.topMargin=dp(12);barLp.bottomMargin=dp(8);
        box.addView(bar,barLp);
        TextView detailText=muted(asset.getExpectedSha256().isEmpty()?"From github.com/"+AppUpdater.REPO:"SHA-256 verification enabled · github.com/"+AppUpdater.REPO,12);
        box.addView(detailText);
        AlertDialog dialog=new AlertDialog.Builder(this)
            .setTitle(mobileUse?"Downloading Mobile Use":"Downloading update")
            .setView(box)
            .setCancelable(false)
            .setNegativeButton("Cancel",(d,w)->cancelled.set(true))
            .show();
        io.execute(()->{
            try{
                File apk=AppUpdater.downloadApk(this,asset,cancelled,(downloaded,total)->main.post(()->{
                    if(!dialog.isShowing())return;
                    if(total>0){
                        int pct=(int)Math.min(100,(downloaded*100L)/total);
                        bar.setIndeterminate(false);bar.setProgress(pct);
                        status.setText("Downloading… "+pct+"% ("+AppUpdater.formatSize(downloaded)+" / "+AppUpdater.formatSize(total)+")");
                    }else{
                        status.setText("Downloading… "+AppUpdater.formatSize(downloaded));
                    }
                }));
                main.post(()->{
                    if(dialog.isShowing())dialog.dismiss();
                    try{
                        AppUpdater.installApk(this,apk);
                    }catch(Exception installError){
                        Toast.makeText(this,"Couldn't launch Android installer: "+installError.getMessage(),Toast.LENGTH_LONG).show();
                    }
                });
            }catch(Exception error){
                if(cancelled.get()){
                    main.post(()->{if(dialog.isShowing())dialog.dismiss();Toast.makeText(this,"Download cancelled",Toast.LENGTH_SHORT).show();});
                }else{
                    main.post(()->{if(dialog.isShowing())dialog.dismiss();AgentSheet.message(this,"Update failed",error.getMessage());});
                }
            }
        });
    }
    void openCustomConnections(){connections();}
    void openSkillsSheet(){
        marketplaceRequest("GET","/skills",null,value->{
            AgentSheet sheet=new AgentSheet(this,"Skills & / commands");JSONArray list=value instanceof JSONArray?(JSONArray)value:new JSONArray();
            for(int i=0;i<list.length();i++){
                JSONObject skill=list.optJSONObject(i);if(skill==null)continue;
                LinearLayout item=row();item.setPadding(dp(4),dp(12),dp(4),dp(12));LinearLayout labels=column();
                TextView title=text("/"+skill.optString("slug")+"  ·  "+skill.optString("name"),15);title.setTypeface(AgentStyle.font(this),Typeface.BOLD);
                labels.addView(title);
                labels.addView(muted(skill.optString("description").isEmpty()?skill.optString("prompt"):skill.optString("description"),12));
                item.addView(labels,new LinearLayout.LayoutParams(0,-2,1));item.addView(muted(">",18));
                item.setOnClickListener(v->{
                    sheet.dialog.dismiss();
                    AgentSheet act=new AgentSheet(this,"/"+skill.optString("slug"));
                    act.content.addView(muted(skill.optString("prompt"),13));
                    if(composer!=null&&!selected.isEmpty())act.action("Insert in chat",()->{act.dialog.dismiss();composer.setText("/"+skill.optString("slug")+" ");composer.setSelection(composer.getText().length());},true);
                    if(!skill.optBoolean("builtin")){
                        act.action("Edit",()->{act.dialog.dismiss();skillForm(skill);},false);
                        act.action("Delete",()->{act.dialog.dismiss();marketplaceRequest("DELETE","/skills/"+skill.optString("id"),null,r->{refresh(false);openSkillsSheet();},err->AgentSheet.message(this,"Couldn't delete skill",err));},false);
                    }
                    act.action("Close",act.dialog::dismiss,false);act.show();
                });
                sheet.content.addView(item);View line=new View(this);line.setBackgroundColor(AgentStyle.BORDER);sheet.content.addView(line,new LinearLayout.LayoutParams(-1,dp(1)));
            }
            sheet.action("New skill",()->{sheet.dialog.dismiss();skillForm(null);},true);
            sheet.action("Done",sheet.dialog::dismiss,false);sheet.show();
        },error->AgentSheet.message(this,"Couldn't load skills",error));
    }
    private void skillForm(JSONObject previous){
        AgentSheet sheet=new AgentSheet(this,previous==null?"New / skill":"Edit / skill");LinearLayout form=sheet.content;
        EditText slug=field(form,"Command slug (e.g. x-hooks)",previous==null?"":previous.optString("slug"),false);
        EditText name=field(form,"Display name",previous==null?"":previous.optString("name"),false);
        EditText desc=field(form,"Short description",previous==null?"":previous.optString("description"),false);
        EditText prompt=field(form,"Skill instructions",previous==null?"":previous.optString("prompt"),false);
        prompt.setSingleLine(false);prompt.setMinLines(4);prompt.setGravity(Gravity.TOP);
        TextView status=muted("",12);status.setVisibility(View.GONE);form.addView(status);
        Button save=sheet.action("Save skill",()->{},true);
        save.setOnClickListener(v->{
            JSONObject data=json("slug",slug.getText().toString().trim(),"name",name.getText().toString().trim(),"description",desc.getText().toString().trim(),"prompt",prompt.getText().toString().trim());
            if(previous!=null)try{data.put("id",previous.optString("id"));}catch(Exception ignored){}
            save.setEnabled(false);status.setVisibility(View.GONE);
            marketplaceRequest("POST","/skills",data,result->{sheet.dialog.dismiss();refresh(false);openSkillsSheet();},error->{save.setEnabled(true);status.setText(error);status.setVisibility(View.VISIBLE);});
        });
        sheet.action("Cancel",sheet.dialog::dismiss,false);sheet.show();
    }
    private static JSONObject parseKeyValueLines(String raw)throws Exception{
        JSONObject out=new JSONObject();
        if(raw==null||raw.trim().isEmpty())return out;
        for(String line:raw.split("\\r?\\n")){
            String trimmed=line.trim();if(trimmed.isEmpty()||trimmed.startsWith("#"))continue;
            int eq=trimmed.indexOf('=');if(eq<=0)throw new IllegalArgumentException("Use KEY=VALUE on each line: "+trimmed);
            out.put(trimmed.substring(0,eq).trim(),trimmed.substring(eq+1).trim());
        }
        return out;
    }
    private void connections(){
        marketplaceRequest("GET","/connectors",null,value->{
            AgentSheet sheet=new AgentSheet(this,"Custom MCP & APIs");JSONArray list=(JSONArray)value;int count=0;
            for(int i=0;i<list.length();i++){
                JSONObject connection=list.optJSONObject(i);if(!connection.optString("marketplaceId").isEmpty())continue;count++;
                String tr=connection.optString("transport");
                String subtitle=tr.equals("rest")?"REST API · "+connection.optString("url"):tr.equals("http")?"HTTP MCP · "+connection.optString("url"):"Local MCP · "+connection.optString("command");
                LinearLayout item=row();item.setPadding(dp(4),dp(14),dp(4),dp(14));LinearLayout labels=column();TextView name=text(connection.optString("name"),16);name.setTypeface(AgentStyle.font(this),Typeface.BOLD);labels.addView(name);labels.addView(muted(subtitle,12));item.addView(labels,new LinearLayout.LayoutParams(0,-2,1));item.addView(muted(">",18));sheet.content.addView(item);item.setOnClickListener(v->{sheet.dialog.dismiss();connectionActions(connection);});View line=new View(this);line.setBackgroundColor(AgentStyle.BORDER);sheet.content.addView(line,new LinearLayout.LayoutParams(-1,dp(1)));
            }
            if(count==0)sheet.content.addView(muted("No custom connections yet. Add a Custom REST API, HTTP MCP endpoint, or local MCP command.",14));
            sheet.action("Add Custom API",()->{sheet.dialog.dismiss();connectionForm(null,"rest");},true);
            sheet.action("Add MCP server",()->{sheet.dialog.dismiss();connectionForm(null,"http");},false);
            sheet.action("Done",sheet.dialog::dismiss,false);sheet.show();
        },error->AgentSheet.message(this,"Couldn't load connections",error));
    }
    private void connectionActions(JSONObject connection){
        String tr=connection.optString("transport");
        AgentSheet sheet=new AgentSheet(this,connection.optString("name"));sheet.content.addView(muted(tr.equals("stdio")?connection.optString("command"):connection.optString("url"),13));String id=connection.optString("id");
        if(connection.optBoolean("oauth"))sheet.action("Sign in",()->{sheet.dialog.dismiss();marketplaceRequest("POST","/connectors/"+id+"/oauth/start",json(),value->{JSONObject auth=(JSONObject)value;String url=auth.optString("authorizationUrl");if(!url.isEmpty())openUrl(url);else AgentSheet.message(this,"Sign-in",auth.optString("status").equals("authorized")?"Already signed in. Check the connection to load its tools.":"No sign-in URL was returned.");},error->AgentSheet.message(this,"Couldn't sign in",error));},true);
        sheet.action("Check connection",()->{sheet.dialog.dismiss();marketplaceRequest("POST","/connectors/"+id+"/test",json(),value->{JSONArray tools=((JSONObject)value).optJSONArray("tools");AgentSheet.message(this,"Connection ready",(tools==null?0:tools.length())+" tools available");},error->AgentSheet.message(this,"Connection failed",error));},false);
        sheet.action("Edit",()->{sheet.dialog.dismiss();connectionForm(connection,tr);},false);
        sheet.action("Remove connection",()->{sheet.dialog.dismiss();AgentSheet confirm=new AgentSheet(this,"Remove connection?");confirm.content.addView(muted("Bots using "+connection.optString("name")+" will lose access to its tools.",13));confirm.action("Remove",()->marketplaceRequest("DELETE","/connectors/"+id,null,result->{confirm.dialog.dismiss();refresh(false);connections();},error->AgentSheet.message(this,"Couldn't remove connection",error)),true);confirm.action("Cancel",confirm.dialog::dismiss,false);confirm.show();},false);sheet.show();
    }
    private void connectionForm(JSONObject previous){connectionForm(previous,previous==null?"http":previous.optString("transport","http"));}
    private void connectionForm(JSONObject previous,String initialMode){
        AgentSheet sheet=new AgentSheet(this,previous==null?"Add API / MCP connection":"Edit connection");LinearLayout form=sheet.content;
        EditText name=field(form,"Name",previous==null?"":previous.optString("name"),false);
        final String[] mode={initialMode.equals("rest")||initialMode.equals("stdio")?initialMode:"http"};
        LinearLayout modes=AgentStyle.segment(this);
        Button restBtn=button(modes,"Custom API",()->{},false),httpBtn=button(modes,"HTTP MCP",()->{},false),localBtn=button(modes,"Local MCP",()->{},false);
        for(Button choice:new Button[]{restBtn,httpBtn,localBtn}){choice.setTextSize(11);choice.setLayoutParams(new LinearLayout.LayoutParams(0,dp(44),1));}
        form.addView(modes,new LinearLayout.LayoutParams(-1,dp(52)));
        LinearLayout web=column(),stdio=column();form.addView(web);form.addView(stdio);
        EditText url=field(web,"Base / Endpoint URL",previous==null?"":previous.optString("url"),false);
        EditText token=field(web,previous!=null&&previous.optBoolean("hasToken")?"Bearer token - saved; blank keeps it":"Bearer token / API key (optional)","",true);
        EditText headers=field(web,"Custom headers (KEY=VALUE per line, optional)","",false);headers.setSingleLine(false);headers.setMinLines(2);headers.setGravity(Gravity.TOP);
        EditText notes=field(web,"API endpoints / notes (optional)",previous==null?"":previous.optString("notes",""),false);notes.setSingleLine(false);notes.setMinLines(2);notes.setGravity(Gravity.TOP);
        CheckBox oauth=new CheckBox(this);oauth.setText("Use browser sign-in (MCP OAuth)");oauth.setTypeface(AgentStyle.font(this));oauth.setLetterSpacing(-.06f);oauth.setTextColor(AgentStyle.TEXT);oauth.setChecked(previous!=null&&previous.optBoolean("oauth"));web.addView(oauth);
        EditText command=field(stdio,"Executable (e.g. npx, node, python3)",previous==null?"npx":previous.optString("command"),false);
        EditText args=field(stdio,"Arguments (JSON array)",previous==null||previous.optJSONArray("args")==null?"[]":previous.optJSONArray("args").toString(),false);
        EditText envVars=field(stdio,"Env vars / API keys (KEY=VALUE per line)","",false);envVars.setSingleLine(false);envVars.setMinLines(2);envVars.setGravity(Gravity.TOP);
        Runnable renderMode=()->{
            AgentStyle.selected(restBtn,mode[0].equals("rest"));AgentStyle.selected(httpBtn,mode[0].equals("http"));AgentStyle.selected(localBtn,mode[0].equals("stdio"));
            boolean isWeb=!mode[0].equals("stdio");
            web.setVisibility(isWeb?View.VISIBLE:View.GONE);stdio.setVisibility(isWeb?View.GONE:View.VISIBLE);
            oauth.setVisibility(mode[0].equals("http")?View.VISIBLE:View.GONE);
            notes.setVisibility(mode[0].equals("rest")?View.VISIBLE:View.GONE);
        };
        restBtn.setOnClickListener(v->{mode[0]="rest";renderMode.run();});httpBtn.setOnClickListener(v->{mode[0]="http";renderMode.run();});localBtn.setOnClickListener(v->{mode[0]="stdio";renderMode.run();});renderMode.run();
        TextView status=muted("",12);status.setVisibility(View.GONE);form.addView(status);Button save=sheet.action("Save connection",()->{},true);
        save.setOnClickListener(v->{try{
            boolean isStdio=mode[0].equals("stdio");
            JSONObject data=json("name",name.getText().toString().trim(),"transport",mode[0],"url",isStdio?"":url.getText().toString().trim(),"token",isStdio?"":token.getText().toString(),"command",isStdio?command.getText().toString().trim():"","args",isStdio?new JSONArray(args.getText().toString()):new JSONArray(),"oauth",mode[0].equals("http")&&oauth.isChecked(),"notes",mode[0].equals("rest")?notes.getText().toString().trim():"","preserveSecrets",true,"enabled",previous==null||previous.optBoolean("enabled",true));
            JSONObject parsedHeaders=parseKeyValueLines(headers.getText().toString());if(parsedHeaders.length()>0)data.put("headers",parsedHeaders);
            JSONObject parsedEnv=parseKeyValueLines(envVars.getText().toString());if(parsedEnv.length()>0)data.put("env",parsedEnv);
            if(previous!=null)data.put("id",previous.optString("id"));
            save.setEnabled(false);status.setVisibility(View.GONE);
            marketplaceRequest("POST","/connectors",data,result->{sheet.dialog.dismiss();refresh(false);connections();},error->{save.setEnabled(true);status.setText(error);status.setVisibility(View.VISIBLE);});
        }catch(Exception error){status.setText(error.getMessage());status.setVisibility(View.VISIBLE);}});sheet.action("Cancel",sheet.dialog::dismiss,false);sheet.show();
    }
}
