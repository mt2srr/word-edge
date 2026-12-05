package cn.wordedge.app;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public final class RecordingDiscoveryTest {
    @Test
    public void readsEnglishPronunciationAndKeepsPartOfSpeech() {
        String text = """
                ==English==
                ===Pronunciation===
                * {{audio|en|En-us-record-noun.ogg|a=US}}
                * {{audio|en|En-uk-record-verb.ogg|a=UK}}
                ===Noun===
                * {{audio|en|En-us-record.ogg|a=US}}
                ==French==
                ===Pronunciation===
                * {{audio|fr|Fr-record.ogg}}
                """;
        List<RecordingDiscovery.Reference> result = RecordingDiscovery.references("record", text);
        assertEquals(2, result.size());
        assertEquals("noun", result.get(0).variant());
        assertEquals(RecordingOptions.Accent.US, result.get(0).accent());
        assertEquals("verb", result.get(1).variant());
        assertEquals(RecordingOptions.Accent.GB, result.get(1).accent());
    }

    @Test
    public void refusesBaseFormsAndOtherSpokenWords() {
        String text = """
                ==English==
                ===Pronunciation===
                * {{audio|en|En-us-action.ogg|a=US}}
                * {{audio|en|En-uk-actioned.ogg|a=UK|text=action}}
                """;
        assertTrue(RecordingDiscovery.references("actioned", text).isEmpty());
        assertTrue(RecordingDiscovery.references("action", "==German==\n===Pronunciation===\n* {{audio|en|En-us-action.ogg}}").isEmpty());
    }
}
