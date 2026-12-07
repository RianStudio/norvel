package app.rianstudio.norvel.mail;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.WindowManager;
import android.widget.Button;
import java.util.Arrays;
import java.util.HashSet;

/** Isolated test receiver with one fixed synthetic payload and no mail account. */
public final class MailFixtureActivity extends Activity {
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        Intent intent = getIntent();
        Bundle extras = intent.getExtras();
        String text = intent.getStringExtra(Intent.EXTRA_TEXT);
        boolean edited = "Shopping list only\nBudget pending confirmation".equals(text);
        int grants = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION |
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION;
        if (!"app.rianstudio.norvel.remindercheck.test".equals(getPackageName()) ||
            !Intent.ACTION_SENDTO.equals(intent.getAction()) || !"mailto:".equals(intent.getDataString()) ||
            intent.getType() != null || extras == null || intent.getClipData() != null ||
            (intent.getFlags() & grants) != 0 || !extras.keySet().equals(new HashSet<>(Arrays.asList(
                Intent.EXTRA_EMAIL, Intent.EXTRA_SUBJECT, Intent.EXTRA_TEXT))) ||
            !Arrays.equals(new String[]{"fixture@example.invalid"}, extras.getStringArray(Intent.EXTRA_EMAIL)) ||
            !"Task Draft".equals(extras.getString(Intent.EXTRA_SUBJECT)) ||
            (!edited && !"Synthetic shopping [1]\n?bcc=fixture&subject=Note [1]".equals(text))) {
            finish();
            return;
        }
        Button discard = new Button(this);
        discard.setAllCaps(false);
        discard.setText(edited ? "Discard edited email draft" : "Discard synthetic email draft");
        discard.setOnClickListener(v -> finish());
        setContentView(discard);
    }
}
