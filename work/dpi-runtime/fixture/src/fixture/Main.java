package fixture;

import android.app.Activity;
import android.content.Intent;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Color;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Self-owned probe only; never contains or runs user APK code. */
public class Main extends Activity {
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        render("created");
    }

    @Override public void onResume() {
        super.onResume();
        record("resumed");
    }

    @Override public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        render("configuration");
    }

    protected void render(String event) {
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        final TextView status = new TextView(this);
        status.setText(record(event));
        status.setTextSize(18);
        content.addView(status);
        final View sizeProbe = new View(this);
        sizeProbe.setContentDescription("100dp × 24dp 尺寸参照");
        sizeProbe.setBackgroundColor(Color.rgb(20, 150, 90));
        float density = getResources().getDisplayMetrics().density;
        content.addView(sizeProbe, new LinearLayout.LayoutParams(
                Math.round(100 * density), Math.round(24 * density)));
        Button next = new Button(this);
        next.setText("普通页面");
        next.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) { startActivity(new Intent(Main.this, Second.class)); }
        });
        content.addView(next);
        Button remote = new Button(this);
        remote.setText("独立进程页面");
        remote.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) { startActivity(new Intent(Main.this, Remote.class)); }
        });
        content.addView(remote);
        Button configuration = new Button(this);
        configuration.setText("自行处理旋转页面");
        configuration.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) { startActivity(new Intent(Main.this, Config.class)); }
        });
        content.addView(configuration);
        Button touch = new Button(this);
        touch.setText("正常触摸计数：0");
        touch.setTag(Integer.valueOf(0));
        touch.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) {
                int value = ((Integer) view.getTag()).intValue() + 1;
                view.setTag(Integer.valueOf(value));
                ((Button) view).setText("正常触摸计数：" + value);
            }
        });
        content.addView(touch);
        setContentView(content);
        status.post(new Runnable() {
            @Override public void run() {
                Configuration config = getResources().getConfiguration();
                Log.i("DeepalDpiProbe", getClass().getSimpleName() + " measured"
                        + " package=" + getPackageName()
                        + " activity=" + Main.this.getClass().getSimpleName()
                        + " dpi=" + config.densityDpi
                        + " dm=" + getResources().getDisplayMetrics().densityDpi
                        + " system=" + Resources.getSystem().getDisplayMetrics().densityDpi
                        + " textPx=" + status.getTextSize()
                        + " statusWidthPx=" + status.getMeasuredWidth()
                        + " statusHeightPx=" + status.getMeasuredHeight()
                        + " refWidthPx=" + sizeProbe.getMeasuredWidth()
                        + " refHeightPx=" + sizeProbe.getMeasuredHeight()
                        + " font=" + config.fontScale + " orientation=" + config.orientation
                        + " uiMode=" + config.uiMode + " locale=" + config.locale);
            }
        });
    }

    protected String record(String event) {
        Configuration config = getResources().getConfiguration();
        String message = getClass().getSimpleName() + " " + event + " package=" + getPackageName()
                + " dpi=" + config.densityDpi
                + " dm=" + getResources().getDisplayMetrics().densityDpi
                + " widthDp=" + config.screenWidthDp + " heightDp=" + config.screenHeightDp
                + " font=" + config.fontScale + " orientation=" + config.orientation
                + " uiMode=" + config.uiMode
                + " locale=" + config.locale;
        Log.i("DeepalDpiProbe", message);
        return message;
    }
}
