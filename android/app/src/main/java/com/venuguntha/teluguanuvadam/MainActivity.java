package com.venuguntha.teluguanuvadam;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.os.Bundle;
import android.speech.RecognizerIntent;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;

import com.google.android.gms.tasks.Task;
import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.common.model.RemoteModelManager;
import com.google.mlkit.nl.translate.TranslateLanguage;
import com.google.mlkit.nl.translate.TranslateRemoteModel;
import com.google.mlkit.nl.translate.Translation;
import com.google.mlkit.nl.translate.Translator;
import com.google.mlkit.nl.translate.TranslatorOptions;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Shows assets/index.html and gives it translation, speech and clipboard through window.App. */
public class MainActivity extends Activity {
    private static final int SPEECH = 1;
    private WebView web;
    private TextToSpeech tts;
    private boolean ttsReady;
    private final Map<String, Translator> translators = new HashMap<>();

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        web = new WebView(this);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.addJavascriptInterface(new Bridge(), "App");
        setContentView(web);
        web.loadUrl("file:///android_asset/index.html");
        tts = new TextToSpeech(this, status -> {
            if (status != TextToSpeech.SUCCESS || tts == null) return;
            ttsReady = true;
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override public void onStart(String id) { }
                @Override public void onDone(String id) { if ("last".equals(id)) js("onSpeech", "idle"); }
                @Override public void onError(String id) { js("onSpeech", "error"); }
                @Override public void onStop(String id, boolean interrupted) { js("onSpeech", "idle"); }
            });
        });
    }

    /** Calls a function of the page. Arguments are quoted as JSON, so text can never run as code. */
    private void js(String fn, Object... args) {
        StringBuilder call = new StringBuilder("window.").append(fn).append('(');
        for (int i = 0; i < args.length; i++) {
            if (i > 0) call.append(',');
            call.append(args[i] instanceof String ? JSONObject.quote((String) args[i]) : String.valueOf(args[i]));
        }
        String code = call.append(')').toString();
        runOnUiThread(() -> { if (web != null) web.evaluateJavascript(code, null); });
    }

    private void translate(int id, String from, String text) {
        String lang = "hi".equals(from) ? TranslateLanguage.HINDI : TranslateLanguage.ENGLISH;
        RemoteModelManager models = RemoteModelManager.getInstance();
        Task<Boolean> telugu = models.isModelDownloaded(new TranslateRemoteModel.Builder(TranslateLanguage.TELUGU).build());
        Task<Boolean> source = models.isModelDownloaded(new TranslateRemoteModel.Builder(lang).build());
        Tasks.whenAllComplete(telugu, source).addOnCompleteListener(this, t -> {
            boolean have = telugu.isSuccessful() && telugu.getResult() && source.isSuccessful() && source.getResult();
            if (!have) {
                ConnectivityManager net = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
                if (net.getActiveNetwork() == null) { js("onFail", id, "offline"); return; }
                js("onDownload", id);
            }
            Translator tr = translators.get(lang);
            if (tr == null) {
                tr = Translation.getClient(new TranslatorOptions.Builder()
                        .setSourceLanguage(lang).setTargetLanguage(TranslateLanguage.TELUGU).build());
                translators.put(lang, tr);
            }
            final Translator use = tr;
            use.downloadModelIfNeeded().onSuccessTask(v -> {
                // Line by line, so the line breaks survive.
                List<Task<String>> lines = new ArrayList<>();
                for (String line : text.split("\n", -1))
                    lines.add(line.trim().isEmpty() ? Tasks.forResult("") : use.translate(line));
                return Tasks.<String>whenAllSuccess(lines);
            }).addOnSuccessListener(this, r -> js("onResult", id, android.text.TextUtils.join("\n", r)))
              .addOnFailureListener(this, e -> js("onFail", id, have ? "translate" : "download"));
        });
    }

    private void speak(String text) {
        Locale te = new Locale("te", "IN");
        if (!ttsReady || tts.setLanguage(te) < TextToSpeech.LANG_AVAILABLE) { js("onSpeech", "missing"); return; }
        int max = TextToSpeech.getMaxSpeechInputLength() - 1;
        for (int i = 0; i < text.length(); ) {
            int end = Math.min(text.length(), i + max);
            if (end < text.length()) { int sp = text.lastIndexOf(' ', end); if (sp > i) end = sp; }
            int ok = tts.speak(text.substring(i, end), i == 0 ? TextToSpeech.QUEUE_FLUSH : TextToSpeech.QUEUE_ADD,
                    null, end == text.length() ? "last" : "part");
            if (ok != TextToSpeech.SUCCESS) { js("onSpeech", "error"); return; }
            i = end;
        }
        js("onSpeech", "speaking");
    }

    private void listen(String from) {
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi".equals(from) ? "hi-IN" : "en-IN");
        try { startActivityForResult(i, SPEECH); }
        catch (ActivityNotFoundException e) { js("onHeard", ""); }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != SPEECH || result != RESULT_OK || data == null) return;
        ArrayList<String> said = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
        if (said != null && !said.isEmpty()) js("onHeard", said.get(0));
    }

    @Override
    protected void onDestroy() {
        for (Translator t : translators.values()) t.close();
        if (tts != null) { tts.shutdown(); tts = null; }
        web.destroy();
        web = null;
        super.onDestroy();
    }

    private class Bridge {
        @JavascriptInterface public void translate(int id, String from, String text) {
            runOnUiThread(() -> MainActivity.this.translate(id, from, text));
        }
        @JavascriptInterface public void speak(String text) { runOnUiThread(() -> MainActivity.this.speak(text)); }
        @JavascriptInterface public void hush() { runOnUiThread(() -> { if (tts != null) tts.stop(); js("onSpeech", "idle"); }); }
        @JavascriptInterface public void listen(String from) { runOnUiThread(() -> MainActivity.this.listen(from)); }
        @JavascriptInterface public void copy(String text) {
            runOnUiThread(() -> ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE))
                    .setPrimaryClip(ClipData.newPlainText("Telugu", text)));
        }
    }
}
