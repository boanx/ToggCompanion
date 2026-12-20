package com.togg.companion.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;

import com.togg.companion.R;
import com.togg.companion.core.AppLog;
import com.togg.companion.core.GezRouteBridge;
import com.togg.companion.data.SecureTokenStorage;

import java.util.Locale;

/** Streamlined dark-styled route transfer dialog with automatic URL/address resolution. */
public final class VehicleRouteDialog {
    private static final long PASTE_OR_LINK_DEBOUNCE_MS = 150L;
    private static final long TYPING_DEBOUNCE_MS = 650L;

    private final Activity activity;
    private final SecureTokenStorage storage;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final LinearLayout content;
    private final EditText input;
    private final TextView status;
    private final LinearLayout previewCard;
    private final TextView preview;
    private final RadioGroup targets;
    private final ProgressBar progress;
    private final AlertDialog dialog;
    private GezRouteBridge.GezPoint resolved;
    private GezRouteBridge.GezPoint selected;
    private Runnable pendingResolve;
    private int generation;
    private boolean resolving;
    private boolean sending;
    private boolean accepted;

    private enum Outcome { VERIFIED, ACCEPTED, UNCERTAIN, FAILED }

    public static AlertDialog show(Activity activity, SecureTokenStorage storage, String prefill) {
        return new VehicleRouteDialog(activity, storage, prefill).open();
    }

    private VehicleRouteDialog(Activity activity, SecureTokenStorage storage, String prefill) {
        this.activity = activity;
        this.storage = storage;

        content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setBackgroundColor(activity.getColor(R.color.card_bg));
        content.setPadding(dp(20), dp(14), dp(20), dp(12));

        String vehicle = storage.getPlate();
        TextView vehicleBadge = new TextView(activity);
        vehicleBadge.setText((vehicle == null || vehicle.trim().isEmpty() ? "Araç" : vehicle)
                + (canSend() ? " · Bağlı" : " · Togg ID gerekli"));
        vehicleBadge.setTextColor(activity.getColor(canSend() ? R.color.accent_togg : R.color.status_amber));
        vehicleBadge.setTextSize(12f);
        vehicleBadge.setTypeface(null, Typeface.BOLD);
        add(vehicleBadge, 10);

        input = new EditText(activity);
        input.setHint("Harita bağlantısı, adres veya koordinat");
        input.setHintTextColor(activity.getColor(R.color.text_muted));
        input.setTextColor(activity.getColor(R.color.text_primary));
        input.setTextSize(14f);
        input.setBackgroundResource(R.drawable.tile_bg);
        input.setPadding(dp(12), dp(12), dp(12), dp(12));
        input.setMinLines(2);
        input.setMaxLines(4);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        if (prefill != null && !prefill.trim().isEmpty()) input.setText(prefill.trim());
        add(input, 10);

        status = new TextView(activity);
        status.setText("Yapıştırıldığında hedef otomatik bulunur.");
        status.setTextSize(12.5f);
        status.setTextColor(activity.getColor(R.color.text_secondary));

        Button paste = new Button(activity);
        paste.setText("Panodan Yapıştır");
        paste.setAllCaps(false);
        paste.setTextSize(12.5f);
        paste.setTextColor(activity.getColor(R.color.accent_togg));
        paste.setBackgroundResource(R.drawable.btn_outline);
        paste.setOnClickListener(v -> {
            ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
            ClipData clip = clipboard == null ? null : clipboard.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0) {
                status.setText("Pano boş.");
                return;
            }
            CharSequence value = clip.getItemAt(0).coerceToText(activity);
            if (value != null && !value.toString().trim().isEmpty()) {
                input.setText(value.toString().trim());
                input.setSelection(input.getText().length());
                cancelPendingResolve();
                resolve();
            } else {
                status.setText("Panoda metin bulunamadı.");
            }
        });
        content.addView(paste, lpMatch(dp(42), 12));

        LinearLayout statusRow = new LinearLayout(activity);
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        progress = new ProgressBar(activity);
        progress.setVisibility(View.GONE);
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(dp(22), dp(22));
        pLp.setMarginEnd(dp(8));
        statusRow.addView(progress, pLp);

        statusRow.addView(status, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        add(statusRow, 10);

        previewCard = new LinearLayout(activity);
        previewCard.setOrientation(LinearLayout.VERTICAL);
        previewCard.setBackgroundResource(R.drawable.tile_bg);
        previewCard.setPadding(dp(12), dp(12), dp(12), dp(12));
        previewCard.setVisibility(View.GONE);

        preview = new TextView(activity);
        preview.setTextSize(14f);
        preview.setTypeface(null, Typeface.BOLD);
        preview.setTextColor(activity.getColor(R.color.text_primary));
        previewCard.addView(preview);

        targets = new RadioGroup(activity);
        targets.setOrientation(RadioGroup.VERTICAL);
        previewCard.addView(targets);
        add(previewCard, 4);

        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(true);
        scroll.addView(content);
        dialog = new AlertDialog.Builder(activity)
                .setTitle("Araca Rota Gönder")
                .setView(scroll)
                .setNegativeButton("Kapat", null)
                .setPositiveButton("Gönder", null)
                .create();
        dialog.setOnShowListener(ignored -> {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> send());
            updateSendButton();
            if (input.getText().toString().trim().length() > 0) resolve();
        });
        dialog.setOnDismissListener(ignored -> {
            generation++;
            cancelPendingResolve();
            mainHandler.removeCallbacksAndMessages(null);
        });
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                generation++;
                cancelPendingResolve();
                resolved = null;
                selected = null;
                accepted = false;
                resolving = false;
                targets.removeAllViews();
                preview.setText("");
                previewCard.setVisibility(View.GONE);
                progress.setVisibility(View.GONE);
                String text = s == null ? "" : s.toString().trim();
                if (text.isEmpty()) {
                    status.setText("Yapıştırıldığında hedef otomatik bulunur.");
                    updateSendButton();
                    return;
                }
                status.setText("Hedef çözümleniyor...");
                updateSendButton();
                long delay = looksImmediateTarget(text, count - before)
                        ? PASTE_OR_LINK_DEBOUNCE_MS : TYPING_DEBOUNCE_MS;
                pendingResolve = VehicleRouteDialog.this::resolve;
                mainHandler.postDelayed(pendingResolve, delay);
            }
            @Override public void afterTextChanged(Editable s) { }
        });
    }

    private AlertDialog open() {
        dialog.show();
        return dialog;
    }

    private void cancelPendingResolve() {
        if (pendingResolve != null) {
            mainHandler.removeCallbacks(pendingResolve);
            pendingResolve = null;
        }
    }

    private static boolean looksImmediateTarget(String text, int delta) {
        String lower = text.toLowerCase(Locale.ROOT);
        if (delta > 6 || lower.startsWith("http://") || lower.startsWith("https://")
                || lower.startsWith("geo:") || lower.startsWith("google.navigation:")
                || lower.contains("maps.app.goo.gl") || lower.contains("google.com/maps")
                || lower.contains("abetterrouteplanner.com")) {
            return true;
        }
        return text.matches(".*-?\\d{1,3}\\.\\d+\\s*,\\s*-?\\d{1,3}\\.\\d+.*");
    }

    private void resolve() {
        if (sending || !active()) return;
        cancelPendingResolve();
        String source = input.getText().toString().trim();
        if (source.isEmpty()) {
            status.setText("Bir hedef girin.");
            progress.setVisibility(View.GONE);
            updateSendButton();
            return;
        }
        final int requestGeneration = ++generation;
        resolved = null;
        selected = null;
        accepted = false;
        resolving = true;
        targets.removeAllViews();
        preview.setText("");
        previewCard.setVisibility(View.GONE);
        progress.setVisibility(View.VISIBLE);
        status.setText("Hedef çözümleniyor...");
        updateSendButton();

        GezRouteBridge.resolveAsync(activity.getApplicationContext(), source, new GezRouteBridge.Callback() {
            @Override
            public void onResolved(GezRouteBridge.GezPoint point) {
                if (!active() || requestGeneration != generation) return;
                resolving = false;
                progress.setVisibility(View.GONE);
                resolved = point;
                selected = point;
                showPreview();
                status.setText(canSend() ? "Gönderime hazır." : "Göndermek için Togg ID girişi gerekli.");
                updateSendButton();
            }

            @Override
            public void onError(String error) {
                if (!active() || requestGeneration != generation) return;
                resolving = false;
                progress.setVisibility(View.GONE);
                status.setText(AppLog.userMessage(activity, "ROUTE", error, "Hedef bulunamadı."));
                updateSendButton();
            }
        });
    }

    private void showPreview() {
        previewCard.setVisibility(View.VISIBLE);
        preview.setText(resolved.hasMultipleStops() ? resolved.stops.size() + " duraklı rota" : describe(resolved));
        if (!resolved.hasMultipleStops()) return;
        RadioButton whole = choice("Tüm rota");
        targets.addView(whole);
        whole.setChecked(true);
        whole.setOnClickListener(v -> selectTarget(resolved));
        for (int i = 0; i < resolved.stops.size(); i++) {
            GezRouteBridge.GezPoint point = resolved.stops.get(i);
            String role = i == 0 ? "Başlangıç" : i == resolved.stops.size() - 1 ? "Varış" : "Ara durak " + i;
            RadioButton stop = choice(role + ": " + safeName(point));
            targets.addView(stop);
            stop.setOnClickListener(v -> selectTarget(point));
        }
    }

    private void selectTarget(GezRouteBridge.GezPoint point) {
        selected = point;
        accepted = false;
        status.setText(point.hasMultipleStops() ? "Tüm rota seçildi." : safeName(point) + " seçildi.");
        updateSendButton();
    }

    private void send() {
        if (sending || resolving || selected == null || accepted) return;
        if (!canSend()) {
            status.setText("Togg ID oturumu ve gerçek VIN gerekli.");
            return;
        }
        final GezRouteBridge.GezPoint route = selected;
        sending = true;
        setEditingEnabled(false);
        progress.setVisibility(View.VISIBLE);
        status.setText("Araca gönderiliyor...");
        updateSendButton();
        dialog.setCancelable(false);
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
        GezRouteBridge.dispatchToVehicleCloud(activity.getApplicationContext(), storage, route,
                new GezRouteBridge.CloudCallback() {
                    @Override public void onSuccess(String message) {
                        activity.runOnUiThread(() -> complete(Outcome.VERIFIED, message));
                    }
                    @Override public void onAccepted(String message) {
                        activity.runOnUiThread(() -> complete(Outcome.ACCEPTED, message));
                    }
                    @Override public void onUncertain(String message) {
                        activity.runOnUiThread(() -> complete(Outcome.UNCERTAIN, message));
                    }
                    @Override public void onError(String message) {
                        activity.runOnUiThread(() -> complete(Outcome.FAILED, message));
                    }
                });
    }

    private void complete(Outcome outcome, String message) {
        sending = false;
        AppLog.event(activity, "ROUTE", outcome.name() + " " + message);
        if (!active()) return;
        accepted = outcome == Outcome.VERIFIED || outcome == Outcome.ACCEPTED;
        progress.setVisibility(View.GONE);
        setEditingEnabled(true);
        dialog.setCancelable(true);
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(true);
        switch (outcome) {
            case VERIFIED:
                status.setText("Hedef araca kaydedildi.");
                break;
            case ACCEPTED:
                status.setText("Hedef kabul edildi. Araç ekranını kontrol edin.");
                break;
            case UNCERTAIN:
                status.setText("Sonuç alınamadı. Yeniden göndermeden araç ekranına bakın.");
                break;
            default:
                status.setText("Gönderilemedi. Bağlantıyı kontrol edin.");
                break;
        }
        updateSendButton();
    }

    private boolean active() {
        return dialog.isShowing() && !activity.isFinishing() && !activity.isDestroyed();
    }

    private boolean canSend() {
        return storage.hasValidToken() && !storage.isDemoMode() && !storage.isDemoVin();
    }

    private void updateSendButton() {
        if (!dialog.isShowing()) return;
        Button send = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        send.setEnabled(!sending && !resolving && !accepted && selected != null && canSend());
        send.setText(sending ? "Gönderiliyor..." : accepted ? "Gönderildi" : "Gönder");
    }

    private void setEditingEnabled(boolean enabled) {
        input.setEnabled(enabled);
        for (int i = 0; i < content.getChildCount(); i++) {
            View view = content.getChildAt(i);
            if (view instanceof Button) view.setEnabled(enabled);
        }
        for (int i = 0; i < targets.getChildCount(); i++) targets.getChildAt(i).setEnabled(enabled);
    }

    private RadioButton choice(String label) {
        RadioButton button = new RadioButton(activity);
        button.setId(View.generateViewId());
        button.setText(label);
        button.setTextSize(13f);
        button.setTextColor(activity.getColor(R.color.text_primary));
        button.setMinHeight(dp(42));
        return button;
    }

    private static String safeName(GezRouteBridge.GezPoint point) {
        return (point.name == null || point.name.trim().isEmpty()) ? "Hedef" : point.name.trim();
    }

    private static String describe(GezRouteBridge.GezPoint point) {
        return safeName(point) + String.format(Locale.US, "\n%.5f, %.5f", point.lat, point.lon);
    }

    private LinearLayout.LayoutParams lpMatch(int height, int bottomMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, height);
        lp.bottomMargin = dp(bottomMarginDp);
        return lp;
    }

    private void add(View view, int bottomMarginDp) {
        content.addView(view, lpMatch(ViewGroup.LayoutParams.WRAP_CONTENT, bottomMarginDp));
    }

    private int dp(int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }
}
