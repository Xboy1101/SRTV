package com.github.tvbox.osc.util;

import org.junit.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class PlaybackCompatProfileTest {

    @Test
    public void normalizePlayerType_mapsRemovedPlayersToExoHw() {
        // v2.1.0 起恢复 IJK 内核，类型 1 不再被收敛为 Exo
        assertEquals(PlaybackCompatProfile.PLAYER_IJK, PlaybackCompatProfile.normalizePlayerType(1));
        assertEquals(PlaybackCompatProfile.PLAYER_EXO_HW, PlaybackCompatProfile.normalizePlayerType(3));
        assertEquals(PlaybackCompatProfile.PLAYER_EXO_HW, PlaybackCompatProfile.normalizePlayerType(99));
        assertEquals(PlaybackCompatProfile.PLAYER_EXO_HW, PlaybackCompatProfile.normalizePlayerType(2));
        assertEquals(PlaybackCompatProfile.PLAYER_EXO_SW, PlaybackCompatProfile.normalizePlayerType(4));
        assertEquals(PlaybackCompatProfile.PLAYER_SYSTEM, PlaybackCompatProfile.normalizePlayerType(0));
        // External players are preserved as-is
        assertEquals(10, PlaybackCompatProfile.normalizePlayerType(10));
        assertEquals(12, PlaybackCompatProfile.normalizePlayerType(12));
        assertEquals(13, PlaybackCompatProfile.normalizePlayerType(13));
    }

    @Test
    public void isCompatibilityError_distinguishesDecoderVsNetworkErrors() {
        // Decoder / audio track / video frame processing errors -> compatibility error
        assertTrue(PlaybackCompatProfile.isCompatibilityError(4001, "Decoder init failed"));
        assertTrue(PlaybackCompatProfile.isCompatibilityError(4003, "Decoding failed"));
        assertTrue(PlaybackCompatProfile.isCompatibilityError(5001, "AudioTrack init failed"));
        assertTrue(PlaybackCompatProfile.isCompatibilityError(7001, "Video frame processing failed"));
        // Container/manifest parsing errors are source/container issues, not decoder issues.
        assertFalse(PlaybackCompatProfile.isCompatibilityError(3001, "Parsing container malformed"));
        assertFalse(PlaybackCompatProfile.isCompatibilityError(3003, "Unsupported container"));
        assertFalse(PlaybackCompatProfile.isCompatibilityError(3003, "UnrecognizedInputFormatException"));
        assertTrue(PlaybackCompatProfile.isCompatibilityError(-1, "MediaCodecVideoRenderer error"));
        // 裸 "surface"/"codec" 不再算兼容信号，避免网络/解析错误误降级
        assertFalse(PlaybackCompatProfile.isCompatibilityError(0, "Surface abandoned"));

        // Network IO / HTTP errors -> NOT compatibility error (should switch source instead)
        assertFalse(PlaybackCompatProfile.isCompatibilityError(2001, "IO network connection failed"));
        assertFalse(PlaybackCompatProfile.isCompatibilityError(2004, "Response code: 404"));
        assertFalse(PlaybackCompatProfile.isCompatibilityError(2002, "SocketTimeoutException"));
        assertFalse(PlaybackCompatProfile.isCompatibilityError(0, "HTTP 502 Bad Gateway"));
    }

    @Test
    public void nextFallback_walksFullLadderAndStopsWithoutLooping() {
        Set<String> tried = new HashSet<>();
        PlaybackCompatProfile.Mode cur = new PlaybackCompatProfile.Mode(
                PlaybackCompatProfile.PLAYER_EXO_HW, PlaybackCompatProfile.RENDER_SURFACE,
                PlaybackCompatProfile.EXT_MODE_ON, null);
        tried.add(cur.key());

        // HW Surface/ON -> HW Surface/OFF（纯硬解）
        PlaybackCompatProfile.Mode m1 = PlaybackCompatProfile.nextFallback(cur, tried, true);
        assertNotNull(m1);
        assertEquals(PlaybackCompatProfile.PLAYER_EXO_HW, m1.playerType);
        assertEquals(PlaybackCompatProfile.RENDER_SURFACE, m1.renderType);
        assertEquals(PlaybackCompatProfile.EXT_MODE_OFF, m1.extensionMode);
        tried.add(m1.key());

        // -> HW Texture
        PlaybackCompatProfile.Mode m2 = PlaybackCompatProfile.nextFallback(m1, tried, true);
        assertNotNull(m2);
        assertEquals(PlaybackCompatProfile.PLAYER_EXO_HW, m2.playerType);
        assertEquals(PlaybackCompatProfile.RENDER_TEXTURE, m2.renderType);
        tried.add(m2.key());

        // -> IJK 软解
        PlaybackCompatProfile.Mode m3 = PlaybackCompatProfile.nextFallback(m2, tried, true);
        assertNotNull(m3);
        assertEquals(PlaybackCompatProfile.PLAYER_IJK, m3.playerType);
        assertEquals(PlaybackCompatProfile.RENDER_SURFACE, m3.renderType);
        tried.add(m3.key());

        // -> Exo 软解
        PlaybackCompatProfile.Mode m4 = PlaybackCompatProfile.nextFallback(m3, tried, true);
        assertNotNull(m4);
        assertEquals(PlaybackCompatProfile.PLAYER_EXO_SW, m4.playerType);
        assertEquals(PlaybackCompatProfile.RENDER_SURFACE, m4.renderType);
        tried.add(m4.key());

        // -> 系统播放器
        PlaybackCompatProfile.Mode m5 = PlaybackCompatProfile.nextFallback(m4, tried, true);
        assertNotNull(m5);
        assertEquals(PlaybackCompatProfile.PLAYER_SYSTEM, m5.playerType);
        assertEquals(PlaybackCompatProfile.RENDER_SURFACE, m5.renderType);
        tried.add(m5.key());

        // Exhausted
        assertNull(PlaybackCompatProfile.nextFallback(m5, tried, true));
    }

    @Test
    public void nextFallback_skipsSystemAndIjkForDashStreams() {
        Set<String> tried = new HashSet<>();
        tried.add(new PlaybackCompatProfile.Mode(PlaybackCompatProfile.PLAYER_EXO_HW,
                PlaybackCompatProfile.RENDER_SURFACE, PlaybackCompatProfile.EXT_MODE_ON, null).key());
        tried.add(new PlaybackCompatProfile.Mode(PlaybackCompatProfile.PLAYER_EXO_HW,
                PlaybackCompatProfile.RENDER_SURFACE, PlaybackCompatProfile.EXT_MODE_OFF, null).key());
        tried.add(new PlaybackCompatProfile.Mode(PlaybackCompatProfile.PLAYER_EXO_HW,
                PlaybackCompatProfile.RENDER_TEXTURE, PlaybackCompatProfile.EXT_MODE_ON, null).key());
        tried.add(new PlaybackCompatProfile.Mode(PlaybackCompatProfile.PLAYER_EXO_SW,
                PlaybackCompatProfile.RENDER_SURFACE, PlaybackCompatProfile.EXT_MODE_PREFER, null).key());

        assertNull(PlaybackCompatProfile.nextFallback(
                new PlaybackCompatProfile.Mode(PlaybackCompatProfile.PLAYER_EXO_SW,
                        PlaybackCompatProfile.RENDER_SURFACE,
                        PlaybackCompatProfile.EXT_MODE_PREFER, null),
                tried,
                false));
    }

    @Test
    public void nextFallback_doesNotTriggerForExternalPlayers() {
        assertNull(PlaybackCompatProfile.nextFallback(10, PlaybackCompatProfile.RENDER_SURFACE, new HashSet<>(), true));
        assertNull(PlaybackCompatProfile.nextFallback(13, PlaybackCompatProfile.RENDER_SURFACE, new HashSet<>(), true));
    }
}
