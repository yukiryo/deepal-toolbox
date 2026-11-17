package fixture;
import android.app.Application;
import android.util.Log;
public class ProbeApplication extends Application {
    @Override public void onCreate() {
        super.onCreate();
        Log.i("DeepalDpiProbe", "application package=" + getPackageName()
                + " dpi=" + getResources().getConfiguration().densityDpi);
    }
}
