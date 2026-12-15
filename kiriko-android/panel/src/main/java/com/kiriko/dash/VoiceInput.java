package com.kiriko.dash;

import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.speech.RecognitionListener;
import android.speech.RecognitionSupport;
import android.speech.RecognitionSupportCallback;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Turkish speech recognition for voice commands, on the phone itself when possible.
 * Prefers the on-device recognizer (Android 12+; the Turkish model is downloaded once,
 * then works in airplane mode) and falls back to the default recognizer with
 * "prefer offline". All calls on the main thread.
 */
final class VoiceInput implements RecognitionListener {
    private static final String LANGUAGE = "tr-TR";
    private final Context context;
    private final Consumer<JSONObject> emit;
    private SpeechRecognizer recognizer;
    private boolean onDevice;          // current recognizer is the on-device one
    private boolean onDeviceFailed;    // on-device refused Turkish: use the default service
    private String offline = "unknown"; // ready | downloading | unsupported | unknown
    private boolean listening;

    VoiceInput(Context context, Consumer<JSONObject> emit) {
        this.context = context;
        this.emit = emit;
        checkOffline();
    }

    String offlineState() { return offline; }

    /** Android 13+: is the Turkish on-device model installed? If not, ask the system to download it. */
    private void checkOffline() {
        if (Build.VERSION.SDK_INT < 33 || !SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
            offline = Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context) ? "unknown" : "unsupported";
            return;
        }
        SpeechRecognizer probe;
        try { probe = SpeechRecognizer.createOnDeviceSpeechRecognizer(context); }
        catch (RuntimeException ex) { offline = "unsupported"; return; }
        Intent intent = intent();
        try {
            probe.checkRecognitionSupport(intent, context.getMainExecutor(), new RecognitionSupportCallback() {
                @Override public void onSupportResult(RecognitionSupport support) {
                    if (has(support.getInstalledOnDeviceLanguages())) offline = "ready";
                    else if (has(support.getPendingOnDeviceLanguages())) offline = "downloading";
                    else if (has(support.getSupportedOnDeviceLanguages())) {
                        offline = "downloading";
                        try { probe.triggerModelDownload(intent); } catch (RuntimeException ignored) {}
                    } else offline = "unsupported";
                    probe.destroy();
                    status("idle", "");
                }
                @Override public void onError(int error) {
                    offline = "unknown";
                    probe.destroy();
                }
            });
        } catch (RuntimeException ex) {
            offline = "unknown";
            probe.destroy();
        }
    }

    private static boolean has(List<String> languages) {
        if (languages == null) return false;
        for (String l : languages) if (l != null && (l.equalsIgnoreCase("tr-TR") || l.equalsIgnoreCase("tr"))) return true;
        return false;
    }

    private Intent intent() {
        return new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, LANGUAGE)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, LANGUAGE)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
                .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.getPackageName());
    }

    void start() {
        if (listening) { stop(); return; }
        if (!SpeechRecognizer.isRecognitionAvailable(context)
                && !(Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context))) {
            status("error", "Telefonda ses tanıma servisi yok (Google uygulamasını güncelle).");
            return;
        }
        release();
        onDevice = !onDeviceFailed && Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
                && !"unsupported".equals(offline) && !"downloading".equals(offline);
        try {
            recognizer = onDevice ? SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                    : SpeechRecognizer.createSpeechRecognizer(context);
            recognizer.setRecognitionListener(this);
            recognizer.startListening(intent());
            listening = true;
            status("listening", "");
        } catch (RuntimeException ex) {
            release();
            status("error", "Mikrofon başlatılamadı.");
        }
    }

    void stop() {
        if (recognizer != null && listening) try { recognizer.stopListening(); } catch (RuntimeException ignored) {}
    }

    void release() {
        listening = false;
        if (recognizer != null) {
            try { recognizer.cancel(); recognizer.destroy(); } catch (RuntimeException ignored) {}
            recognizer = null;
        }
    }

    @Override public void onReadyForSpeech(Bundle params) {}
    @Override public void onBeginningOfSpeech() {}
    @Override public void onRmsChanged(float rms) {}
    @Override public void onBufferReceived(byte[] buffer) {}
    @Override public void onEndOfSpeech() { status("thinking", ""); }
    @Override public void onEvent(int type, Bundle params) {}

    @Override public void onPartialResults(Bundle results) {
        List<String> texts = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        if (texts != null && !texts.isEmpty() && !texts.get(0).isEmpty()) send("partial", "", texts);
    }

    @Override public void onResults(Bundle results) {
        List<String> texts = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        release();
        if (texts == null || texts.isEmpty()) status("error", "Anlaşılamadı, tekrar dene.");
        else send("result", "", texts);
    }

    @Override public void onError(int error) {
        boolean wasOnDevice = onDevice;
        release();
        if (wasOnDevice && (error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED
                || error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE || error == SpeechRecognizer.ERROR_SERVER
                || error == SpeechRecognizer.ERROR_CLIENT)) {
            // Turkish model missing on-device: retry with the default service right away.
            onDeviceFailed = true;
            if (Build.VERSION.SDK_INT >= 33) checkOffline();
            start();
            return;
        }
        String text;
        switch (error) {
            case SpeechRecognizer.ERROR_NO_MATCH: case SpeechRecognizer.ERROR_SPEECH_TIMEOUT: text = "Bir şey duyamadım."; break;
            case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS: text = "Mikrofon izni gerekli."; break;
            case SpeechRecognizer.ERROR_NETWORK: case SpeechRecognizer.ERROR_NETWORK_TIMEOUT:
                text = "İnternetsiz Türkçe ses modeli yüklü değil. Bir kez internete bağlıyken dene."; break;
            case SpeechRecognizer.ERROR_RECOGNIZER_BUSY: text = "Ses tanıma meşgul, tekrar dene."; break;
            case SpeechRecognizer.ERROR_AUDIO: text = "Mikrofon kullanılamıyor."; break;
            default: text = "Ses tanıma hatası (" + error + ").";
        }
        status("error", text);
    }

    private void status(String state, String message) { send(state, message, new ArrayList<>()); }

    private void send(String state, String message, List<String> texts) {
        try {
            emit.accept(new JSONObject().put("state", state).put("message", message)
                    .put("texts", new JSONArray(texts)).put("offline", offline).put("onDevice", onDevice));
        } catch (JSONException ignored) {}
    }
}
