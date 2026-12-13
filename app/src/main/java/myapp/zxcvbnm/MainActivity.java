package myapp.zxcvbnm;
//
import android.os.Bundle;
import android.widget.TextView;
import androidx.appcompat.app.AppCompatActivity;
import androidx.preference.PreferenceFragmentCompat;
import com.google.android.material.color.DynamicColors;
//
// ユーザ辞書設定アクティビティ
public class MainActivity extends AppCompatActivity{
//
// アクティビティ生成処理
    @Override protected void onCreate(Bundle savedInstanceState) {
        DynamicColors.applyToActivityIfAvailable(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        if(savedInstanceState==null){
            getSupportFragmentManager()
                .beginTransaction()
                .replace(R.id.settings_container,new SettingsFragment())
                .commit();
        }
// バージョン情報表示処理
        TextView versionText=findViewById(R.id.version_text);
        if(versionText!=null){
            String versionStr="Version="+getResources().getString(R.string.version_name)+
                "(BUILD."+getResources().getInteger(R.integer.build_number)+")";
            versionText.setText(versionStr);
        }
    }
//
// ユーザ辞書設定フラグメント
    public static class SettingsFragment extends PreferenceFragmentCompat{
//
// プレファレンス生成処理
        @Override public void onCreatePreferences(Bundle savedInstanceState,String rootKey) {
            setPreferencesFromResource(R.xml.preferences,rootKey);
        }
    }
}
