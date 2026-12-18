package org.studyeasy.hrassistant.speech;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AudioChecksTest {

    @Test
    void containerComesFromTheMediaTypeWithoutParameters() {
        assertThat(AudioChecks.containerOf("audio/webm;codecs=opus")).isEqualTo("webm");
        assertThat(AudioChecks.containerOf("Audio/OGG")).isEqualTo("ogg");
        assertThat(AudioChecks.containerOf("audio/mp4")).isEqualTo("mp4");
        assertThat(AudioChecks.containerOf("video/webm")).isEqualTo("webm");
    }

    @ParameterizedTest
    @ValueSource(strings = {"audio/wav", "text/plain", "application/octet-stream", ""})
    void anythingElseIsRefusedWith415(String type) {
        assertThatThrownBy(() -> AudioChecks.containerOf(type)).isInstanceOfSatisfying(SpeechException.class,
                e -> assertThat(e.status()).isEqualTo(415));
    }

    @Test
    void theFirstBytesMustMatchTheClaimedType() {
        AudioChecks.checkMagic("webm", new byte[] {0x1A, 0x45, (byte) 0xDF, (byte) 0xA3, 0});
        AudioChecks.checkMagic("ogg", "OggS....".getBytes());
        AudioChecks.checkMagic("mp4", "....ftypmp42".getBytes());
        assertThatThrownBy(() -> AudioChecks.checkMagic("webm", "RIFF....WAVEfmt ".getBytes()))
                .isInstanceOf(SpeechException.class);
        assertThatThrownBy(() -> AudioChecks.checkMagic("ogg", new byte[] {1})).isInstanceOf(SpeechException.class);
    }
}
