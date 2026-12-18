package org.studyeasy.hrassistant.speech;

import java.util.Locale;
import java.util.Map;

/**
 * What browsers' MediaRecorder actually produces: Chrome, Edge and Firefox record WebM/Opus
 * (Firefox can also give Ogg/Opus), Safari records MP4/AAC. A clip is checked by its type AND
 * its first bytes, before anything else touches it.
 */
public final class AudioChecks {

    private AudioChecks() {}

    private static final Map<String, String> ALLOWED_TYPES = Map.of(
            "audio/webm", "webm",
            "video/webm", "webm", // some Chromium builds label audio-only recordings like this
            "audio/ogg", "ogg",
            "audio/mp4", "mp4",
            "audio/x-m4a", "mp4");

    /** "audio/webm;codecs=opus" becomes "webm". Anything not on the list is refused. */
    public static String containerOf(String contentType) {
        String base = contentType == null ? "" : contentType.split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
        String kind = ALLOWED_TYPES.get(base);
        if (kind == null) {
            throw SpeechException.unsupported("Please record with the microphone button (WebM, Ogg or MP4).");
        }
        return kind;
    }

    public static void checkMagic(String kind, byte[] data) {
        boolean ok = switch (kind) {
            case "webm" -> startsWith(data, 0, 0x1A, 0x45, 0xDF, 0xA3); // EBML header
            case "ogg" -> startsWith(data, 0, 'O', 'g', 'g', 'S');
            default -> startsWith(data, 4, 'f', 't', 'y', 'p');
        };
        if (!ok) {
            throw SpeechException.unsupported("That recording is not in the format it claims to be.");
        }
    }

    private static boolean startsWith(byte[] data, int offset, int... expected) {
        if (data.length < offset + expected.length) {
            return false;
        }
        for (int i = 0; i < expected.length; i++) {
            if ((data[offset + i] & 0xFF) != expected[i]) {
                return false;
            }
        }
        return true;
    }
}
