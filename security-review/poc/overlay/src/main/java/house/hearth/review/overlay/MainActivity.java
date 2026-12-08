package house.hearth.review.overlay;
import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
/** QA-only: start a non-touchable overlay, never request networking or read app data. */
public class MainActivity extends Activity {
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        startService(new Intent(this, ReviewOverlay.class)
                .putExtra("alpha", getIntent().getFloatExtra("alpha", 0.75f))
                .putExtra("second", getIntent().getBooleanExtra("second", false)));
        finish();
    }
}
