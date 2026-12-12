package jp.btpa;

import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.media.audiofx.NoiseSuppressor;
import android.os.Build;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;

import java.util.function.Consumer;
import java.util.function.IntConsumer;

final class PttAudio {
    private static final int RATE = 48000;
    private static final int BLOCK = RATE / 200;
    private static final int PCM = AudioFormat.ENCODING_PCM_16BIT;
    private static final AudioAttributes MEDIA = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build();

    final AudioDeviceInfo speaker;
    volatile boolean cancelled;
    volatile int voiceThreshold;

    PttAudio(AudioDeviceInfo speaker) {
        this.speaker = speaker;
    }

    static AudioDeviceInfo findSpeaker(AudioManager audio) {
        if (Build.VERSION.SDK_INT >= 33) {
            for (AudioDeviceInfo device : audio.getAudioDevicesForAttributes(MEDIA)) {
                if (isBluetoothMedia(device)) return device;
            }
        }
        for (AudioDeviceInfo device : audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            if (isBluetoothMedia(device)) return device;
        }
        return null;
    }

    private static boolean isBluetoothMedia(AudioDeviceInfo device) {
        int type = device.getType();
        return type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                || type == AudioDeviceInfo.TYPE_BLE_SPEAKER
                || type == AudioDeviceInfo.TYPE_BLE_HEADSET;
    }

    String run(AudioManager audio, Consumer<Boolean> onTransmissionChanged, IntConsumer onInputLevel) {
        if (cancelled) return null;
        AudioTrack player = null;
        AudioRecord microphone = null;
        NoiseSuppressor suppressor = null;
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO);
            AudioDeviceInfo builtInMic = null;
            for (AudioDeviceInfo device : audio.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
                if (device.getType() == AudioDeviceInfo.TYPE_BUILTIN_MIC) {
                    builtInMic = device;
                    break;
                }
            }
            if (builtInMic == null) return "本体マイクが見つかりません";

            int playbackBytes = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, PCM);
            int captureBytes = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, PCM);
            if (playbackBytes < 0 || captureBytes < 0) return "音声を初期化できません";

            player = new AudioTrack.Builder().setAudioAttributes(MEDIA)
                    .setAudioFormat(format(AudioFormat.CHANNEL_OUT_MONO))
                    .setBufferSizeInBytes(Math.max(playbackBytes, BLOCK * 16))
                    .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                    .setTransferMode(AudioTrack.MODE_STREAM).build();
            if (!player.setPreferredDevice(speaker)) return "Bluetooth 出力を選べません";
            player.setBufferSizeInFrames(BLOCK * 4);
            if (Build.VERSION.SDK_INT >= 31) player.setStartThresholdInFrames(BLOCK * 2);

            microphone = new AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.MIC)
                    .setAudioFormat(format(AudioFormat.CHANNEL_IN_MONO))
                    .setBufferSizeInBytes(Math.max(captureBytes, BLOCK * 4)).build();
            if (!microphone.setPreferredDevice(builtInMic)) return "本体マイクを選べません";
            suppressor = enableNoiseSuppressor(microphone.getAudioSessionId());
            VoiceGate gate = voiceThreshold > 0 ? new VoiceGate(RATE) : null;
            // VOX already suppresses quiet input; extra attenuation would reduce its detection level.
            VoiceFilter filter = new VoiceFilter(RATE, suppressor == null && gate == null);
            short[] samples = new short[BLOCK];

            if (cancelled) return null;
            player.play();
            long deadline = SystemClock.elapsedRealtime() + 1500;
            while (!cancelled && !isSpeakerRouted(player)) {
                if (SystemClock.elapsedRealtime() >= deadline) return "Bluetooth のメディア音声を確認してください";
                if (player.write(samples, 0, samples.length, AudioTrack.WRITE_NON_BLOCKING) < 0) {
                    return "Bluetooth で再生できません";
                }
                SystemClock.sleep(5);
            }
            if (cancelled) return null;
            int bufferFrames = player.setBufferSizeInFrames(BLOCK * 4);
            if (Build.VERSION.SDK_INT >= 31) player.setStartThresholdInFrames(BLOCK * 2);
            microphone.startRecording();
            Boolean announced = null;
            int recorded = 0;
            int underruns = player.getUnderrunCount();
            long nextBufferCheck = SystemClock.elapsedRealtime() + 1000;
            long nextLevelUpdate = 0;
            int peakLevel = 0;
            while (!cancelled) {
                int count = microphone.read(samples, recorded, BLOCK - recorded, AudioRecord.READ_NON_BLOCKING);
                if (cancelled) break;
                if (count < 0) return "マイクから音声を取得できません";
                if (count == 0) {
                    SystemClock.sleep(2);
                    continue;
                }
                recorded += count;
                if (recorded < BLOCK) continue;
                recorded = 0;
                AudioDeviceInfo input = microphone.getRoutedDevice();
                if (input == null || input.getType() != AudioDeviceInfo.TYPE_BUILTIN_MIC) {
                    return "本体マイクに接続できません";
                }
                filter.apply(samples, BLOCK);
                boolean transmitting = gate == null || gate.apply(samples, voiceThreshold);
                if (gate != null) {
                    peakLevel = Math.max(peakLevel, gate.level());
                    long now = SystemClock.elapsedRealtime();
                    if (now >= nextLevelUpdate) {
                        onInputLevel.accept(peakLevel);
                        peakLevel = 0;
                        nextLevelUpdate = now + 100;
                    }
                }
                for (int offset = 0; offset < BLOCK && !cancelled;) {
                    if (!isSpeakerRouted(player)) return "Bluetooth の出力先が変わりました";
                    int written = player.write(samples, offset, BLOCK - offset, AudioTrack.WRITE_NON_BLOCKING);
                    if (written < 0) return "Bluetooth で再生できません";
                    offset += written;
                    if (written == 0) SystemClock.sleep(2);
                }
                if (!cancelled && (announced == null || announced != transmitting)) {
                    onTransmissionChanged.accept(transmitting);
                    announced = transmitting;
                }
                long now = SystemClock.elapsedRealtime();
                if (now >= nextBufferCheck) {
                    int currentUnderruns = player.getUnderrunCount();
                    if (currentUnderruns - underruns >= 2 && bufferFrames > 0
                            && bufferFrames < player.getBufferCapacityInFrames()) {
                        bufferFrames = player.setBufferSizeInFrames(bufferFrames + BLOCK * 2);
                    }
                    underruns = currentUnderruns;
                    nextBufferCheck = now + 1000;
                }
            }
            return null;
        } catch (RuntimeException error) {
            Log.w("BT-PA", "Audio session failed", error);
            return "マイクまたは Bluetooth を使用できません";
        } finally {
            if (player != null) {
                try {
                    if (player.getPlayState() == AudioTrack.PLAYSTATE_PLAYING) {
                        player.pause();
                        player.flush();
                    }
                } catch (IllegalStateException error) {
                    Log.w("BT-PA", "Playback already ended", error);
                }
                player.release();
            }
            if (suppressor != null) suppressor.release();
            if (microphone != null) microphone.release();
        }
    }

    private boolean isSpeakerRouted(AudioTrack player) {
        if (Build.VERSION.SDK_INT >= 36) {
            var devices = player.getRoutedDevices();
            return devices.size() == 1 && devices.get(0).getId() == speaker.getId();
        }
        AudioDeviceInfo device = player.getRoutedDevice();
        return device != null && device.getId() == speaker.getId();
    }

    private static AudioFormat format(int channelMask) {
        return new AudioFormat.Builder().setSampleRate(RATE).setEncoding(PCM)
                .setChannelMask(channelMask).build();
    }

    private static NoiseSuppressor enableNoiseSuppressor(int sessionId) {
        NoiseSuppressor effect = null;
        try {
            if (NoiseSuppressor.isAvailable()) {
                effect = NoiseSuppressor.create(sessionId);
                if (effect != null && (effect.getEnabled() || effect.setEnabled(true) == 0)) return effect;
            }
        } catch (RuntimeException error) {
            Log.w("BT-PA", "Platform noise suppression unavailable", error);
        }
        if (effect != null) effect.release();
        return null;
    }
}
