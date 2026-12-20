package com.togg.companion.ui;

import android.app.Activity;
import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.togg.companion.R;
import com.togg.companion.core.OdometerExport;
import com.togg.companion.data.OdometerExportStore;
import com.togg.companion.data.SecureTokenStorage;
import com.togg.companion.service.OdometerExportJobService;

import java.text.DateFormat;
import java.util.Calendar;
import java.util.Date;

/** Streamlined Google Drive JSON odometer backup screen. */
public final class OdometerExportActivity extends Activity {
    private static final int CREATE_JSON = 4201;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private OdometerExportStore config;
    private Switch enabled;
    private EditText interval;
    private TextView status;
    private TextView destination;
    private Button date;
    private Button time;
    private long first;

    private final Runnable refresh = new Runnable() {
        @Override
        public void run() {
            renderStatus();
            handler.postDelayed(this, 2000);
        }
    };

    @Override
    protected void attachBaseContext(android.content.Context newBase) {
        android.content.res.Configuration c = new android.content.res.Configuration(
                newBase.getResources().getConfiguration());
        c.uiMode = (c.uiMode & ~android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                | android.content.res.Configuration.UI_MODE_NIGHT_YES;
        super.attachBaseContext(newBase.createConfigurationContext(c));
    }

    @Override
    public void onCreate(Bundle saved) {
        setTheme(R.style.Theme_ToggCompanion_Dark);
        super.onCreate(saved);
        config = new OdometerExportStore(this);
        first = saved != null ? saved.getLong("first") : config.first();
        if (first <= 0) {
            Calendar c = Calendar.getInstance();
            c.add(Calendar.MINUTE, 15);
            c.set(Calendar.SECOND, 0);
            c.set(Calendar.MILLISECOND, 0);
            first = c.getTimeInMillis();
        }

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(getColor(R.color.bg_dark));
        scroll.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(52), dp(18), dp(24));
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            root.setPadding(dp(18), Math.max(insets.getSystemWindowInsetTop() + dp(12), dp(52)),
                    dp(18), Math.max(insets.getSystemWindowInsetBottom() + dp(12), dp(24)));
            return insets;
        });
        scroll.addView(root);
        setContentView(scroll);

        // Header
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        Button back = outlineBtn("← Geri", R.color.text_primary);
        back.setOnClickListener(v -> finish());
        topBar.addView(back, new LinearLayout.LayoutParams(dp(78), dp(40)));
        TextView title = new TextView(this);
        title.setText("Kilometre Yedeği");
        title.setTextColor(getColor(R.color.text_primary));
        title.setTextSize(20f);
        title.setTypeface(null, Typeface.BOLD);
        title.setPadding(dp(12), 0, 0, 0);
        topBar.addView(title);
        root.addView(topBar, lpMatchWrap(0, 16));

        // Card 1: File
        LinearLayout fileCard = card();
        TextView fTitle = sectionTitle("Google Drive Dosyası");
        fileCard.addView(fTitle);
        destination = new TextView(this);
        destination.setTextColor(getColor(R.color.text_secondary));
        destination.setTextSize(13f);
        fileCard.addView(destination, lpMatchWrap(4, 10));
        Button pickFile = outlineBtn("Dosya Oluştur / Seç", R.color.accent_togg);
        pickFile.setOnClickListener(v -> {
            Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/json")
                    .putExtra(Intent.EXTRA_TITLE, "togg-kilometre.json")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                            | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                            | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            try {
                startActivityForResult(intent, CREATE_JSON);
            } catch (Exception error) {
                message("Dosya seçici açılamadı.");
            }
        });
        fileCard.addView(pickFile, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42)));
        root.addView(fileCard, lpMatchWrap(0, 14));

        // Card 2: Schedule
        LinearLayout schedCard = card();
        LinearLayout swRow = new LinearLayout(this);
        swRow.setOrientation(LinearLayout.HORIZONTAL);
        swRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView sTitle = sectionTitle("Otomatik Yedekleme");
        swRow.addView(sTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        enabled = new Switch(this);
        enabled.setChecked(saved != null ? saved.getBoolean("enabled") : config.enabled());
        swRow.addView(enabled);
        schedCard.addView(swRow, lpMatchWrap(0, 10));

        LinearLayout dtRow = new LinearLayout(this);
        dtRow.setOrientation(LinearLayout.HORIZONTAL);
        date = outlineBtn("", R.color.text_primary);
        time = outlineBtn("", R.color.text_primary);
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(0, dp(40), 1f);
        dLp.setMarginEnd(dp(4));
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, dp(40), 1f);
        tLp.setMarginStart(dp(4));
        dtRow.addView(date, dLp);
        dtRow.addView(time, tLp);
        schedCard.addView(dtRow, lpMatchWrap(0, 12));

        date.setOnClickListener(v -> {
            Calendar c = calendar();
            new DatePickerDialog(this, (view, year, month, day) -> {
                Calendar next = calendar();
                next.set(year, month, day);
                first = next.getTimeInMillis();
                renderTime();
            }, c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH)).show();
        });
        time.setOnClickListener(v -> {
            Calendar c = calendar();
            new TimePickerDialog(this, (view, hour, minute) -> {
                Calendar next = calendar();
                next.set(Calendar.HOUR_OF_DAY, hour);
                next.set(Calendar.MINUTE, minute);
                next.set(Calendar.SECOND, 0);
                next.set(Calendar.MILLISECOND, 0);
                first = next.getTimeInMillis();
                renderTime();
            }, c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), true).show();
        });

        TextView intLbl = new TextView(this);
        intLbl.setText("Tekrar Aralığı (dakika)");
        intLbl.setTextColor(getColor(R.color.text_muted));
        intLbl.setTextSize(11.5f);
        schedCard.addView(intLbl);

        interval = new EditText(this);
        interval.setInputType(InputType.TYPE_CLASS_NUMBER);
        interval.setText(saved != null ? saved.getString("minutes") : String.valueOf(config.minutes()));
        interval.setTextColor(getColor(R.color.text_primary));
        interval.setBackgroundResource(R.drawable.tile_bg);
        interval.setPadding(dp(12), dp(10), dp(12), dp(10));
        schedCard.addView(interval, lpMatchWrap(4, 14));

        Button saveBtn = new Button(this);
        saveBtn.setText("Kaydet");
        saveBtn.setAllCaps(false);
        saveBtn.setTextSize(13.5f);
        saveBtn.setTypeface(null, Typeface.BOLD);
        saveBtn.setTextColor(getColor(R.color.white));
        saveBtn.setBackgroundResource(R.drawable.btn_gradient);
        saveBtn.setOnClickListener(v -> {
            if (save(false)) message("Ayarlar kaydedildi.");
        });
        schedCard.addView(saveBtn, lpMatchHeight(dp(46), 8));

        Button sendBtn = outlineBtn("Şimdi Gönder", R.color.accent_togg);
        sendBtn.setOnClickListener(v -> {
            if (save(true)) message(OdometerExportJobService.sendNow(this)
                    ? "Gönderim başlatıldı." : "Gönderim zaten bekliyor.");
        });
        schedCard.addView(sendBtn, lpMatchHeight(dp(42), 0));
        root.addView(schedCard, lpMatchWrap(0, 14));

        // Status Card
        LinearLayout statusCard = card();
        status = new TextView(this);
        status.setTextColor(getColor(R.color.text_secondary));
        status.setTextSize(12.5f);
        status.setLineSpacing(dp(3), 1f);
        statusCard.addView(status);
        root.addView(statusCard);

        renderTime();
        renderStatus();
    }

    private boolean save(boolean manual) {
        try {
            long minutes = Long.parseLong(interval.getText().toString().trim());
            OdometerExport.nextTime(first, minutes, System.currentTimeMillis());
            if (config.uri().isEmpty()) {
                message("Önce bir JSON dosyası seçin.");
                return false;
            }
            SecureTokenStorage auth = new SecureTokenStorage(this);
            boolean ready = auth.hasValidToken() && !auth.isDemoMode() && !auth.isDemoVin();
            if ((manual || enabled.isChecked()) && !ready) {
                message("Önce Togg ID ile giriş yapın.");
                return false;
            }
            String scope = ready ? OdometerExportStore.accountScope(auth) : config.scope();
            if ((manual || enabled.isChecked()) && scope.isEmpty()) {
                message("Togg ID bağlantısını yenileyin.");
                return false;
            }
            config.save(enabled.isChecked(), first, minutes, scope);
            if (!OdometerExportJobService.schedule(this)) {
                config.save(false, first, minutes, scope);
                enabled.setChecked(false);
                message("Planlama başarısız oldu.");
                renderStatus();
                return false;
            }
            renderStatus();
            return true;
        } catch (Exception error) {
            message("Aralık en az 15 dakika olmalıdır.");
            return false;
        }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != CREATE_JSON || result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        try {
            int flags = data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            if ((flags & Intent.FLAG_GRANT_WRITE_URI_PERMISSION) == 0) throw new SecurityException();
            if ((flags & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0) {
                getContentResolver().takePersistableUriPermission(uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            } else {
                getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            }
            String previous = config.uri();
            config.destination(uri.toString());
            enabled.setChecked(false);
            OdometerExportJobService.schedule(this);
            if (!previous.isEmpty() && !previous.equals(uri.toString())) {
                for (android.content.UriPermission grant : getContentResolver().getPersistedUriPermissions()) {
                    if (grant.getUri().toString().equals(previous)) {
                        int oldFlags = (grant.isReadPermission() ? Intent.FLAG_GRANT_READ_URI_PERMISSION : 0)
                                | (grant.isWritePermission() ? Intent.FLAG_GRANT_WRITE_URI_PERMISSION : 0);
                        try {
                            getContentResolver().releasePersistableUriPermission(grant.getUri(), oldFlags);
                        } catch (Exception ignored) { }
                    }
                }
            }
            renderStatus();
            message("Dosya seçildi.");
        } catch (Exception error) {
            message("Bu dosyaya yazma izni alınamadı.");
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.post(refresh);
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(refresh);
        super.onPause();
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        state.putLong("first", first);
        state.putBoolean("enabled", enabled.isChecked());
        state.putString("minutes", interval.getText().toString());
        super.onSaveInstanceState(state);
    }

    private void renderStatus() {
        if (status == null) return;
        destination.setText(config.uri().isEmpty() ? "Henüz dosya seçilmedi" : "togg-kilometre.json seçildi");
        String next = config.enabled() && config.next() > 0
                ? DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(new Date(config.next()))
                : "Kapalı";
        status.setText("Son güncelleme: "
                + (config.last() > 0 ? DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(new Date(config.last())) : "Yok")
                + "\nSonraki: " + next
                + "\nDurum: " + config.status());
    }

    private Calendar calendar() {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(first);
        return c;
    }

    private void renderTime() {
        date.setText(DateFormat.getDateInstance(DateFormat.MEDIUM).format(new Date(first)));
        time.setText(DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date(first)));
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackgroundResource(R.drawable.card_bg);
        c.setPadding(dp(16), dp(16), dp(16), dp(16));
        return c;
    }

    private TextView sectionTitle(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(getColor(R.color.text_primary));
        tv.setTextSize(15f);
        tv.setTypeface(null, Typeface.BOLD);
        return tv;
    }

    private Button outlineBtn(String text, int colorRes) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(12.5f);
        b.setTextColor(getColor(colorRes));
        b.setBackgroundResource(R.drawable.btn_outline);
        return b;
    }

    private LinearLayout.LayoutParams lpMatchWrap(int topDp, int bottomDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(topDp);
        lp.bottomMargin = dp(bottomDp);
        return lp;
    }

    private LinearLayout.LayoutParams lpMatchHeight(int heightPx, int bottomDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, heightPx);
        lp.bottomMargin = dp(bottomDp);
        return lp;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void message(String value) {
        Toast.makeText(this, value, Toast.LENGTH_LONG).show();
    }
}
