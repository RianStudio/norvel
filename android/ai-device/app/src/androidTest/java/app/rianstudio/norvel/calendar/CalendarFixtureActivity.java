package app.rianstudio.norvel.calendar;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.provider.CalendarContract;
import android.widget.Button;
import java.util.Arrays;
import java.util.HashSet;

/** A test-APK editor with no calendar storage, enabled only for isolated handoff tests. */
public final class CalendarFixtureActivity extends Activity {
    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent intent = getIntent();
        Bundle extras = intent.getExtras();
        if (!getPackageName().equals("app.rianstudio.norvel.remindercheck.test") ||
            !Intent.ACTION_INSERT.equals(intent.getAction()) || !CalendarContract.Events.CONTENT_URI.equals(intent.getData()) ||
            !"vnd.android.cursor.dir/event".equals(intent.getType()) || extras == null || !extras.keySet().equals(new HashSet<>(Arrays.asList(CalendarContract.Events.TITLE,
                CalendarContract.EXTRA_EVENT_BEGIN_TIME, CalendarContract.EXTRA_EVENT_END_TIME))) ||
            intent.getClipData() != null || (intent.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION |
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION |
                Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)) != 0 ||
            !"Task Review".equals(extras.getString(CalendarContract.Events.TITLE))) { finish(); return; }
        long begin = extras.getLong(CalendarContract.EXTRA_EVENT_BEGIN_TIME, 0);
        long end = extras.getLong(CalendarContract.EXTRA_EVENT_END_TIME, 0);
        if (end - begin != 1800000L || begin <= System.currentTimeMillis()) { finish(); return; }
        Button cancel = new Button(this);
        cancel.setAllCaps(false);
        cancel.setText("Discard fixture " + begin);
        cancel.setOnClickListener(v -> finish());
        setContentView(cancel);
    }
}
