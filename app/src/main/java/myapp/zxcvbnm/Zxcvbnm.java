package myapp.zxcvbnm;
//
import android.app.Dialog;
import android.inputmethodservice.InputMethodService;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.style.RelativeSizeSpan;
import android.text.style.UnderlineSpan;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.ExtractedText;
import android.view.inputmethod.ExtractedTextRequest;
import android.view.inputmethod.InputConnection;
import android.widget.FrameLayout;
import android.widget.PopupWindow;
import android.widget.TextView;
import com.google.android.apps.inputmethod.libs.mozc.session.MozcJNI;
import org.mozc.android.inputmethod.japanese.ApplicationCompatibility;
import org.mozc.android.inputmethod.japanese.MozcLog;
import org.mozc.android.inputmethod.japanese.model.SelectionTracker;
import org.mozc.android.inputmethod.japanese.protobuf.ProtoCommands;
import org.mozc.android.inputmethod.japanese.protobuf.ProtoCandidateWindow;
import org.mozc.android.inputmethod.japanese.protobuf.ProtoConfig;
import org.mozc.android.inputmethod.japanese.protobuf.ProtoUserDictionaryStorage;
import androidx.preference.PreferenceManager;
import android.content.SharedPreferences;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.hardware.input.InputManager;
import android.view.ContextThemeWrapper;
import android.view.InputDevice;
import android.view.LayoutInflater;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.view.Surface;
import com.google.android.material.color.DynamicColors;
//
// メイン入力メソッドサービスモジュールクラス
public class Zxcvbnm extends InputMethodService implements View.OnClickListener,View.OnLongClickListener,View.OnTouchListener,InputManager.InputDeviceListener,SensorEventListener {
//
// 入力モード定数定義
    public static final int MODE_JAPANESE=0;
    public static final int MODE_ALPHABET=1;
    public static final int MODE_JP109=2;
    public static final int MODE_MUHENKAN=3;
//
// 現在の入力モード保持用フィールド
    private int currentMode=MODE_JAPANESE;
    private boolean isShifted=false;
//
// タッチ・フリック操作保持用フィールド
    private float touchDownX=0;
    private float touchDownY=0;
    private boolean isFlickDown=false;
    private boolean isFlickUp=false;
    private boolean isFlickLeft=false;
    private boolean isFlickRight=false;
//
// フローティング・ドラッグ移動保持用フィールド
    private boolean isFloating=false;
    private float dragDownRawX=0;
    private float dragDownRawY=0;
    private int dragInitialWindowX=0;
    private int dragInitialWindowY=0;
//
// スマホ傾き検知保持用フィールド
    private SensorManager sensorManager;
    private Sensor accelerometerSensor;
    private boolean isTiltSensorRegistered=false;
    private float currentShiftX=0.0f;
    private float targetShiftX=0.0f;
    private float baseTilt=0.0f;
    private boolean hasBaseTilt=false;
    private float lastRawTilt=0.0f;
    private long stillStartTime=0L;
//
// ビュー保持用フィールド
    private View keyboardView;
    private CandidateTextView candidateTextView;
    private Configuration lastConfiguration;
//
// 候補ポップアップ保持用フィールド
    private PopupWindow candidatePopup;
    private View candidatePopupView;
//
// Mozcセッションおよび非同期スレッド保持用フィールド
    private volatile long mozcSessionId=0;
    private final ExecutorService mozcExecutor=Executors.newSingleThreadExecutor();
    private boolean isComposing=false;
    private int lastPreeditCursor=-1;
    private String lastPreeditStr=null;
    private List<String> lastCandidatesList=null;
    private int lastFocusedIndex=-1;
//
// セレショントラッカー保持用フィールド
    private final SelectionTracker selectionTracker=new SelectionTracker();
//
// ポップアッププレビュー保持用フィールド
    private PopupWindow keyPreviewPopup;
    private TextView keyPreviewText;
    private final Handler popupHandler=new Handler(Looper.getMainLooper());
    private final Runnable dismissPopupRunnable=new Runnable() {
        @Override public void run() {
            dismissKeyPreview();
        }
    };
//
// キーリピート保持用フィールド
    private int repeatCode=C.Key.KEY_NULL;
    private String repeatLabel=null;
    private boolean isRepeating=false;
    private final Runnable keyRepeatRunnable=new Runnable() {
        @Override public void run() {
            if(isRepeating){
                processKeyAction(repeatCode,repeatLabel);
                popupHandler.postDelayed(this,C.KEY_REPEAT_INTERVAL_MS);
            }
        }
    };
//
// サービス作成時の初期化処理
    @Override public void onCreate() {
        super.onCreate();
        lastConfiguration=new Configuration(getResources().getConfiguration());
        InputManager im=(InputManager)getSystemService(Context.INPUT_SERVICE);
        if(im!=null){
            im.registerInputDeviceListener(this,popupHandler);
        }
        sensorManager=(SensorManager)getSystemService(Context.SENSOR_SERVICE);
        if(sensorManager!=null){
            accelerometerSensor=sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        }
// Mozc初期化処理の非同期実行
        initMozcAsync();
        Log.i(C.TAG,"Version="+getResources().getString(R.string.version_name)+
                "(BUILD."+getResources().getInteger(R.integer.build_number)+")");
    }
//
// Mozc辞書データ配置処理
    private String prepareMozcDataFile() {
        File mozcDir=new File(getFilesDir(),C.Mozc.mozcChildDir);
        if(!mozcDir.exists()){
            mozcDir.mkdirs();
        }
        File dataFile=new File(mozcDir,C.Mozc.mozcDataFile);
        if(!dataFile.exists()||dataFile.length()==0){
            InputStream in=null;
            OutputStream out=null;
            try{
                in=getAssets().open(C.Mozc.mozcDataFile);
                out=new FileOutputStream(dataFile);
                byte[] buffer=new byte[8192];
                int read;
                while((read=in.read(buffer))!=-1){
                    out.write(buffer,0,read);
                }
                out.flush();
            }catch(Exception e){
                MozcLog.e("Failed to copy mozc.data from assets",e);
            }finally{
                if(in!=null){
                    try{
                        in.close();
                    }catch(Exception e){
                    }
                }
                if(out!=null){
                    try{
                        out.close();
                    }catch(Exception e){
                    }
                }
            }
        }
        return dataFile.getAbsolutePath();
    }
//
// サービス破棄時の処理
    @Override public void onDestroy() {
        super.onDestroy();
        unregisterTiltSensor();
        InputManager im=(InputManager)getSystemService(Context.INPUT_SERVICE);
        if(im!=null){
            im.unregisterInputDeviceListener(this);
        }
        if(mozcSessionId!=0){
            try{
                ProtoCommands.Input input=ProtoCommands.Input.newBuilder()
                    .setId(mozcSessionId)
                    .setType(ProtoCommands.Input.CommandType.DELETE_SESSION)
                    .build();
                ProtoCommands.Command cmd=ProtoCommands.Command.newBuilder()
                    .setInput(input)
                    .build();
                MozcJNI.evalCommand(cmd.toByteArray());
            }catch(Throwable e){
                MozcLog.e("Failed to delete Mozc session",e);
            }
        }
        mozcExecutor.shutdown();
    }
//
// Mozc初期化非同期実行処理
    private void initMozcAsync() {
        mozcExecutor.execute(new Runnable() {
            @Override public void run() {
                try{
                    String dataFilePath=prepareMozcDataFile();
                    File mozcDir=new File(getFilesDir(),C.Mozc.mozcChildDir);
                    String userProfileDir=mozcDir.getAbsolutePath();
                    MozcJNI.load(userProfileDir,dataFilePath);
// Mozc環境設定 (suggestions_size=10, use_emoji_conversion=true) の反映
                    ProtoConfig.Config config=ProtoConfig.Config.newBuilder()
                        .setSuggestionsSize(C.Mozc.suggestionsSize)
                        .setUseEmojiConversion(true)
                        .build();
                    ProtoCommands.Input configInput=ProtoCommands.Input.newBuilder()
                        .setType(ProtoCommands.Input.CommandType.SET_CONFIG)
                        .setConfig(config)
                        .build();
                    ProtoCommands.Command configCmd=ProtoCommands.Command.newBuilder()
                        .setInput(configInput)
                        .build();
                    MozcJNI.evalCommand(configCmd.toByteArray());
// ユーザ辞書の反映処理
                    importUserDictionaryFromPreferences();
// セッション生成処理
                    ProtoCommands.Input input=ProtoCommands.Input.newBuilder()
                        .setType(ProtoCommands.Input.CommandType.CREATE_SESSION)
                        .build();
                    ProtoCommands.Command cmd=ProtoCommands.Command.newBuilder()
                        .setInput(input)
                        .build();
                    byte[] outBytes=MozcJNI.evalCommand(cmd.toByteArray());
                    if(outBytes!=null){
                        ProtoCommands.Command res=ProtoCommands.Command.parseFrom(outBytes);
                        if(res!=null&&res.hasOutput()&&res.getOutput().hasId()){
                            mozcSessionId=res.getOutput().getId();
                        }
                    }
                }catch(Throwable e){
                    MozcLog.e("Failed to initialize Mozc",e);
                }
            }
        });
    }
//
// プレファレンスからユーザ辞書を読み込んでMozcに追加する処理
    private void importUserDictionaryFromPreferences() {
        try{
            SharedPreferences prefs=PreferenceManager.getDefaultSharedPreferences(this);
            StringBuilder sb=new StringBuilder();
            for(int i=0;i<C.Preferences.USER_DICTIONARY_COUNT;i++){
                String yomi=prefs.getString(C.Preferences.KEY_USER_DICTIONARY_YOMI_PREFIX+i,"");
                String word=prefs.getString(C.Preferences.KEY_USER_DICTIONARY_WORD_PREFIX+i,"");
                if(yomi!=null&&!yomi.trim().isEmpty()&&word!=null&&!word.trim().isEmpty()){
                    sb.append(yomi.trim())
                        .append("\t")
                        .append(word.trim())
                        .append("\t")
                        .append(C.Preferences.POS_NOUN)
                        .append("\n");
                }
            }
            if(sb.length()>0){
                ProtoUserDictionaryStorage.UserDictionaryImportData importData=
                    ProtoUserDictionaryStorage.UserDictionaryImportData.newBuilder()
                        .setDictionaryName(C.Mozc.userDictionaryName)
                        .setData(sb.toString())
                        .build();
                ProtoCommands.Input importInput=ProtoCommands.Input.newBuilder()
                    .setType(ProtoCommands.Input.CommandType.IMPORT_USER_DICTIONARY)
                    .setUserDictionaryImportData(importData)
                    .build();
                ProtoCommands.Command importCmd=ProtoCommands.Command.newBuilder()
                    .setInput(importInput)
                    .build();
                MozcJNI.evalCommand(importCmd.toByteArray());
            }
        }catch(Throwable e){
            MozcLog.e("Failed to import user dictionary",e);
        }
    }
//
// Mozcコマンド非同期評価処理
    private void sendMozcCommandAsync(final ProtoCommands.Input input) {
        mozcExecutor.execute(new Runnable() {
            @Override public void run() {
                try{
                    ProtoCommands.Command cmd=ProtoCommands.Command.newBuilder()
                        .setInput(input)
                        .build();
                    byte[] outBytes=MozcJNI.evalCommand(cmd.toByteArray());
                    boolean isResetContext=input!=null&&input.hasCommand()&&
                        input.getCommand().hasType()&&
                        input.getCommand().getType()==ProtoCommands.SessionCommand.CommandType.RESET_CONTEXT;
                    if(isResetContext){
                        return;
                    }
                    if(outBytes!=null){
                        final ProtoCommands.Command response=ProtoCommands.Command.parseFrom(outBytes);
                        popupHandler.post(new Runnable() {
                            @Override public void run() {
                                handleMozcOutput(response!=null?response.getOutput():null);
                            }
                        });
                    }
                }catch(Throwable e){
                    MozcLog.e("Failed to eval Mozc command",e);
                }
            }
        });
    }
//
// Mozcレスポンス出力ハンドリング処理
    private void handleMozcOutput(ProtoCommands.Output output) {
        if(output==null){
            return;
        }
        InputConnection ic=getCurrentInputConnection();
        ProtoCommands.DeletionRange deletionRange=output.hasDeletionRange()?output.getDeletionRange():null;
        String resultText=(output.hasResult()&&output.getResult().hasValue())?output.getResult().getValue():null;
        ProtoCommands.Preedit preedit=(output.hasPreedit()&&output.getPreedit().getSegmentCount()>0)?output.getPreedit():null;
        selectionTracker.onRender(deletionRange,resultText,preedit);
        int preeditStart=selectionTracker.getPreeditStartPosition();
// 未確定テキスト (preedit) の反映文字列計算
        boolean hasPreedit=false;
        String preeditStr="";
        int preeditLen=0;
        if(preedit!=null){
            StringBuilder sb=new StringBuilder();
            for(int i=0;i<preedit.getSegmentCount();i++){
                ProtoCommands.Preedit.Segment seg=preedit.getSegment(i);
                if(seg!=null&&seg.hasValue()){
                    String val=seg.getValue();
                    sb.append(val);
                    preeditLen+=val.length();
                }
            }
            preeditStr=sb.toString();
            if(preeditLen>0){
                hasPreedit=true;
            }
        }
        isComposing=hasPreedit;
// テキスト反映およびカーソル設定のBatch処理
        if(ic!=null){
            ic.beginBatchEdit();
            try{
// 確定テキストの反映
                if(resultText!=null&&!resultText.isEmpty()){
                    ic.commitText(resultText,1);
                }
// 未確定テキスト (preedit) およびカーソルの反映
                if(hasPreedit){
                    ic.setComposingText(preeditStr,1);
                    if(preedit.hasCursor()){
                        int cursorInPreedit=preedit.getCursor();
                        if(cursorInPreedit<0){
                            cursorInPreedit=0;
                        }
                        if(cursorInPreedit>preeditLen){
                            cursorInPreedit=preeditLen;
                        }
                        int targetPos=-1;
                        if(preeditStart>=0){
                            targetPos=preeditStart+cursorInPreedit;
                        }else{
                            int curPos=-1;
                            ExtractedText et=ic.getExtractedText(new ExtractedTextRequest(),0);
                            if(et!=null){
                                curPos=et.selectionEnd;
                            }
                            if(curPos<0){
                                CharSequence textBefore=ic.getTextBeforeCursor(100000,0);
                                if(textBefore!=null){
                                    curPos=textBefore.length();
                                }
                            }
                            if(curPos>=0){
                                targetPos=curPos-preeditLen+cursorInPreedit;
                            }
                        }
                        if(targetPos>=0){
                            ic.setSelection(targetPos,targetPos);
                        }
                    }
                }else{
                    ic.setComposingText("",0);
                    ic.finishComposingText();
                }
            }finally{
                ic.endBatchEdit();
            }
        }
// 変換候補 (candidates) の抽出と画面表示
        List<String> candidatesList=new ArrayList<>();
        int focusedIndex=-1;
        if(output.hasAllCandidateWords()){
            ProtoCandidateWindow.CandidateList candidateList=output.getAllCandidateWords();
            if(candidateList.hasFocusedIndex()){
                focusedIndex=candidateList.getFocusedIndex();
            }
            for(int i=0;i<candidateList.getCandidatesCount();i++){
                ProtoCandidateWindow.CandidateWord candidateWord=candidateList.getCandidates(i);
                if(candidateWord.hasValue()){
                    candidatesList.add(candidateWord.getValue());
                }
            }
        }
        if(focusedIndex<0&&!candidatesList.isEmpty()&&preedit!=null){
            if(preedit.getSegmentCount()>0){
                String focusedSegText=null;
                for(int i=0;i<preedit.getSegmentCount();i++){
                    ProtoCommands.Preedit.Segment seg=preedit.getSegment(i);
                    if(seg.hasValue()){
                        focusedSegText=seg.getValue();
                        break;
                    }
                }
                if(focusedSegText!=null){
                    for(int i=0;i<candidatesList.size();i++){
                        if(candidatesList.get(i).equals(focusedSegText)){
                            focusedIndex=i;
                            break;
                        }
                    }
                }
            }
        }
        if(focusedIndex<0){
            focusedIndex=0;
        }
        if(!candidatesList.isEmpty()){
            showCandidateWindow(candidatesList,focusedIndex);
        }else{
            dismissCandidateWindow();
        }
    }
//
// モードに応じたスペース文字送信処理 (日本語:全角スペース, 英字:半角スペース)
    private void sendSpaceText() {
        if(currentMode==MODE_JAPANESE){
            sendText("　");
        }else{
            sendText(" ");
        }
    }
//
// 特殊キーまたは標準キーイベント送信処理
    private void processSpecialOrKeyEvent(ProtoCommands.KeyEvent.SpecialKey specialKey,
        int androidKeyCode) {
        if(isComposing&&mozcSessionId!=0){
            ProtoCommands.KeyEvent keyEvent=ProtoCommands.KeyEvent.newBuilder()
                .setSpecialKey(specialKey)
                .build();
            ProtoCommands.Input input=ProtoCommands.Input.newBuilder()
                .setId(mozcSessionId)
                .setType(ProtoCommands.Input.CommandType.SEND_KEY)
                .setKey(keyEvent)
                .build();
            sendMozcCommandAsync(input);
        }else{
            if(specialKey==ProtoCommands.KeyEvent.SpecialKey.SPACE||androidKeyCode==KeyEvent.KEYCODE_SPACE){
                sendSpaceText();
            }else{
                sendDownUpKeyEvents(androidKeyCode);
            }
        }
    }
//
// Mozc組成モード切替処理
    private void switchMozcCompositionMode(ProtoCommands.CompositionMode mode) {
        if(mozcSessionId!=0){
            ProtoCommands.SessionCommand sessionCommand=ProtoCommands.SessionCommand.newBuilder()
                .setType(ProtoCommands.SessionCommand.CommandType.SWITCH_COMPOSITION_MODE)
                .setCompositionMode(mode)
                .build();
            ProtoCommands.Input input=ProtoCommands.Input.newBuilder()
                .setId(mozcSessionId)
                .setType(ProtoCommands.Input.CommandType.SEND_COMMAND)
                .setCommand(sessionCommand)
                .build();
            sendMozcCommandAsync(input);
        }
    }
//
// テーマ適用済みレイアウトインフレータ取得処理
    private LayoutInflater getThemedLayoutInflater() {
        Context themedContext=new ContextThemeWrapper(this,R.style.Theme_ZXCVBNM_Keyboard);
        themedContext=DynamicColors.wrapContextIfAvailable(themedContext);
        return LayoutInflater.from(themedContext);
    }
//
// キーボードビューの生成処理
    @Override public View onCreateInputView() {
        keyboardView=getThemedLayoutInflater().inflate(R.layout.keyboard,null);
        resetFloatingState();
        setupKeyListeners(keyboardView);
        updateKeyboardLayout();
        updateKeyboardKeys();
        updateHardwareKeyboardVisibility();
        return keyboardView;
    }
//
// フローティング状態の初期化処理 (固定位置へ戻す)
    private void resetFloatingState() {
        isFloating=false;
        registerTiltSensor();
        if(keyboardView!=null){
            keyboardView.animate().cancel();
            keyboardView.setAlpha(1.0f);
        }
        if(candidatePopupView!=null){
            candidatePopupView.animate().cancel();
            candidatePopupView.setAlpha(1.0f);
        }
        int displayWidth=getResources().getDisplayMetrics().widthPixels;
        int maxKeyboardWidth=C.Preferences.maxKeyboardWidth;
        int sideGap=0;
        if(displayWidth>maxKeyboardWidth){
            sideGap=(displayWidth-maxKeyboardWidth)/2;
        }
        if(keyboardView!=null){
            keyboardView.setPadding(sideGap,0,sideGap,0);
        }
        Dialog dialog=getWindow();
        if(dialog!=null&&dialog.getWindow()!=null){
            Window window=dialog.getWindow();
            WindowManager.LayoutParams lp=window.getAttributes();
            if(lp!=null){
                lp.gravity=Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL;
                lp.width=displayWidth;
                lp.height=ViewGroup.LayoutParams.WRAP_CONTENT;
                lp.x=0;
                lp.y=0;
                window.setAttributes(lp);
            }
        }
    }
//
// ドラッグ移動開始時の透明化処理 (70%透明 = alpha 0.3f)
    private void setDraggingAlpha() {
        if(keyboardView!=null){
            keyboardView.animate().cancel();
            keyboardView.setAlpha(0.3f);
        }
        if(candidatePopup!=null&&candidatePopup.isShowing()&&candidatePopupView!=null){
            candidatePopupView.animate().cancel();
            candidatePopupView.setAlpha(0.3f);
        }
    }
//
// ドラッグ移動終了時の透明度復元処理 (0.2秒で1.0fにアニメーション)
    private void restoreAlphaWithAnimation() {
        if(keyboardView!=null){
            keyboardView.animate()
                .alpha(1.0f)
                .setDuration(200)
                .start();
        }
        if(candidatePopup!=null&&candidatePopup.isShowing()&&candidatePopupView!=null){
            candidatePopupView.animate()
                .alpha(1.0f)
                .setDuration(200)
                .start();
        }
    }
//
// 変換候補ビューの生成処理
    @Override public View onCreateCandidatesView() {
        return null;
    }
//
// 入力領域が英数字限定属性かどうかの判定処理
    private boolean isNumberOrPasswordType(EditorInfo info) {
        if(info==null){
            return false;
        }
        int inputType=info.inputType;
        int inputClass=inputType&EditorInfo.TYPE_MASK_CLASS;
        if(inputClass==EditorInfo.TYPE_CLASS_NUMBER||
            inputClass==EditorInfo.TYPE_CLASS_PHONE||
            inputClass==EditorInfo.TYPE_CLASS_DATETIME){
            return true;
        }
        if(inputClass==EditorInfo.TYPE_CLASS_TEXT){
            int variation=inputType&EditorInfo.TYPE_MASK_VARIATION;
            if(variation==EditorInfo.TYPE_TEXT_VARIATION_PASSWORD||
                variation==EditorInfo.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD||
                variation==EditorInfo.TYPE_TEXT_VARIATION_WEB_PASSWORD||
                variation==EditorInfo.TYPE_TEXT_VARIATION_EMAIL_ADDRESS||
                variation==EditorInfo.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS||
                variation==EditorInfo.TYPE_TEXT_VARIATION_URI){
                return true;
            }
        }
        return false;
    }
//
// 変換中文字クリア処理
    private void clearComposition() {
        if(isComposing){
            InputConnection ic=getCurrentInputConnection();
            if(ic!=null){
                ic.setComposingText("",0);
                ic.finishComposingText();
            }
            dismissCandidateWindow();
        }
        isComposing=false;
        lastPreeditCursor=-1;
        lastPreeditStr=null;
        lastCandidatesList=null;
        lastFocusedIndex=-1;
        if(mozcSessionId!=0){
            ProtoCommands.SessionCommand sessionCommand=ProtoCommands.SessionCommand.newBuilder()
                .setType(ProtoCommands.SessionCommand.CommandType.RESET_CONTEXT)
                .build();
            ProtoCommands.Input input=ProtoCommands.Input.newBuilder()
                .setId(mozcSessionId)
                .setType(ProtoCommands.Input.CommandType.SEND_COMMAND)
                .setCommand(sessionCommand)
                .build();
            sendMozcCommandAsync(input);
        }
    }
//
// 変換中文字確定処理
    private void commitComposition() {
        if(isComposing){
            InputConnection ic=getCurrentInputConnection();
            if(ic!=null){
                ic.finishComposingText();
            }
            dismissCandidateWindow();
        }
        isComposing=false;
        lastPreeditCursor=-1;
        lastPreeditStr=null;
        lastCandidatesList=null;
        lastFocusedIndex=-1;
        if(mozcSessionId!=0){
            ProtoCommands.SessionCommand sessionCommand=ProtoCommands.SessionCommand.newBuilder()
                .setType(ProtoCommands.SessionCommand.CommandType.RESET_CONTEXT)
                .build();
            ProtoCommands.Input input=ProtoCommands.Input.newBuilder()
                .setId(mozcSessionId)
                .setType(ProtoCommands.Input.CommandType.SEND_COMMAND)
                .setCommand(sessionCommand)
                .build();
            sendMozcCommandAsync(input);
        }
    }
//
// 入力開始時の処理
    @Override public void onStartInput(EditorInfo attribute,boolean restarting) {
        super.onStartInput(attribute,restarting);
        int initialSelStart=attribute!=null?attribute.initialSelStart:-1;
        int initialSelEnd=attribute!=null?attribute.initialSelEnd:-1;
        boolean isWebEditText=false;
        if(attribute!=null){
            ApplicationCompatibility appCompat=ApplicationCompatibility.getInstance(attribute);
            isWebEditText=appCompat!=null&&appCompat.isPretendingWebEditText();
        }
        selectionTracker.onStartInput(initialSelStart,initialSelEnd,isWebEditText);
    }
//
// 入力ビュー開始時の処理
    @Override public void onStartInputView(EditorInfo info,boolean restarting) {
        super.onStartInputView(info,restarting);
        if(isNumberOrPasswordType(info)){
            currentMode=MODE_MUHENKAN;
        }else{
            currentMode=MODE_JAPANESE;
        }
        updateKeyboardLayout();
        updateKeyboardKeys();
        updateHardwareKeyboardVisibility();
        registerTiltSensor();
    }
//
// 画面設定変更時の処理
    @Override public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        selectionTracker.onConfigurationChanged();
        int diff=lastConfiguration!=null?lastConfiguration.diff(newConfig):0;
        lastConfiguration=new Configuration(newConfig);
        boolean themeChanged=(diff&ActivityInfo.CONFIG_UI_MODE)!=0;
        if(themeChanged){
            dismissCandidateWindow();
            candidatePopup=null;
            candidatePopupView=null;
            candidateTextView=null;
            dismissKeyPreview();
            keyPreviewPopup=null;
            keyPreviewText=null;
            if(keyboardView!=null){
                setInputView(onCreateInputView());
            }
        }
        updateKeyboardLayout();
        updateKeyboardKeys();
        updateHardwareKeyboardVisibility();
        updateCandidateWindowPosition();
    }
//
// ウィンドウ非表示時の処理
    @Override public void onWindowHidden() {
        super.onWindowHidden();
        unregisterTiltSensor();
        selectionTracker.onWindowHidden();
    }
//
// ディスプレイ幅に応じたキーボードレイアウト切り替え処理
    private void updateKeyboardLayout() {
        if(keyboardView==null){
            return;
        }
        View phoneView=keyboardView.findViewById(R.id.keyboard_phone);
        View tabletView=keyboardView.findViewById(R.id.keyboard_tablet);
        if(phoneView==null||tabletView==null){
            return;
        }
        int displayWidth=getResources().getDisplayMetrics().widthPixels;
        int maxKeyboardWidth=C.Preferences.maxKeyboardWidth;
        int sideGap=0;
        if(displayWidth>maxKeyboardWidth){
            sideGap=(displayWidth-maxKeyboardWidth)/2;
        }
        if(displayWidth>C.Preferences.maxPhoneWidth){
            phoneView.setVisibility(View.GONE);
            tabletView.setVisibility(View.VISIBLE);
        }else{
            phoneView.setVisibility(View.VISIBLE);
            tabletView.setVisibility(View.GONE);
        }
        if(!isFloating){
            keyboardView.setPadding(sideGap,0,sideGap,0);
        }
        Dialog dialog=getWindow();
        if(dialog!=null&&dialog.getWindow()!=null){
            Window window=dialog.getWindow();
            WindowManager.LayoutParams wlp=window.getAttributes();
            if(wlp!=null){
                wlp.width=isFloating?Math.min(displayWidth,maxKeyboardWidth):displayWidth;
                window.setAttributes(wlp);
            }
        }
        updateCandidateWindowPosition();
    }
//
// 外付けハードウェアキーボード接続判定処理
    private boolean isHardwareKeyboardConnected() {
        Configuration config=getResources().getConfiguration();
        if(config.keyboard!=Configuration.KEYBOARD_NOKEYS&&
            config.hardKeyboardHidden==Configuration.HARDKEYBOARDHIDDEN_NO){
            return true;
        }
        InputManager im=(InputManager)getSystemService(Context.INPUT_SERVICE);
        if(im!=null){
            int[] deviceIds=InputDevice.getDeviceIds();
            for(int id:deviceIds){
                InputDevice device=im.getInputDevice(id);
                if(device!=null&&!device.isVirtual()&&device.isExternal()){
                    int sources=device.getSources();
                    if((sources&InputDevice.SOURCE_KEYBOARD)==InputDevice.SOURCE_KEYBOARD&&
                        device.getKeyboardType()==InputDevice.KEYBOARD_TYPE_ALPHABETIC){
                        return true;
                    }
                }
            }
        }
        return false;
    }
//
// 外付けキーボード接続状態に応じた画面キーボード表示切替処理
    private void updateHardwareKeyboardVisibility() {
        if(keyboardView==null){
            return;
        }
        boolean isConnected=isHardwareKeyboardConnected();
        int visibility=isConnected?View.GONE:View.VISIBLE;
        View phoneView=keyboardView.findViewById(R.id.keyboard_phone);
        if(phoneView!=null){
            View keys=phoneView.findViewById(R.id.keys);
            if(keys!=null){
                keys.setVisibility(visibility);
            }
        }
        View tabletView=keyboardView.findViewById(R.id.keyboard_tablet);
        if(tabletView!=null){
            View keys=tabletView.findViewById(R.id.keys);
            if(keys!=null){
                keys.setVisibility(visibility);
            }
        }
        if(isConnected){
            unregisterTiltSensor();
        }else{
            registerTiltSensor();
        }
        updateCandidateWindowPosition();
    }
//
// 入力デバイス追加時のイベント処理
    @Override public void onInputDeviceAdded(int deviceId) {
        updateHardwareKeyboardVisibility();
    }
//
// 入力デバイス削除時のイベント処理
    @Override public void onInputDeviceRemoved(int deviceId) {
        updateHardwareKeyboardVisibility();
    }
//
// 入力デバイス変更時のイベント処理
    @Override public void onInputDeviceChanged(int deviceId) {
        updateHardwareKeyboardVisibility();
    }
//
// 傾きセンサー登録処理
    private void registerTiltSensor() {
        if(sensorManager!=null&&accelerometerSensor!=null&&!isTiltSensorRegistered){
            if(!isHardwareKeyboardConnected()&&!isFloating){
                sensorManager.registerListener(this,accelerometerSensor,C.Tilt.SENSOR_DELAY);
                isTiltSensorRegistered=true;
            }
        }
    }
//
// 傾きセンサー解除処理
    private void unregisterTiltSensor() {
        if(sensorManager!=null&&isTiltSensorRegistered){
            sensorManager.unregisterListener(this);
            isTiltSensorRegistered=false;
        }
        resetTiltShift();
    }
//
// 傾きによるずらし状態のリセット処理
    private void resetTiltShift() {
        currentShiftX=0.0f;
        targetShiftX=0.0f;
        baseTilt=0.0f;
        hasBaseTilt=false;
        lastRawTilt=0.0f;
        stillStartTime=0L;
        if(keyboardView!=null){
            keyboardView.setTranslationX(0.0f);
        }
        updateCandidateWindowPosition();
    }
//
// センサー値変更時の傾き計算およびキーボード位置ずらし処理
    @Override public void onSensorChanged(SensorEvent event) {
        if(event==null||event.sensor==null||event.sensor.getType()!=Sensor.TYPE_ACCELEROMETER){
            return;
        }
        if(keyboardView==null||isFloating){
            return;
        }
        float x=event.values[0];
        float y=event.values[1];
        int rotation=Surface.ROTATION_0;
        WindowManager wm=(WindowManager)getSystemService(Context.WINDOW_SERVICE);
        if(wm!=null&&wm.getDefaultDisplay()!=null){
            rotation=wm.getDefaultDisplay().getRotation();
        }
        float tiltValue=0.0f;
        switch(rotation){
            case Surface.ROTATION_0:
                tiltValue=-x;
                break;
            case Surface.ROTATION_90:
                tiltValue=y;
                break;
            case Surface.ROTATION_180:
                tiltValue=x;
                break;
            case Surface.ROTATION_270:
                tiltValue=-y;
                break;
        }
        long currentTime=System.currentTimeMillis();
        if(!hasBaseTilt){
            baseTilt=tiltValue;
            lastRawTilt=tiltValue;
            stillStartTime=currentTime;
            hasBaseTilt=true;
        }
// 静止判定および基準角度の更新
        float movement=Math.abs(tiltValue-lastRawTilt);
        if(movement<C.Tilt.STILL_THRESHOLD){
            if(currentTime-stillStartTime>=C.Tilt.STILL_HOLD_TIME_MS){
                baseTilt=tiltValue;
            }
        }else{
            stillStartTime=currentTime;
        }
        lastRawTilt=tiltValue;
// 基準値からの変化量計算によるキーボードずらし判定 (ヒステリシス制御)
        float tiltDiff=tiltValue-baseTilt;
        float absDiff=Math.abs(tiltDiff);
        float density=getResources().getDisplayMetrics().density;
        float shiftPx=C.Tilt.SHIFT_DP*density;
        float newShiftX=currentShiftX;
        if(currentShiftX==0.0f){
            if(absDiff>C.Tilt.TILT_THRESHOLD){
                newShiftX=Math.signum(tiltDiff)*shiftPx;
            }
        }else{
            if(absDiff<=C.Tilt.RETURN_THRESHOLD){
                newShiftX=0.0f;
            }else if(absDiff>C.Tilt.TILT_THRESHOLD&&Math.signum(tiltDiff)!=Math.signum(currentShiftX)){
                newShiftX=Math.signum(tiltDiff)*shiftPx;
            }
        }
        if(newShiftX==currentShiftX){
            return;
        }
        currentShiftX=newShiftX;
        keyboardView.setTranslationX(currentShiftX);
        updateCandidateWindowPosition();
    }
//
// センサー精度変更時の処理
    @Override public void onAccuracyChanged(Sensor sensor,int accuracy) {
    }
//
// 現在表示中のアクティブなキーボードレイアウトビュー取得処理
    private View findActiveKeyboardView() {
        if(keyboardView==null){
            return null;
        }
        int displayWidth=getResources().getDisplayMetrics().widthPixels;
        if(displayWidth>C.Preferences.maxPhoneWidth){
            View tabletView=keyboardView.findViewById(R.id.keyboard_tablet);
            if(tabletView!=null&&tabletView.getVisibility()==View.VISIBLE){
                return tabletView;
            }
        }
        View phoneView=keyboardView.findViewById(R.id.keyboard_phone);
        if(phoneView!=null&&phoneView.getVisibility()==View.VISIBLE){
            return phoneView;
        }
        return keyboardView;
    }
//
// タッチ・インセット領域算出処理 (非タッチ領域透過・フローティング時対応)
    @Override public void onComputeInsets(InputMethodService.Insets outInsets) {
        super.onComputeInsets(outInsets);
        View targetView=findActiveKeyboardView();
        if(targetView==null){
            return;
        }
        int[] winLoc=new int[2];
        if(keyboardView!=null){
            keyboardView.getLocationOnScreen(winLoc);
        }
        int[] loc=new int[2];
        targetView.getLocationOnScreen(loc);
        int localLeft=loc[0]-winLoc[0];
        int localTop=loc[1]-winLoc[1];
        int width=targetView.getWidth();
        int height=targetView.getHeight();
        int top=loc[1];
//
        outInsets.touchableInsets=InputMethodService.Insets.TOUCHABLE_INSETS_REGION;
        outInsets.touchableRegion.set(localLeft,localTop,localLeft+width,localTop+height);
//
        if(candidatePopup!=null&&candidatePopup.isShowing()&&candidatePopupView!=null){
            int[] candLoc=new int[2];
            candidatePopupView.getLocationOnScreen(candLoc);
            int candLeft=candLoc[0]-winLoc[0];
            int candTop=candLoc[1]-winLoc[1];
            int candRight=candLeft+candidatePopupView.getWidth();
            int candBottom=candTop+candidatePopupView.getHeight();
            outInsets.touchableRegion.union(new android.graphics.Rect(candLeft,candTop,candRight,candBottom));
            if(candLoc[1]<top){
                top=candLoc[1];
            }
        }
//
        if(isFloating){
            int displayHeight=getResources().getDisplayMetrics().heightPixels;
            outInsets.contentTopInsets=displayHeight;
            outInsets.visibleTopInsets=displayHeight;
        }else{
            if(keyboardView!=null){
                int topOffset=top-winLoc[1];
                outInsets.contentTopInsets=Math.max(0,topOffset);
                outInsets.visibleTopInsets=Math.max(0,topOffset);
            }
        }
    }
//
// 入力ビュー終了時の処理
    @Override public void onFinishInputView(boolean finishingInput) {
        super.onFinishInputView(finishingInput);
        unregisterTiltSensor();
//        resetFloatingState();
        stopKeyRepeat();
        dismissKeyPreview();
        clearComposition();
        selectionTracker.onFinishInput();
    }
//
// 選択・カーソル位置変更時の処理
    @Override public void onUpdateSelection(int oldSelStart,int oldSelEnd,
        int newSelStart,int newSelEnd,
        int candidatesStart,int candidatesEnd) {
        super.onUpdateSelection(oldSelStart,oldSelEnd,newSelStart,newSelEnd,candidatesStart,candidatesEnd);
        EditorInfo attribute=getCurrentInputEditorInfo();
        ApplicationCompatibility appCompat=ApplicationCompatibility.getInstance(attribute);
        boolean isIgnoringMoveToTail=appCompat!=null&&appCompat.isIgnoringMoveToTail();
        int moveCursorPosition=selectionTracker.onUpdateSelection(
            oldSelStart,oldSelEnd,newSelStart,newSelEnd,candidatesStart,candidatesEnd,isIgnoringMoveToTail);
        if(moveCursorPosition==SelectionTracker.RESET_CONTEXT){
            if(isComposing){
                commitComposition();
            }else if(mozcSessionId!=0){
                ProtoCommands.SessionCommand sessionCommand=ProtoCommands.SessionCommand.newBuilder()
                    .setType(ProtoCommands.SessionCommand.CommandType.RESET_CONTEXT)
                    .build();
                ProtoCommands.Input input=ProtoCommands.Input.newBuilder()
                    .setId(mozcSessionId)
                    .setType(ProtoCommands.Input.CommandType.SEND_COMMAND)
                    .setCommand(sessionCommand)
                    .build();
                sendMozcCommandAsync(input);
            }
        }else if(moveCursorPosition>=0){
            if(isComposing&&mozcSessionId!=0){
                ProtoCommands.SessionCommand sessionCommand=ProtoCommands.SessionCommand.newBuilder()
                    .setType(ProtoCommands.SessionCommand.CommandType.MOVE_CURSOR)
                    .setCursorPosition(moveCursorPosition)
                    .build();
                ProtoCommands.Input input=ProtoCommands.Input.newBuilder()
                    .setId(mozcSessionId)
                    .setType(ProtoCommands.Input.CommandType.SEND_COMMAND)
                    .setCommand(sessionCommand)
                    .build();
                sendMozcCommandAsync(input);
            }
        }
    }
//
// 候補表示用アンカービュー取得処理
    private View findAnchorView() {
        if(keyboardView==null){
            return null;
        }
        View phoneView=keyboardView.findViewById(R.id.keyboard_phone);
        View tabletView=keyboardView.findViewById(R.id.keyboard_tablet);
        if(phoneView!=null&&phoneView.getVisibility()==View.VISIBLE){
            View anchor=phoneView.findViewById(R.id.anchor);
            if(anchor!=null)return anchor;
        }
        if(tabletView!=null&&tabletView.getVisibility()==View.VISIBLE){
            View anchor=tabletView.findViewById(R.id.anchor);
            if(anchor!=null)return anchor;
        }
        return keyboardView.findViewById(R.id.anchor);
    }
//
// 候補ウィンドウ位置更新処理
    private void updateCandidateWindowPosition() {
        if(candidatePopup!=null&&candidatePopup.isShowing()){
            View parentView=keyboardView;
            if(parentView==null){
                Dialog dialog=getWindow();
                if(dialog!=null&&dialog.getWindow()!=null){
                    parentView=dialog.getWindow().getDecorView();
                }
            }
            if(parentView==null){
                return;
            }
            View anchorView=findAnchorView();
            if(anchorView==null){
                anchorView=parentView;
            }
            View activeView=findActiveKeyboardView();
            int popupWidth=activeView!=null&&activeView.getWidth()>0?
                activeView.getWidth():parentView.getWidth();
            int candidateHeight=getResources().getDimensionPixelSize(R.dimen.candidate_height);
            int[] location=new int[2];
            anchorView.getLocationInWindow(location);
            int x=location[0];
            int y=location[1]-candidateHeight;
            candidatePopup.update(x,y,popupWidth,candidateHeight);
        }
    }
//
// 候補ウィンドウ表示処理
    private void showCandidateWindow(List<String> candidates,final int focusedIndex) {
        if(candidates==null||candidates.isEmpty()){
            dismissCandidateWindow();
            return;
        }
        View parentView=keyboardView;
        if(parentView==null||parentView.getWindowToken()==null){
            Dialog dialog=getWindow();
            if(dialog!=null&&dialog.getWindow()!=null){
                parentView=dialog.getWindow().getDecorView();
            }
        }
        if(parentView==null||parentView.getWindowToken()==null){
            return;
        }
        View anchorView=findAnchorView();
        if(anchorView==null){
            anchorView=parentView;
        }
        int candidateHeight=getResources().getDimensionPixelSize(R.dimen.candidate_height);
        View activeView=findActiveKeyboardView();
        int popupWidth=activeView!=null&&activeView.getWidth()>0?
            activeView.getWidth():parentView.getWidth();
        if(candidatePopup==null){
            candidatePopupView=getThemedLayoutInflater().inflate(R.layout.candidate_popup_view,null);
            candidateTextView=candidatePopupView.findViewById(R.id.candidate_text);
            candidatePopup=new PopupWindow(candidatePopupView,popupWidth,candidateHeight,false);
            candidatePopup.setTouchable(true);
            candidatePopup.setOutsideTouchable(false);
            candidatePopup.setClippingEnabled(false);
        }
        if(candidateTextView!=null){
            candidateTextView.setCandidates(candidates,focusedIndex,
                new CandidateTextView.OnCandidateClickListener() {
                    @Override public void onCandidateClick(int index,String candidate) {
                        commitCandidate(candidate);
                    }
                });
        }
        int[] location=new int[2];
        anchorView.getLocationInWindow(location);
        int x=location[0];
        int y=location[1]-candidateHeight;
        if(candidatePopup.isShowing()){
            candidatePopup.update(x,y,popupWidth,candidateHeight);
        }else{
            candidatePopup.setWidth(popupWidth);
            candidatePopup.setHeight(candidateHeight);
            candidatePopup.showAtLocation(parentView,Gravity.NO_GRAVITY,x,y);
        }
    }
//
// 候補ポップアップ非表示処理
    private void dismissCandidateWindow() {
        if(candidatePopup!=null&&candidatePopup.isShowing()){
            candidatePopup.dismiss();
        }
    }
//
// 候補選択時の確定処理
    private void commitCandidate(String candidate) {
        InputConnection ic=getCurrentInputConnection();
        if(ic!=null){
            ic.commitText(candidate,1);
        }
        if(mozcSessionId!=0){
            final ProtoCommands.SessionCommand sessionCommand=ProtoCommands.SessionCommand
                .newBuilder()
                .setType(ProtoCommands.SessionCommand.CommandType.SUBMIT)
                .build();
            final ProtoCommands.Input input=ProtoCommands.Input.newBuilder()
                .setId(mozcSessionId)
                .setType(ProtoCommands.Input.CommandType.SEND_COMMAND)
                .setCommand(sessionCommand)
                .build();
            mozcExecutor.execute(new Runnable() {
                @Override public void run() {
                    try{
                        ProtoCommands.Command cmd=ProtoCommands.Command.newBuilder()
                            .setInput(input)
                            .build();
                        MozcJNI.evalCommand(cmd.toByteArray());
                    }catch(Throwable e){
                        MozcLog.e("Failed to submit Mozc session",e);
                    }
                }
            });
        }
        isComposing=false;
        dismissCandidateWindow();
    }
//
// キーイベントリスナーの全キーへの設定処理
    private void setupKeyListeners(View view) {
        if(view instanceof KeyboardKey){
            view.setOnClickListener(this);
            view.setOnLongClickListener(this);
            view.setOnTouchListener(this);
            view.setLongClickable(true);
        }else if(view.getId()==R.id.gap_left||view.getId()==R.id.gap_right){
            view.setOnTouchListener(this);
        }else if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            int count=group.getChildCount();
            for(int i=0;i<count;i++){
                setupKeyListeners(group.getChildAt(i));
            }
        }
    }
//
// キーボード各キーのラベル更新処理
    private void updateKeyboardKeys() {
        if(keyboardView==null){
            return;
        }
        updateKeysRecursively(keyboardView);
    }
//
// 再帰的なキーラベル設定処理
    private void updateKeysRecursively(View view) {
        if(view instanceof KeyboardKey){
            KeyboardKey key=(KeyboardKey)view;
            CharSequence label=getKeyLabel(key);
            if(label!=null){
                key.setText(label);
            }
        }else if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            int count=group.getChildCount();
            for(int i=0;i<count;i++){
                updateKeysRecursively(group.getChildAt(i));
            }
        }
    }
//
// モードおよびシフト状態に応じたキーラベル取得処理
    private CharSequence getKeyLabel(KeyboardKey key,boolean shifted) {
        if(key!=null&&isModeSwitchKey(key)&&currentMode==MODE_MUHENKAN){
            SpannableString ss=new SpannableString("aA");
            ss.setSpan(new UnderlineSpan(),0,ss.length(),Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            return ss;
        }
        CharSequence label=null;
        if(shifted){
            switch(currentMode){
                case MODE_JAPANESE:
                    label=key.getBtnLabelJS();
                    break;
                case MODE_ALPHABET:
                case MODE_MUHENKAN:
                    label=key.getBtnLabelAS();
                    break;
                case MODE_JP109:
                    label=getJp109KeyLabel(key,true);
                    break;
            }
        }else{
            switch(currentMode){
                case MODE_JAPANESE:
                    label=key.getBtnLabelJ();
                    if(label==null||label.length()==0){
                        label=key.getBtnLabelA();
                    }
                    break;
                case MODE_ALPHABET:
                case MODE_MUHENKAN:
                    label=key.getBtnLabelA();
                    break;
                case MODE_JP109:
                    label=getJp109KeyLabel(key,false);
                    break;
            }
            if(label==null||label.length()==0){
                label=key.getBtnLabelA();
            }
        }
        return label!=null?label:"";
    }
//
    private CharSequence getKeyLabel(KeyboardKey key) {
        return getKeyLabel(key,isShifted);
    }
//
// JP109モード用キーラベル生成処理
    private CharSequence getJp109KeyLabel(KeyboardKey key,boolean shifted) {
        if(isModeSwitchKey(key)){
            return shifted?key.getBtnLabelJP109S():key.getBtnLabelJP109();
        }
        String top=shifted?key.getBtnLabelAS():key.getBtnLabelA();
        String bottom=shifted?key.getBtnLabelJS():key.getBtnLabelJ();
        if(top==null)top="";
        if(bottom==null||bottom.isEmpty()){
            bottom=key.getBtnLabelJ();
        }
        if(bottom==null)bottom="";
        if(top.isEmpty()&&bottom.isEmpty()){
            return "";
        }
        if(top.isEmpty()){
            return bottom;
        }
        if(bottom.isEmpty()||top.equals(bottom)){
            return top;
        }
        String text=top+"\n"+bottom;
        SpannableString ss=new SpannableString(text);
        int start=top.length()+1;
        int end=text.length();
        ss.setSpan(new RelativeSizeSpan(0.7f),start,end,Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        return ss;
    }
//
// モードおよびシフト状態に応じたキーコード取得処理
    private int getKeyCode(KeyboardKey key,boolean shifted) {
        int code=C.Key.KEY_NULL;
        switch(currentMode){
            case MODE_JAPANESE:
                code=shifted?key.getBtnCodeJS():key.getBtnCodeJ();
                break;
            case MODE_ALPHABET:
            case MODE_MUHENKAN:
                code=shifted?key.getBtnCodeAS():key.getBtnCodeA();
                break;
            case MODE_JP109:
                code=shifted?key.getBtnCodeJP109S():key.getBtnCodeJP109();
                break;
        }
        return code;
    }
//
    private int getKeyCode(KeyboardKey key) {
        return getKeyCode(key,isShifted);
    }
//
// 文字列送信処理
    private void sendText(String text) {
        InputConnection ic=getCurrentInputConnection();
        if(ic!=null){
            ic.commitText(text,1);
        }
    }
//
// Shift + Enter キーイベント送信処理
    private void sendShiftEnter() {
        InputConnection ic=getCurrentInputConnection();
        if(ic!=null){
            long now=SystemClock.uptimeMillis();
            KeyEvent downEvent=new KeyEvent(now,now,KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_ENTER,
                0,KeyEvent.META_SHIFT_ON);
            KeyEvent upEvent=new KeyEvent(now,now,KeyEvent.ACTION_UP,KeyEvent.KEYCODE_ENTER,
                0,KeyEvent.META_SHIFT_ON);
            ic.sendKeyEvent(downEvent);
            ic.sendKeyEvent(upEvent);
        }
    }
//
// キーアクション共通処理
    private void processKeyAction(int code,String label) {
        if(label!=null&&label.contains("\n")){
            label=null;
        }
        switch(code){
            case C.Key.KEY_SHIFT:
// シフトキー処理
                isShifted=!isShifted;
                updateKeyboardKeys();
                break;
            case C.Key.KEY_DONE:
// エンターキー処理
                if(isShifted&&!isComposing){
                    sendShiftEnter();
                    isShifted=false;
                    updateKeyboardKeys();
                }else{
                    processSpecialOrKeyEvent(ProtoCommands.KeyEvent.SpecialKey.ENTER,
                        KeyEvent.KEYCODE_ENTER);
                }
                break;
            case C.Key.KEY_DELETE:
// バックスペースキー処理
                processSpecialOrKeyEvent(ProtoCommands.KeyEvent.SpecialKey.BACKSPACE,
                    KeyEvent.KEYCODE_DEL);
                break;
            case C.Key.KEY_DELETE_FORWARD:
// 順方向削除処理
                processSpecialOrKeyEvent(ProtoCommands.KeyEvent.SpecialKey.DEL,
                    KeyEvent.KEYCODE_FORWARD_DEL);
                break;
            case C.Key.KEY_RIGHT_ARROW:
// 右カーソルキー処理
                processSpecialOrKeyEvent(ProtoCommands.KeyEvent.SpecialKey.RIGHT,
                    KeyEvent.KEYCODE_DPAD_RIGHT);
                break;
            case C.Key.KEY_LEFT_ARROW:
// 左カーソルキー処理
                processSpecialOrKeyEvent(ProtoCommands.KeyEvent.SpecialKey.LEFT,
                    KeyEvent.KEYCODE_DPAD_LEFT);
                break;
            case C.Key.KEY_UP_ARROW:
// 上カーソルキー処理
                processSpecialOrKeyEvent(ProtoCommands.KeyEvent.SpecialKey.UP,
                    KeyEvent.KEYCODE_DPAD_UP);
                break;
            case C.Key.KEY_DOWN_ARROW:
// 下カーソルキー処理
                processSpecialOrKeyEvent(ProtoCommands.KeyEvent.SpecialKey.DOWN,
                    KeyEvent.KEYCODE_DPAD_DOWN);
                break;
            case ' ':
            case C.Key.KEY_HENKAN:
// スペースキー処理
                processSpecialOrKeyEvent(ProtoCommands.KeyEvent.SpecialKey.SPACE,
                    KeyEvent.KEYCODE_SPACE);
                break;
            case C.Key.KEY_TO_ALPHA:
// 英数モード切替処理
                currentMode=MODE_ALPHABET;
                updateKeyboardKeys();
                switchMozcCompositionMode(ProtoCommands.CompositionMode.HALF_ASCII);
                break;
            case C.Key.KEY_TO_KANA:
// 日本語モード切替処理
                currentMode=MODE_JAPANESE;
                updateKeyboardKeys();
                switchMozcCompositionMode(ProtoCommands.CompositionMode.HIRAGANA);
                break;
            case C.Key.KEY_CTL_A:
// コンテキストメニュー全選択処理
                {
                    InputConnection ic=getCurrentInputConnection();
                    if(ic!=null){
                        ic.performContextMenuAction(android.R.id.selectAll);
                    }
                }
                break;
            case C.Key.KEY_CTL_X:
// コンテキストメニュー切り取り処理
                {
                    InputConnection ic=getCurrentInputConnection();
                    if(ic!=null){
                        ic.performContextMenuAction(android.R.id.cut);
                    }
                }
                break;
            case C.Key.KEY_CTL_C:
// コンテキストメニューコピー処理
                {
                    InputConnection ic=getCurrentInputConnection();
                    if(ic!=null){
                        ic.performContextMenuAction(android.R.id.copy);
                    }
                }
                break;
            case C.Key.KEY_CTL_V:
// コンテキストメニュー貼り付け処理
                {
                    InputConnection ic=getCurrentInputConnection();
                    if(ic!=null){
                        ic.performContextMenuAction(android.R.id.paste);
                    }
                }
                break;
            case C.Key.KEY_CTL_I:
// TABキー送信処理
                sendDownUpKeyEvents(KeyEvent.KEYCODE_TAB);
                break;
            case C.Key.KEY_MUHENKAN:
// 無変換モード切替処理
                currentMode=MODE_MUHENKAN;
                updateKeyboardKeys();
                break;
            default:
// 通常文字キー処理
                if(code>0){
                    String inputStr=String.valueOf((char)code);
                    if(currentMode!=MODE_MUHENKAN&&currentMode!=MODE_JP109&&mozcSessionId!=0){
                        ProtoCommands.KeyEvent keyEvent=ProtoCommands.KeyEvent.newBuilder()
                            .setKeyString(inputStr)
                            .build();
                        ProtoCommands.Input input=ProtoCommands.Input.newBuilder()
                            .setId(mozcSessionId)
                            .setType(ProtoCommands.Input.CommandType.SEND_KEY)
                            .setKey(keyEvent)
                            .build();
                        sendMozcCommandAsync(input);
                    }else{
                        sendText(inputStr);
                    }
                    if(isShifted){
                        isShifted=false;
                        updateKeyboardKeys();
                    }
                }
                break;
        }
    }
//
// 英語キーボード入力文字からかな文字への変換処理
    private String convertUsKeyToKana(char ch) {
        String kana=C.Keyboard.US_KEY_TO_KANA_MAP.get(ch);
        return kana!=null?kana:String.valueOf(ch);
    }
//
// システムキー判定処理
    private boolean isSystemKey(int keyCode) {
        switch(keyCode){
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_HOME:
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_VOLUME_UP:
            case KeyEvent.KEYCODE_VOLUME_DOWN:
            case KeyEvent.KEYCODE_VOLUME_MUTE:
            case KeyEvent.KEYCODE_CALL:
            case KeyEvent.KEYCODE_ENDCALL:
            case KeyEvent.KEYCODE_APP_SWITCH:
                return true;
        }
        return false;
    }
//
// モード切替ショートカットキー判定処理 (Shift+Space, Ctrl+Space, Alt+Grave)
    private boolean isModeToggleShortcut(int keyCode,KeyEvent event) {
        if(keyCode==KeyEvent.KEYCODE_SPACE&&(event.isShiftPressed()||event.isCtrlPressed())){
            return true;
        }
        if(keyCode==KeyEvent.KEYCODE_GRAVE&&event.isAltPressed()){
            return true;
        }
        return false;
    }
//
// 入力モードトグル切替処理
    private void  toggleInputMode() {
        if(currentMode==MODE_ALPHABET){
            currentMode=MODE_JAPANESE;
            switchMozcCompositionMode(ProtoCommands.CompositionMode.HIRAGANA);
        }else{
            currentMode=MODE_ALPHABET;
            switchMozcCompositionMode(ProtoCommands.CompositionMode.HALF_ASCII);
        }
        updateKeyboardKeys();
    }
//
// Mozcへ特殊キー非同期送信処理
    private void sendSpecialKeyToMozc(ProtoCommands.KeyEvent.SpecialKey specialKey) {
        if(mozcSessionId!=0){
            ProtoCommands.KeyEvent keyEvent=ProtoCommands.KeyEvent.newBuilder()
                .setSpecialKey(specialKey)
                .build();
            ProtoCommands.Input input=ProtoCommands.Input.newBuilder()
                .setId(mozcSessionId)
                .setType(ProtoCommands.Input.CommandType.SEND_KEY)
                .setKey(keyEvent)
                .build();
            sendMozcCommandAsync(input);
        }
    }
//
// ハードウェアキー押下イベント処理
    @Override public boolean onKeyDown(int keyCode,KeyEvent event) {
        if(event.isSystem()||isSystemKey(keyCode)){
            return super.onKeyDown(keyCode,event);
        }
// モード切替ショートカットキー判定
        if(isModeToggleShortcut(keyCode,event)){
            toggleInputMode();
            return true;
        }
// 単体モード切替キー判定
        switch(keyCode){
            case KeyEvent.KEYCODE_ZENKAKU_HANKAKU:
                toggleInputMode();
                return true;
            case KeyEvent.KEYCODE_EISU:
                currentMode=MODE_ALPHABET;
                updateKeyboardKeys();
                switchMozcCompositionMode(ProtoCommands.CompositionMode.HALF_ASCII);
                return true;
            case KeyEvent.KEYCODE_KANA:
            case KeyEvent.KEYCODE_KATAKANA_HIRAGANA:
                currentMode=MODE_JAPANESE;
                updateKeyboardKeys();
                switchMozcCompositionMode(ProtoCommands.CompositionMode.HIRAGANA);
                return true;
        }
// 英数モード時の非変換中キー処理
        if((currentMode==MODE_ALPHABET||currentMode==MODE_JP109)&&!isComposing){
            return super.onKeyDown(keyCode,event);
        }
// Ctrlキーショートカット処理 (Ctrl+A, Ctrl+C, Ctrl+X, Ctrl+V)
        if(event.isCtrlPressed()){
            switch(keyCode){
                case KeyEvent.KEYCODE_A:
                    processKeyAction(C.Key.KEY_CTL_A,null);
                    return true;
                case KeyEvent.KEYCODE_C:
                    processKeyAction(C.Key.KEY_CTL_C,null);
                    return true;
                case KeyEvent.KEYCODE_X:
                    processKeyAction(C.Key.KEY_CTL_X,null);
                    return true;
                case KeyEvent.KEYCODE_V:
                    processKeyAction(C.Key.KEY_CTL_V,null);
                    return true;
            }
            if(!isComposing){
                return super.onKeyDown(keyCode,event);
            }
        }
// 特殊制御キー処理 (Backspace, Delete, Enter, Space, 方向キー, F6-F10等)
        switch(keyCode){
            case KeyEvent.KEYCODE_DEL:
                processSpecialOrKeyEvent(ProtoCommands.KeyEvent.SpecialKey.BACKSPACE,
                    KeyEvent.KEYCODE_DEL);
                return true;
            case KeyEvent.KEYCODE_FORWARD_DEL:
                processSpecialOrKeyEvent(ProtoCommands.KeyEvent.SpecialKey.DEL,
                    KeyEvent.KEYCODE_FORWARD_DEL);
                return true;
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if(event.isShiftPressed()&&!isComposing){
                    sendShiftEnter();
                    return true;
                }
                processSpecialOrKeyEvent(ProtoCommands.KeyEvent.SpecialKey.ENTER,
                    KeyEvent.KEYCODE_ENTER);
                return true;
            case KeyEvent.KEYCODE_SPACE:
                processSpecialOrKeyEvent(ProtoCommands.KeyEvent.SpecialKey.SPACE,
                    KeyEvent.KEYCODE_SPACE);
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                processSpecialOrKeyEvent(ProtoCommands.KeyEvent.SpecialKey.LEFT,
                    KeyEvent.KEYCODE_DPAD_LEFT);
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                processSpecialOrKeyEvent(ProtoCommands.KeyEvent.SpecialKey.RIGHT,
                    KeyEvent.KEYCODE_DPAD_RIGHT);
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                processSpecialOrKeyEvent(ProtoCommands.KeyEvent.SpecialKey.UP,
                    KeyEvent.KEYCODE_DPAD_UP);
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                processSpecialOrKeyEvent(ProtoCommands.KeyEvent.SpecialKey.DOWN,
                    KeyEvent.KEYCODE_DPAD_DOWN);
                return true;
            case KeyEvent.KEYCODE_HENKAN:
                processSpecialOrKeyEvent(ProtoCommands.KeyEvent.SpecialKey.HENKAN,
                    KeyEvent.KEYCODE_HENKAN);
                return true;
            case KeyEvent.KEYCODE_MUHENKAN:
                processSpecialOrKeyEvent(ProtoCommands.KeyEvent.SpecialKey.MUHENKAN,
                    KeyEvent.KEYCODE_MUHENKAN);
                return true;
            case KeyEvent.KEYCODE_ESCAPE:
                if(isComposing&&mozcSessionId!=0){
                    sendSpecialKeyToMozc(ProtoCommands.KeyEvent.SpecialKey.ESCAPE);
                    return true;
                }
                break;
            case KeyEvent.KEYCODE_TAB:
                if(isComposing&&mozcSessionId!=0){
                    sendSpecialKeyToMozc(ProtoCommands.KeyEvent.SpecialKey.TAB);
                    return true;
                }
                break;
            case KeyEvent.KEYCODE_F6:
                if(isComposing&&mozcSessionId!=0){
                    sendSpecialKeyToMozc(ProtoCommands.KeyEvent.SpecialKey.F6);
                    return true;
                }
                break;
            case KeyEvent.KEYCODE_F7:
                if(isComposing&&mozcSessionId!=0){
                    sendSpecialKeyToMozc(ProtoCommands.KeyEvent.SpecialKey.F7);
                    return true;
                }
                break;
            case KeyEvent.KEYCODE_F8:
                if(isComposing&&mozcSessionId!=0){
                    sendSpecialKeyToMozc(ProtoCommands.KeyEvent.SpecialKey.F8);
                    return true;
                }
                break;
            case KeyEvent.KEYCODE_F9:
                if(isComposing&&mozcSessionId!=0){
                    sendSpecialKeyToMozc(ProtoCommands.KeyEvent.SpecialKey.F9);
                    return true;
                }
                break;
            case KeyEvent.KEYCODE_F10:
                if(isComposing&&mozcSessionId!=0){
                    sendSpecialKeyToMozc(ProtoCommands.KeyEvent.SpecialKey.F10);
                    return true;
                }
                break;
        }
// 通常文字キー入力処理
        int unicodeChar=event.getUnicodeChar();
        if(unicodeChar!=0&&!Character.isISOControl(unicodeChar)){
            char ch=(char)unicodeChar;
            String inputStr;
            if((currentMode==MODE_ALPHABET||currentMode==MODE_JP109)&&currentMode!=MODE_MUHENKAN){
                inputStr=convertUsKeyToKana(ch);
            }else{
                inputStr=String.valueOf(ch);
            }
            if(currentMode!=MODE_MUHENKAN&&currentMode!=MODE_JP109&&mozcSessionId!=0){
                ProtoCommands.KeyEvent keyEvent=ProtoCommands.KeyEvent.newBuilder()
                    .setKeyString(inputStr)
                    .build();
                ProtoCommands.Input input=ProtoCommands.Input.newBuilder()
                    .setId(mozcSessionId)
                    .setType(ProtoCommands.Input.CommandType.SEND_KEY)
                    .setKey(keyEvent)
                    .build();
                sendMozcCommandAsync(input);
            }else{
                sendText(inputStr);
            }
            return true;
        }
        return super.onKeyDown(keyCode,event);
    }
//
// ハードウェアキー離脱イベント処理
    @Override public boolean onKeyUp(int keyCode,KeyEvent event) {
        if(event.isSystem()||isSystemKey(keyCode)){
            return super.onKeyUp(keyCode,event);
        }
        if(isModeToggleShortcut(keyCode,event)){
            return true;
        }
        switch(keyCode){
            case KeyEvent.KEYCODE_ZENKAKU_HANKAKU:
            case KeyEvent.KEYCODE_EISU:
            case KeyEvent.KEYCODE_KANA:
            case KeyEvent.KEYCODE_KATAKANA_HIRAGANA:
                return true;
        }
        if((currentMode==MODE_ALPHABET||currentMode==MODE_JP109)&&!isComposing){
            return super.onKeyUp(keyCode,event);
        }
        int unicodeChar=event.getUnicodeChar();
        if(unicodeChar!=0&&!Character.isISOControl(unicodeChar)){
            return true;
        }
        switch(keyCode){
            case KeyEvent.KEYCODE_DEL:
            case KeyEvent.KEYCODE_FORWARD_DEL:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_SPACE:
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_HENKAN:
            case KeyEvent.KEYCODE_MUHENKAN:
                return true;
        }
        return super.onKeyUp(keyCode,event);
    }
//
// キーのクリックイベント処理
    @Override public void onClick(View v) {
        if(!(v instanceof KeyboardKey)){
            return;
        }
        KeyboardKey key=(KeyboardKey)v;
        int code=getKeyCode(key);
        CharSequence labelSeq=getKeyLabel(key);
        String label=labelSeq!=null?labelSeq.toString():"";
        processKeyAction(code,label);
    }
//
// モード切替キー（あキー）判定処理
    private boolean isModeSwitchKey(KeyboardKey key) {
        if(key==null){
            return false;
        }
        if(key.getId()==R.id.btn49){
            return true;
        }
        int code=getKeyCode(key);
        return code==C.Key.KEY_TO_KANA||code==C.Key.KEY_TO_ALPHA||code==C.Key.KEY_ZENKAKU_HANKAKU;
    }
//
// JP109モード切り替え処理
    private void toggleJp109Mode() {
        if(currentMode==MODE_JP109){
            currentMode=MODE_JAPANESE;
        }else{
            currentMode=MODE_JP109;
        }
        updateKeyboardKeys();
    }
//
// キーの下フリックイベント処理
    private void onFlickDown(KeyboardKey key) {
        int code=getKeyCode(key,true);
        CharSequence labelSeq=getKeyLabel(key,true);
        String label=labelSeq!=null?labelSeq.toString():"";
        processKeyAction(code,label);
    }
//
// キーの上フリックイベント処理
    private void onFlickUp(KeyboardKey key) {
        int code=getKeyCodeUp(key);
        String label=getKeyLabelUp(key);
        processKeyAction(code,label);
    }
//
// キーの左フリックイベント処理
    private void onFlickLeft(KeyboardKey key) {
        if(isModeSwitchKey(key)){
            toggleJp109Mode();
            return;
        }
        int code=getKeyCodeLeft(key);
        String label=getKeyLabelLeft(key);
        if(code!=C.Key.KEY_NULL){
            processKeyAction(code,label);
        }
    }
//
// キーの右フリックイベント処理
    private void onFlickRight(KeyboardKey key) {
        if(isModeSwitchKey(key)){
            toggleJp109Mode();
            return;
        }
        int code=getKeyCodeRight(key);
        String label=getKeyLabelRight(key);
        if(code!=C.Key.KEY_NULL){
            processKeyAction(code,label);
        }
    }
//
// モードに応じた上フリックキーラベル取得処理
    private String getKeyLabelUp(KeyboardKey key) {
        String label=null;
        if(currentMode==MODE_JAPANESE){
            label=key.getBtnLabelJU();
        }
        return label!=null?label:"";
    }
//
// モードに応じた上フリックキーコード取得処理
    private int getKeyCodeUp(KeyboardKey key) {
        int code=C.Key.KEY_NULL;
        if(currentMode==MODE_JAPANESE){
            code=key.getBtnCodeJU();
        }
        return code;
    }
//
// モードに応じた左フリックキーラベル取得処理
    private String getKeyLabelLeft(KeyboardKey key) {
        if(isModeSwitchKey(key)){
            return currentMode==MODE_JP109?C.Keyboard.LABEL_KANA:C.Keyboard.LABEL_JP109;
        }
        String label=null;
        if(currentMode==MODE_JAPANESE){
            label=key.getBtnLabelJL();
        }
        return label!=null?label:"";
    }
//
// モードに応じた左フリックキーコード取得処理
    private int getKeyCodeLeft(KeyboardKey key) {
        if(isModeSwitchKey(key)){
            return 1;
        }
        int code=C.Key.KEY_NULL;
        if(currentMode==MODE_JAPANESE){
            code=key.getBtnCodeJL();
        }
        return code;
    }
//
// モードに応じた右フリックキーラベル取得処理
    private String getKeyLabelRight(KeyboardKey key) {
        if(isModeSwitchKey(key)){
            return currentMode==MODE_JP109?C.Keyboard.LABEL_KANA:C.Keyboard.LABEL_JP109;
        }
        return "";
    }
//
// モードに応じた右フリックキーコード取得処理
    private int getKeyCodeRight(KeyboardKey key) {
        if(isModeSwitchKey(key)){
            return 1;
        }
        return C.Key.KEY_NULL;
    }
//
// フリックフラグリセット処理
    private void resetFlickFlags() {
        isFlickDown=false;
        isFlickUp=false;
        isFlickLeft=false;
        isFlickRight=false;
    }
//
// キーのタッチイベント処理 (フリック検出・キープレビュー表示・ドラッグ移動)
    @Override public boolean onTouch(View v,MotionEvent event) {
        if(v.getId()==R.id.gap_left||v.getId()==R.id.gap_right){
            Dialog dialog=getWindow();
            if(dialog==null||dialog.getWindow()==null){
                return false;
            }
            Window window=dialog.getWindow();
            switch(event.getAction()){
                case MotionEvent.ACTION_DOWN:
                    dragDownRawX=event.getRawX();
                    dragDownRawY=event.getRawY();
                    int[] loc=new int[2];
                    if(keyboardView!=null){
                        keyboardView.getLocationOnScreen(loc);
                        dragInitialWindowX=loc[0];
                        dragInitialWindowY=loc[1];
                    }else{
                        WindowManager.LayoutParams downLp=window.getAttributes();
                        if(downLp!=null){
                            dragInitialWindowX=downLp.x;
                            dragInitialWindowY=downLp.y;
                        }
                    }
                    return true;
                case MotionEvent.ACTION_MOVE:
                    float dX=event.getRawX()-dragDownRawX;
                    float dY=event.getRawY()-dragDownRawY;
                    if(Math.hypot(dX,dY)>10.0f){
                        if(!isFloating){
                            isFloating=true;
                            unregisterTiltSensor();
                        }
                        setDraggingAlpha();
                    }
                    if(isFloating){
                        WindowManager.LayoutParams moveLp=window.getAttributes();
                        if(moveLp!=null){
                            int displayWidth=getResources().getDisplayMetrics().widthPixels;
                            int targetWidth=(displayWidth>C.Preferences.maxPhoneWidth)?
                                Math.min(displayWidth,C.Preferences.maxKeyboardWidth):displayWidth;
                            moveLp.gravity=Gravity.LEFT|Gravity.TOP;
                            moveLp.flags|=WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL;
                            moveLp.width=targetWidth;
                            moveLp.height=ViewGroup.LayoutParams.WRAP_CONTENT;
                            moveLp.x=(int)(dragInitialWindowX+dX);
                            moveLp.y=(int)(dragInitialWindowY+dY);
                            if(keyboardView!=null){
                                keyboardView.setPadding(0,0,0,0);
                            }
                            window.setAttributes(moveLp);
                            updateCandidateWindowPosition();
                        }
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if(isFloating){
                        View activeView=findActiveKeyboardView();
                        if(activeView!=null){
                            int[] upLoc=new int[2];
                            activeView.getLocationOnScreen(upLoc);
                            int currentBottom=upLoc[1]+activeView.getHeight();
                            int screenHeight=getResources().getDisplayMetrics().heightPixels;
                            float density=getResources().getDisplayMetrics().density;
                            int snapMargin=(int)(30*density);
                            if(currentBottom>=screenHeight-snapMargin){
                                resetFloatingState();
                            }
                        }
                    }
                    restoreAlphaWithAnimation();
                    return true;
            }
            return false;
        }
        if(!(v instanceof KeyboardKey)){
            return false;
        }
        KeyboardKey key=(KeyboardKey)v;
        int action=event.getAction();
        float density=getResources().getDisplayMetrics().density;
        float flickThreshold=20.0f*density;
        switch(action){
            case MotionEvent.ACTION_DOWN:
// タッチ開始座標保持およびリピート停止・プレビュー表示
                touchDownX=event.getX();
                touchDownY=event.getY();
                resetFlickFlags();
                stopKeyRepeat();
                showKeyPreview(key,false,false,false,false);
                return false;
            case MotionEvent.ACTION_MOVE:
// フリック状態判定およびプレビュー更新
                float deltaY=event.getY()-touchDownY;
                float deltaX=event.getX()-touchDownX;
                boolean newFlickDown=(deltaY>flickThreshold&&deltaY>Math.abs(deltaX));
                boolean newFlickUp=(deltaY<-flickThreshold&&-deltaY>Math.abs(deltaX));
                boolean newFlickRight=(deltaX>flickThreshold&&deltaX>Math.abs(deltaY));
                boolean newFlickLeft=(deltaX<-flickThreshold&&-deltaX>Math.abs(deltaY));
                if(newFlickDown!=isFlickDown||newFlickUp!=isFlickUp||
                    newFlickLeft!=isFlickLeft||newFlickRight!=isFlickRight){
                    isFlickDown=newFlickDown;
                    isFlickUp=newFlickUp;
                    isFlickLeft=newFlickLeft;
                    isFlickRight=newFlickRight;
                    if(isFlickDown||isFlickUp||isFlickLeft||isFlickRight){
                        stopKeyRepeat();
                    }
                    showKeyPreview(key,isFlickDown,isFlickUp,isFlickLeft,isFlickRight);
                }
                return isFlickDown||isFlickUp||isFlickLeft||isFlickRight;
            case MotionEvent.ACTION_UP:
// キーリピート停止
                boolean wasRepeating=isRepeating;
                stopKeyRepeat();
// フリック確定時の入力実行
                float upDeltaY=event.getY()-touchDownY;
                float upDeltaX=event.getX()-touchDownX;
                if(isFlickDown||(upDeltaY>flickThreshold&&upDeltaY>Math.abs(upDeltaX))){
                    resetFlickFlags();
                    key.setPressed(false);
                    onFlickDown(key);
                    return true;
                }
                if(isFlickUp||(upDeltaY<-flickThreshold&&-upDeltaY>Math.abs(upDeltaX))){
                    resetFlickFlags();
                    key.setPressed(false);
                    onFlickUp(key);
                    return true;
                }
                if(isFlickLeft||(upDeltaX<-flickThreshold&&-upDeltaX>Math.abs(upDeltaY))){
                    resetFlickFlags();
                    key.setPressed(false);
                    onFlickLeft(key);
                    return true;
                }
                if(isFlickRight||(upDeltaX>flickThreshold&&upDeltaX>Math.abs(upDeltaY))){
                    resetFlickFlags();
                    key.setPressed(false);
                    onFlickRight(key);
                    return true;
                }
                resetFlickFlags();
                if(wasRepeating){
                    key.setPressed(false);
                    return true;
                }
                return false;
            case MotionEvent.ACTION_CANCEL:
// タッチキャンセル処理およびリピート停止・プレビュー非表示
                stopKeyRepeat();
                dismissKeyPreview();
                resetFlickFlags();
                return false;
        }
        return false;
    }
//
// キーのロングタップイベント処理
    @Override public boolean onLongClick(View v) {
        if(isFlickDown||isFlickUp||isFlickLeft||isFlickRight){
            return true;
        }
        if(!(v instanceof KeyboardKey)){
            return false;
        }
        KeyboardKey key=(KeyboardKey)v;
        int codeLong=key.getBtnCodeLongTap();
        int code;
        String label;
        if(codeLong!=C.Key.KEY_NULL&&codeLong!=-1){
            code=codeLong;
            label=null;
        }else{
            code=getKeyCode(key);
            CharSequence labelSeq=getKeyLabel(key);
            label=labelSeq!=null?labelSeq.toString():"";
        }
        if(code!=C.Key.KEY_NULL){
            dismissKeyPreview();
            startKeyRepeat(code,label);
            return true;
        }
        return false;
    }
//
// キーリピート開始処理
    private void startKeyRepeat(int code,String label) {
        stopKeyRepeat();
        repeatCode=code;
        repeatLabel=label;
        processKeyAction(repeatCode,repeatLabel);
        if(code!=C.Key.KEY_SHIFT&&code!=C.Key.KEY_TO_ALPHA&&code!=C.Key.KEY_TO_KANA){
            isRepeating=true;
            popupHandler.postDelayed(keyRepeatRunnable,C.KEY_REPEAT_INTERVAL_MS);
        }
    }
//
// キーリピート停止処理
    private void stopKeyRepeat() {
        isRepeating=false;
        popupHandler.removeCallbacks(keyRepeatRunnable);
    }
//
// キープレビューポップアップ表示処理
    private void showKeyPreview(KeyboardKey key,boolean isFlickDown,boolean isFlickUp,
        boolean isFlickLeft,boolean isFlickRight) {
        if(key==null){
            return;
        }
        CharSequence label;
        int code;
        if(isFlickLeft){
            label=getKeyLabelLeft(key);
            code=getKeyCodeLeft(key);
        }else if(isFlickRight){
            label=getKeyLabelRight(key);
            code=getKeyCodeRight(key);
        }else if(isFlickUp){
            label=getKeyLabelUp(key);
            code=getKeyCodeUp(key);
        }else{
            boolean shifted=isFlickDown||isShifted;
            label=getKeyLabel(key,shifted);
            code=getKeyCode(key,shifted);
        }
        if(label==null||label.toString().trim().isEmpty()||code<=0){
            dismissKeyPreview();
            return;
        }
        popupHandler.removeCallbacks(dismissPopupRunnable);
        if(keyPreviewPopup==null){
            View popupView=getThemedLayoutInflater().inflate(R.layout.key_popup_view,null);
            keyPreviewText=(TextView)popupView;
            keyPreviewPopup=new PopupWindow(popupView,ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,false);
            keyPreviewPopup.setTouchable(false);
            keyPreviewPopup.setClippingEnabled(false);
        }
        if(keyPreviewText!=null)keyPreviewText.setText(label);
        int[] location=new int[2];
        key.getLocationInWindow(location);
        int keyX=location[0];
        int keyY=location[1];
        int keyWidth=key.getWidth();
        int previewWidth=getResources().getDimensionPixelSize(R.dimen.keypreview_width);
        int previewHeight=getResources().getDimensionPixelSize(R.dimen.keypreview_height);
        int popupWidth=Math.max(keyWidth,previewWidth);
        int popupHeight=previewHeight;
        int x=keyX+(keyWidth-popupWidth)/2;
        int y=keyY-popupHeight;
        if(keyPreviewPopup.isShowing()){
            keyPreviewPopup.update(x,y,popupWidth,popupHeight);
        }else if(keyboardView!=null&&keyboardView.getWindowToken()!=null){
            keyPreviewPopup.setWidth(popupWidth);
            keyPreviewPopup.setHeight(popupHeight);
            keyPreviewPopup.showAtLocation(keyboardView,Gravity.NO_GRAVITY,x,y);
        }
        popupHandler.postDelayed(dismissPopupRunnable,C.KEY_PREVIEW_TIMEOUT_MS);
    }
//
// キープレビューポップアップ非表示処理
    private void dismissKeyPreview() {
        popupHandler.removeCallbacks(dismissPopupRunnable);
        if(keyPreviewPopup!=null&&keyPreviewPopup.isShowing()){
            keyPreviewPopup.dismiss();
        }
    }
}
