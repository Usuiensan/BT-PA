package jp.btpa;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final int MIC_PERMISSION = 1;
    private static final int INK = 0xFF101519;
    private static final int AMBER = 0xFFFFC668;
    private static final int CONNECTING = 0xFFA8D3FF;
    private static final int WAITING = 0xFF9DDCC7;
    private static final int LIVE = 0xFFF48768;

    private enum Mode {
        HOLD("長押し", "押し続けて話す"),
        TOGGLE("切替", "タップで送信"),
        VOICE("音量検知", "タップで待機");

        final String label;
        final String ready;

        Mode(String label, String ready) {
            this.label = label;
            this.ready = ready;
        }
    }

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private AudioManager audio;
    private TextView status;
    private Button ptt;
    private GradientDrawable buttonSurface;
    private LinearLayout voiceControls;
    private ProgressBar meter;
    private int sensitivity;
    private PttAudio session;
    private Mode mode = Mode.HOLD;
    private int heldPointer = -1;
    private int heldKey;

    private final AudioDeviceCallback devices = new AudioDeviceCallback() {
        @Override public void onAudioDevicesAdded(AudioDeviceInfo[] added) {
            if (session == null) showReady();
        }

        @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) {
            for (AudioDeviceInfo device : removed) {
                if (session != null && device.getId() == session.speaker.getId()) stopSending();
            }
            if (session == null) showReady();
        }
    };

    @Override public void onCreate(Bundle savedState) {
        super.onCreate(savedState);
        if (savedState != null) mode = Mode.valueOf(savedState.getString("mode", Mode.HOLD.name()));
        sensitivity = getPreferences(MODE_PRIVATE).getInt("sensitivity", VoiceGate.DEFAULT_SENSITIVITY);
        audio = getSystemService(AudioManager.class);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        LinearLayout screen = new LinearLayout(this);
        screen.setOrientation(LinearLayout.VERTICAL);
        screen.setBackgroundColor(INK);
        screen.setOnApplyWindowInsetsListener((view, insets) -> {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                var safe = insets.getInsets(android.view.WindowInsets.Type.systemBars()
                        | android.view.WindowInsets.Type.displayCutout());
                view.setPadding(dp(16) + safe.left, dp(12) + safe.top,
                        dp(16) + safe.right, dp(16) + safe.bottom);
            } else {
                view.setPadding(dp(16), dp(12), dp(16), dp(16));
            }
            return insets;
        });

        TextView title = new TextView(this);
        title.setText("BT-PA");
        title.setTextColor(Color.WHITE);
        title.setTextSize(24);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        screen.addView(title);

        status = new TextView(this);
        status.setTextColor(0xFFD1D9DD);
        status.setTextSize(16);
        status.setMaxLines(2);
        status.setAccessibilityLiveRegion(TextView.ACCESSIBILITY_LIVE_REGION_POLITE);
        LinearLayout.LayoutParams statusLayout = new LinearLayout.LayoutParams(-1, -2);
        statusLayout.setMargins(0, dp(3), 0, dp(4));
        screen.addView(status, statusLayout);

        RadioGroup modes = new RadioGroup(this);
        modes.setOrientation(RadioGroup.HORIZONTAL);
        Mode[] choices = Mode.values();
        for (Mode choice : choices) {
            RadioButton item = new RadioButton(this);
            item.setId(choice.ordinal() + 1);
            item.setText(choice.label);
            item.setTextSize(15);
            item.setMinHeight(dp(48));
            item.setButtonTintList(ColorStateList.valueOf(AMBER));
            modes.addView(item, new RadioGroup.LayoutParams(0, -2, 1));
        }
        modes.check(mode.ordinal() + 1);
        LinearLayout.LayoutParams modesLayout = new LinearLayout.LayoutParams(-1, -2);
        modesLayout.bottomMargin = dp(8);
        screen.addView(modes, modesLayout);

        voiceControls = new LinearLayout(this);
        voiceControls.setOrientation(LinearLayout.VERTICAL);
        meter = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        meter.setMax(60);
        meter.setProgressTintList(ColorStateList.valueOf(WAITING));
        meter.setContentDescription("マイク入力");
        addVoiceControl("マイク入力", meter, 12);
        SeekBar sensitivitySlider = new SeekBar(this);
        sensitivitySlider.setContentDescription("音量検知の感度。右に動かすと小さい音でも反応します");
        sensitivitySlider.setMax(VoiceGate.MAX_SENSITIVITY);
        sensitivitySlider.setProgress(sensitivity);
        sensitivitySlider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                sensitivity = value;
                if (fromUser) getPreferences(MODE_PRIVATE).edit().putInt("sensitivity", value).apply();
                if (session != null && mode == Mode.VOICE) session.voiceThreshold = VoiceGate.thresholdFor(value);
            }

            @Override public void onStartTrackingTouch(SeekBar bar) {}
            @Override public void onStopTrackingTouch(SeekBar bar) {}
        });
        addVoiceControl("感度（低 → 高）", sensitivitySlider, 48);
        screen.addView(voiceControls);

        ptt = new Button(this);
        ptt.setAllCaps(false);
        ptt.setGravity(Gravity.CENTER);
        ptt.setTextSize(38);
        ptt.setTextColor(INK);
        ptt.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        buttonSurface = new GradientDrawable();
        buttonSurface.setCornerRadius(dp(28));
        ptt.setBackground(new RippleDrawable(ColorStateList.valueOf(0x44000000), buttonSurface, null));
        ptt.setOnTouchListener((view, event) -> mode == Mode.HOLD && handleTouch(event));
        ptt.setOnKeyListener((view, key, event) -> mode == Mode.HOLD && handleHoldKey(key, event));
        ptt.setOnClickListener(view -> {
            if (!hasMicPermission()) requestMicPermission();
            else if (session != null) finishPress();
            else {
                AudioDeviceInfo speaker = PttAudio.findSpeaker(audio);
                if (speaker == null) openBluetoothSettings();
                else if (mode == Mode.HOLD) status.setText("押し続けている間だけ送信します");
                else startSending(speaker);
            }
        });
        modes.setOnCheckedChangeListener((group, id) -> {
            if (id < 1) return;
            stopSending();
            mode = choices[id - 1];
            showReady();
        });
        screen.addView(ptt, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(screen);
        showReady();
    }

    @Override protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString("mode", mode.name());
    }

    @Override protected void onResume() {
        super.onResume();
        audio.registerAudioDeviceCallback(devices, null);
        showReady();
    }

    @Override protected void onPause() {
        stopSending();
        audio.unregisterAudioDeviceCallback(devices);
        super.onPause();
    }

    @Override protected void onDestroy() {
        worker.shutdown();
        super.onDestroy();
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!hasFocus && session != null) {
            stopSending();
            showReady();
        }
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == MIC_PERMISSION) showReady();
    }

    private boolean handleHoldKey(int key, KeyEvent event) {
        if (key != KeyEvent.KEYCODE_SPACE && key != KeyEvent.KEYCODE_ENTER && key != KeyEvent.KEYCODE_DPAD_CENTER) return false;
        if (heldKey == key) {
            if (event.getAction() == KeyEvent.ACTION_UP) finishPress();
            return true;
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0 && beginHold()) {
            heldKey = key;
            return true;
        }
        return false;
    }

    private boolean handleTouch(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            if (!beginHold()) return false;
            heldPointer = event.getPointerId(0);
            return true;
        }
        if (heldPointer == -1) return false;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP:
                if (heldPointer != event.getPointerId(event.getActionIndex())) break;
                // The originating finger was released.
            case MotionEvent.ACTION_CANCEL:
                finishPress();
                break;
            default:
                break;
        }
        return true;
    }

    private boolean beginHold() {
        if (session != null || !hasMicPermission()) return false;
        AudioDeviceInfo speaker = PttAudio.findSpeaker(audio);
        if (speaker == null) return false;
        ptt.setPressed(true);
        startSending(speaker);
        return true;
    }

    private void startSending(AudioDeviceInfo speaker) {
        PttAudio press = new PttAudio(speaker);
        Mode activeMode = mode;
        if (activeMode == Mode.VOICE) press.voiceThreshold = VoiceGate.thresholdFor(sensitivity);
        session = press;
        status.setText("接続中 · " + speaker.getProductName());
        setButton(activeMode == Mode.HOLD ? "接続中…\nそのまま押す" : "接続中…\nタップで停止", CONNECTING);
        worker.execute(() -> {
            String error = press.run(audio, transmitting -> runOnUiThread(() -> {
                if (session != press) return;
                status.setText("出力 · " + speaker.getProductName());
                if (!transmitting) setButton("音量検知中\nタップで停止", WAITING);
                else if (activeMode == Mode.HOLD) setButton("送信中\n離すと停止", LIVE);
                else setButton("送信中\nタップで停止", LIVE);
            }), level -> runOnUiThread(() -> {
                if (session == press) meter.setProgress(level, true);
            }));
            runOnUiThread(() -> {
                if (session != press) return;
                stopSending();
                showReady();
                if (error != null) status.setText(error);
            });
        });
    }

    private void finishPress() {
        if (session == null) return;
        stopSending();
        showReady();
        status.setText("停止しました");
    }

    private void stopSending() {
        heldPointer = -1;
        heldKey = KeyEvent.KEYCODE_UNKNOWN;
        ptt.setPressed(false);
        meter.setProgress(0);
        if (session == null) return;
        session.cancelled = true;
        session = null;
    }

    private boolean hasMicPermission() {
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestMicPermission() {
        requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, MIC_PERMISSION);
    }

    private void openBluetoothSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS));
        } catch (ActivityNotFoundException error) {
            status.setText("Android の設定から Bluetooth スピーカーを接続してください");
        }
    }

    private void showReady() {
        voiceControls.setVisibility(mode == Mode.VOICE ? View.VISIBLE : View.GONE);
        AudioDeviceInfo speaker = PttAudio.findSpeaker(audio);
        if (!hasMicPermission()) {
            status.setText("マイクの使用を許可してください");
            setButton("マイクを許可", AMBER);
        } else if (speaker == null) {
            status.setText("Bluetooth スピーカーを接続してください");
            setButton("スピーカーを接続", CONNECTING);
        } else {
            status.setText("出力 · " + speaker.getProductName());
            setButton(mode.ready, AMBER);
        }
    }

    private void setButton(String label, int color) {
        ptt.setText(label);
        buttonSurface.setColor(color);
    }

    private void addVoiceControl(String label, View control, int height) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = new TextView(this);
        name.setText(label);
        name.setTextColor(0xFFD1D9DD);
        row.addView(name, new LinearLayout.LayoutParams(dp(112), -2));
        row.addView(control, new LinearLayout.LayoutParams(0, dp(height), 1));
        voiceControls.addView(row, new LinearLayout.LayoutParams(-1, -2));
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
