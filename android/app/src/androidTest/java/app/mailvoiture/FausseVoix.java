package app.mailvoiture;

import android.media.AudioFormat;
import android.speech.tts.SynthesisCallback;
import android.speech.tts.SynthesisRequest;
import android.speech.tts.TextToSpeech;
import android.speech.tts.TextToSpeechService;

/** Voix de remplacement pour un émulateur sans synthèse vocale : 3 secondes de son. En Java, sans dépendre de l'application testée. */
public class FausseVoix extends TextToSpeechService {
    @Override protected int onIsLanguageAvailable(String l, String c, String v) { return TextToSpeech.LANG_COUNTRY_AVAILABLE; }
    @Override protected String[] onGetLanguage() { return new String[] {"fra", "FRA", ""}; }
    @Override protected int onLoadLanguage(String l, String c, String v) { return TextToSpeech.LANG_COUNTRY_AVAILABLE; }
    @Override protected void onStop() {}
    @Override protected void onSynthesizeText(SynthesisRequest r, SynthesisCallback cb) {
        cb.start(16000, AudioFormat.ENCODING_PCM_16BIT, 1);
        byte[] b = new byte[3200];
        for (int k = 0; k < 30; k++) cb.audioAvailable(b, 0, b.length);
        cb.done();
    }
}
