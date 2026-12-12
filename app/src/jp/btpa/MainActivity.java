package jp.btpa;

import android.Manifest;
import android.app.Activity;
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
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final int MIC_PERMISSION = 1;
    private static final int INK = 0xFF101519;
    private static final int AMBER = 0xFFFFC668;
    private static final int LIVE = 0xFFF48768;

    private enum Mode {
        HOLD("長押し", "押して話す"),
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
    private PttAudio session;
    private Mode mode = Mode.HOLD;
    private int heldPointer = -1;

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

        ptt = new Button(this);
        ptt.setAllCaps(false);
        ptt.setGravity(Gravity.CENTER);
        ptt.setTextSize(38);
        ptt.setTextColor(INK);
        ptt.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        ptt.setOnTouchListener((view, event) -> mode == Mode.HOLD && handleTouch(event));
        ptt.setOnKeyListener((view, key, event) -> mode == Mode.HOLD && handleHoldKey(key, event));
        ptt.setOnClickListener(view -> {
            if (!hasMicPermission()) requestMicPermission();
            else if (mode == Mode.HOLD) status.setText("押し続けている間だけ送信します");
            else if (session == null) startSending();
            else finishPress();
        });
        modes.setOnCheckedChangeListener((group, id) -> {
            if (id < 1) return;
            heldPointer = -1;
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
        heldPointer = -1;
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
            heldPointer = -1;
            stopSending();
            showReady();
        }
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == MIC_PERMISSION) showReady();
    }

    private boolean handleHoldKey(int key, KeyEvent event) {
        if (key == KeyEvent.KEYCODE_SPACE || key == KeyEvent.KEYCODE_ENTER || key == KeyEvent.KEYCODE_DPAD_CENTER) {
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) startSending();
            if (event.getAction() == KeyEvent.ACTION_UP) finishPress();
            return true;
        }
        return false;
    }

    private boolean handleTouch(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                heldPointer = event.getPointerId(0);
                startSending();
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP:
                if (heldPointer != event.getPointerId(event.getActionIndex())) break;
                // The originating finger was released.
            case MotionEvent.ACTION_CANCEL:
                heldPointer = -1;
                finishPress();
                break;
            default:
                break;
        }
        return true;
    }

    private void startSending() {
        if (session != null) return;
        if (!hasMicPermission()) {
            requestMicPermission();
            return;
        }
        AudioDeviceInfo speaker = PttAudio.findSpeaker(audio);
        if (speaker == null) {
            showReady();
            return;
        }

        PttAudio press = new PttAudio(speaker);
        Mode activeMode = mode;
        session = press;
        status.setText("接続中 · " + speaker.getProductName());
        setButton(activeMode == Mode.HOLD ? "接続中…" : "接続中…\nタップで停止", AMBER);
        worker.execute(() -> {
            String error = press.run(audio, activeMode == Mode.VOICE, transmitting -> runOnUiThread(() -> {
                if (session != press) return;
                status.setText("出力 · " + speaker.getProductName());
                if (!transmitting) setButton("待機中\nタップで停止", AMBER);
                else if (activeMode == Mode.HOLD) setButton("送信中\n離すと停止", LIVE);
                else setButton("送信中\nタップで停止", LIVE);
            }));
            runOnUiThread(() -> {
                if (session != press) return;
                session = null;
                showReady();
                if (error != null) status.setText(error);
            });
        });
    }

    private void finishPress() {
        if (session == null) return;
        stopSending();
        showReady();
    }

    private void stopSending() {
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

    private void showReady() {
        AudioDeviceInfo speaker = PttAudio.findSpeaker(audio);
        if (!hasMicPermission()) {
            status.setText("マイクの使用を許可してください");
            setButton("マイクを許可", AMBER);
        } else if (speaker == null) {
            status.setText("Bluetooth スピーカーを接続してください");
            setButton(mode.ready, 0xFFBFC8CB);
        } else {
            status.setText("出力 · " + speaker.getProductName());
            setButton(mode.ready, AMBER);
        }
    }

    private void setButton(String label, int color) {
        ptt.setText(label);
        GradientDrawable surface = new GradientDrawable();
        surface.setColor(color);
        surface.setCornerRadius(dp(28));
        ptt.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33000000), surface, null));
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
